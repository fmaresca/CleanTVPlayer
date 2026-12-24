package com.frank.cleantvplayer.playback

import android.content.Intent
import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.ListSeason
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.SeriesSeason
import com.frank.cleantvplayer.ui.PlaybackActivity

/**
 * Single source of truth for Series episode identity, extra sanitization,
 * sorted season/episode traversal, sequential next-episode lookup, and
 * target episode resolution.
 */
object SeriesPlaybackSequencer {

    private val SXXEXX_REGEX = Regex("\\bS(\\d{1,3})\\s*E(\\d{1,3})\\b", RegexOption.IGNORE_CASE)
    private val X_NOTATION_REGEX = Regex("\\b(\\d{1,2})x(\\d{1,3})\\b", RegexOption.IGNORE_CASE)
    private val VERBOSE_SE_REGEX = Regex("\\bSeason\\s+(\\d{1,2})\\s+Episode\\s+(\\d{1,3})\\b", RegexOption.IGNORE_CASE)

    fun canonicalEpisodeMediaId(seriesId: Int, season: Int, episode: Int): String =
        "${seriesId}_s${season}e${episode}"

    fun canonicalEpisodeMediaId(seriesKey: String, season: Int, episode: Int): String =
        "${seriesKey}_s${season}e${episode}"

    fun stripEpisodeSuffix(title: String): String =
        title.replace(Regex("(\\s+-\\s+S\\d+E\\d+(?::.*?)?)+$", RegexOption.IGNORE_CASE), "")
            .trim()
            .ifBlank { title }

    /**
     * Parses (season, episode) from a title string supporting case-insensitive:
     * S01E02, 1x02, and "Season 1 Episode 2". Returns the last match found.
     */
    fun parseEpisodeFromTitle(title: String?): Pair<Int, Int>? {
        if (title.isNullOrBlank()) return null
        val candidates = listOf(SXXEXX_REGEX, VERBOSE_SE_REGEX, X_NOTATION_REGEX)
        for (regex in candidates) {
            val match = regex.findAll(title).lastOrNull() ?: continue
            val s = match.groupValues[1].toIntOrNull() ?: continue
            val e = match.groupValues[2].toIntOrNull() ?: continue
            if (s >= 0 && e >= 0) {
                return s to e
            }
        }
        return null
    }

    /**
     * True if (season, episode) is the suspect provider-default (1, 1) while the title
     * clearly identifies a different episode (e.g., "Show - S5E3").
     */
    fun isSuspectDefaultS1E1(title: String?, season: Int?, episode: Int?): Boolean {
        if (season != 1 || episode != 1) return false
        val parsed = parseEpisodeFromTitle(title) ?: return false
        val (ps, pe) = parsed
        return ps >= 1 && pe >= 1 && !(ps == 1 && pe == 1)
    }

    /**
     * Pure-Kotlin decision function for whether EXTRA_SEASON / EXTRA_EPISODE
     * should be attached to a playback Intent.
     */
    fun shouldAttachEpisodeExtras(
        mediaType: String?,
        title: String?,
        season: Int?,
        episode: Int?
    ): Boolean {
        if (!mediaType.equals("SERIES", ignoreCase = true)) return false
        if (season == null || episode == null || season < 0 || episode < 0) return false
        return !isSuspectDefaultS1E1(title, season, episode)
    }

    /**
     * Shared Intent helper used by every series play entry point.
     * Omits EXTRA_SEASON / EXTRA_EPISODE when (1, 1) is a suspect default so
     * PlaybackActivity resolves the true episode from the title.
     */
    fun putEpisodeExtras(
        intent: Intent,
        mediaType: String?,
        title: String?,
        season: Int?,
        episode: Int?
    ): Boolean {
        if (!shouldAttachEpisodeExtras(mediaType, title, season, episode)) {
            return false
        }
        intent.putExtra(PlaybackActivity.EXTRA_SEASON, season!!)
        intent.putExtra(PlaybackActivity.EXTRA_EPISODE, episode!!)
        return true
    }

    private fun seasonSortKey(seasonNumber: Int): Pair<Int, Int> =
        if (seasonNumber >= 1) 0 to seasonNumber else 1 to seasonNumber

    private val seasonComparator = Comparator<Int> { a, b ->
        val ka = seasonSortKey(a)
        val kb = seasonSortKey(b)
        val firstCmp = ka.first.compareTo(kb.first)
        if (firstCmp != 0) firstCmp else ka.second.compareTo(kb.second)
    }

    /**
     * Returns seasons sorted ascending with regular seasons (>= 1) first and
     * specials (0 / negative) last. Episodes within each season are deduplicated
     * by episodeNumber and sorted ascending, with normalized season numbers.
     */
    fun sortedSeasons(details: ListSeason?): List<SeriesSeason> {
        if (details == null || details.seasons.isEmpty()) return emptyList()
        return details.seasons
            .groupBy { it.seasonNumber }
            .entries
            .sortedWith(compareBy(seasonComparator) { it.key })
            .map { (seasonNum, seasonGroups) ->
                val dedupedEpisodes = seasonGroups
                    .flatMap { it.episodes }
                    .map { it.copy(season = seasonNum) }
                    .distinctBy { it.episodeNumber }
                    .sortedBy { it.episodeNumber }
                SeriesSeason(seasonNumber = seasonNum, episodes = dedupedEpisodes)
            }
            .filter { it.episodes.isNotEmpty() }
    }

    /**
     * Flattened, sorted, deduplicated episode list across all seasons.
     */
    fun sortedEpisodes(details: ListSeason?): List<EpisodeDetail> {
        return sortedSeasons(details)
            .flatMap { it.episodes }
            .distinctBy { it.season to it.episodeNumber }
    }

    /**
     * Returns the first episode strictly after (currentSeason, currentEpisode)
     * in sorted order. Handles episode gaps, season gaps, S0 specials (placed last),
     * E0 episodes, and returns null after the true series finale (never loops to S1E1).
     */
    fun findNextEpisode(
        details: ListSeason?,
        currentSeason: Int,
        currentEpisode: Int
    ): EpisodeDetail? {
        val ordered = sortedEpisodes(details)
        if (ordered.isEmpty()) return null
        val exactIdx = ordered.indexOfFirst {
            it.season == currentSeason && it.episodeNumber == currentEpisode
        }
        if (exactIdx >= 0) {
            return ordered.getOrNull(exactIdx + 1)
        }
        return ordered.firstOrNull { ep ->
            val sCmp = seasonComparator.compare(ep.season, currentSeason)
            sCmp > 0 || (sCmp == 0 && ep.episodeNumber > currentEpisode)
        }
    }

    /**
     * Resolves the best episode to play when launching a series without explicit
     * (season, episode) identity:
     *  1) Most recently updated in-progress episode
     *  2) Most recently updated isUpNext episode
     *  3) Episode strictly after the most recently watched episode
     *  4) Earliest regular season first episode (or earliest episode if specials only)
     */
    fun resolveTargetEpisodeForSeries(
        details: ListSeason?,
        positionsForSeries: List<PlaybackPosition>
    ): EpisodeDetail? {
        val ordered = sortedEpisodes(details)
        if (ordered.isEmpty()) return null

        val sortedPositions = positionsForSeries.sortedByDescending { it.updatedAt }

        val inProgress = sortedPositions.firstOrNull {
            !it.isWatched && !it.isUpNext && it.positionMs > 0L && it.season != null && it.episode != null
        }
        if (inProgress != null) {
            ordered.firstOrNull {
                it.season == inProgress.season && it.episodeNumber == inProgress.episode
            }?.let { return it }
        }

        val upNext = sortedPositions.firstOrNull {
            it.isUpNext && !it.isWatched && it.season != null && it.episode != null
        }
        if (upNext != null) {
            ordered.firstOrNull {
                it.season == upNext.season && it.episodeNumber == upNext.episode
            }?.let { return it }
        }

        val lastWatched = sortedPositions.firstOrNull {
            it.isWatched && it.season != null && it.episode != null
        }
        if (lastWatched != null) {
            findNextEpisode(details, lastWatched.season!!, lastWatched.episode!!)?.let { return it }
        }

        return ordered.firstOrNull { it.season >= 1 } ?: ordered.first()
    }

    fun formatPlayButtonLabel(latestPosition: PlaybackPosition?): String {
        if (latestPosition == null) return "▶ Play S1E1"
        val s = latestPosition.season
        val e = latestPosition.episode
        if (s == null || e == null || s < 0 || e < 0) {
            return if (!latestPosition.isWatched && latestPosition.positionMs > 0) "▶ Resume" else "▶ Play S1E1"
        }
        return when {
            latestPosition.isUpNext && !latestPosition.isWatched -> "▶ Play Next: S${s}E${e}"
            !latestPosition.isWatched && latestPosition.positionMs > 0 -> "▶ Resume S${s}E${e}"
            else -> "▶ Play S1E1"
        }
    }
}
