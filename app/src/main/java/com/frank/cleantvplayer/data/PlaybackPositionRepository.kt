package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class PlaybackPositionRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    @Volatile
    private var lastLoadCorrupt = false

    companion object {
        private const val PREFS_NAME = "playback_positions_prefs"
        private const val KEY_POSITIONS_MAP = "positions_map"
        private const val KEY_POSITIONS_CORRUPT_BACKUP = "positions_map_corrupt_backup"
        const val PRUNE_RETENTION_MS = 30L * 24 * 60 * 60 * 1000L // 30 days
        const val WATCHED_THRESHOLD_RATIO = 0.95

        /**
         * Filters active Continue Watching entries (in-progress movies/VOD or
         * in-progress/isUpNext series episodes) and deduplicates SERIES entries
         * by streamId keeping only the single most-recently-updated entry per series.
         */
        fun filterAndDeduplicateContinueWatching(
            entries: Collection<PlaybackPosition>,
            sinceMs: Long? = null
        ): List<PlaybackPosition> {
            val active = entries.filter { entry ->
                if (entry.isWatched) return@filter false
                if (sinceMs != null && entry.updatedAt < sinceMs) return@filter false
                val isSeries = entry.type.equals("SERIES", ignoreCase = true)
                val isInProgress = entry.positionMs > 0L &&
                    (entry.durationMs <= 0L || entry.positionMs < (entry.durationMs * WATCHED_THRESHOLD_RATIO).toLong())
                if (isSeries) {
                    isInProgress || entry.isUpNext
                } else {
                    isInProgress
                }
            }.sortedByDescending { it.updatedAt }

            val seenSeriesIds = mutableSetOf<Int>()
            val result = mutableListOf<PlaybackPosition>()
            for (entry in active) {
                val isSeries = entry.type.equals("SERIES", ignoreCase = true)
                if (isSeries && entry.streamId > 0) {
                    if (seenSeriesIds.add(entry.streamId)) {
                        result.add(entry)
                    }
                } else {
                    result.add(entry)
                }
            }
            return result
        }

        @Volatile
        private var instance: PlaybackPositionRepository? = null

        fun getInstance(context: Context): PlaybackPositionRepository {
            return instance ?: synchronized(this) {
                instance ?: PlaybackPositionRepository(context).also { instance = it }
            }
        }
    }

    @Synchronized
    private fun loadMap(): MutableMap<String, PlaybackPosition> {
        val raw = prefs.getString(KEY_POSITIONS_MAP, null)
        if (raw == null) {
            lastLoadCorrupt = false
            return mutableMapOf()
        }
        return try {
            val type = object : TypeToken<MutableMap<String, PlaybackPosition>>() {}.type
            val parsed: MutableMap<String, PlaybackPosition>? = gson.fromJson(raw, type)
            if (parsed == null && raw.isNotBlank()) {
                quarantineCorruptRaw(raw)
                mutableMapOf()
            } else {
                lastLoadCorrupt = false
                parsed ?: mutableMapOf()
            }
        } catch (e: Exception) {
            runCatching { android.util.Log.w("DaoTV_PosRepo", "Quarantining corrupt playback positions JSON", e) }
            quarantineCorruptRaw(raw)
            mutableMapOf()
        }
    }

    private fun quarantineCorruptRaw(raw: String) {
        prefs.edit()
            .putString(KEY_POSITIONS_CORRUPT_BACKUP, raw)
            .remove(KEY_POSITIONS_MAP)
            .apply()
        lastLoadCorrupt = false
    }

    @Synchronized
    private fun saveMap(map: Map<String, PlaybackPosition>) {
        if (lastLoadCorrupt) {
            runCatching {
                android.util.Log.w("DaoTV_PosRepo", "Suppressing saveMap because stored positions_map is quarantined")
            }
            return
        }
        val json = gson.toJson(map)
        prefs.edit().putString(KEY_POSITIONS_MAP, json).apply()
    }

    @Synchronized
    fun savePosition(
        id: String,
        title: String,
        type: String,
        positionMs: Long,
        durationMs: Long,
        streamUrl: String? = null,
        streamId: Int = -1,
        posterUrl: String? = null,
        isLive: Boolean = false,
        season: Int? = null,
        episode: Int? = null
    ) {
        if (isLive || type.equals("LIVE", ignoreCase = true) || id.isBlank()) return

        val now = System.currentTimeMillis()
        val isCompleted = durationMs > 0 && positionMs >= (durationMs * WATCHED_THRESHOLD_RATIO).toLong()

        val map = loadMap()
        val existing = map[id]
        val resolvedPoster = posterUrl ?: existing?.posterUrl
        // Do NOT inherit stale season/episode from a different episode key
        val sameEpisodeKey = existing != null && existing.id == id &&
            (season == null || existing.season == season) &&
            (episode == null || existing.episode == episode)
        val resolvedSeason = season ?: if (sameEpisodeKey) existing?.season else null
        val resolvedEpisode = episode ?: if (sameEpisodeKey) existing?.episode else null

        if (isCompleted) {
            map[id] = PlaybackPosition(
                id = id,
                title = title,
                type = type,
                positionMs = 0L,
                durationMs = durationMs,
                updatedAt = now,
                streamUrl = streamUrl ?: existing?.streamUrl,
                streamId = if (streamId > 0) streamId else (existing?.streamId ?: -1),
                isWatched = true,
                posterUrl = resolvedPoster,
                season = resolvedSeason,
                episode = resolvedEpisode,
                isUpNext = false
            )
        } else if (positionMs > 0) {
            map[id] = PlaybackPosition(
                id = id,
                title = title,
                type = type,
                positionMs = positionMs,
                durationMs = durationMs,
                updatedAt = now,
                streamUrl = streamUrl ?: existing?.streamUrl,
                streamId = if (streamId > 0) streamId else (existing?.streamId ?: -1),
                isWatched = false,
                posterUrl = resolvedPoster,
                season = resolvedSeason,
                episode = resolvedEpisode,
                isUpNext = false
            )
        }
        saveMap(map)
    }

    @Synchronized
    fun saveUpNextPosition(
        seriesId: Int,
        title: String,
        season: Int,
        episode: Int,
        posterUrl: String? = null,
        tmdbId: String? = null,
        imdbId: String? = null
    ) {
        if (seriesId <= 0 || season < 0 || episode < 0) return
        val canonicalId = "${seriesId}_s${season}e${episode}"
        val map = loadMap()
        val existing = map[canonicalId]
        if (existing != null && !existing.isWatched && existing.positionMs > 0L) {
            // Preserve active in-progress entry if user already started this episode
            return
        }
        val now = System.currentTimeMillis()
        map[canonicalId] = PlaybackPosition(
            id = canonicalId,
            title = title,
            type = "SERIES",
            positionMs = 0L,
            durationMs = existing?.durationMs ?: 0L,
            updatedAt = now,
            streamUrl = null,
            streamId = seriesId,
            isWatched = false,
            posterUrl = posterUrl ?: existing?.posterUrl,
            season = season,
            episode = episode,
            tmdbId = tmdbId ?: existing?.tmdbId,
            imdbId = imdbId ?: existing?.imdbId,
            isUpNext = true
        )
        saveMap(map)
    }

    @Synchronized
    fun markWatched(
        id: String,
        title: String,
        type: String,
        durationMs: Long,
        streamId: Int = -1,
        posterUrl: String? = null,
        season: Int? = null,
        episode: Int? = null
    ) {
        if (id.isBlank()) return
        val map = loadMap()
        val existing = map[id]
        map[id] = PlaybackPosition(
            id = id,
            title = title,
            type = type,
            positionMs = 0L,
            durationMs = if (durationMs > 0L) durationMs else (existing?.durationMs ?: 0L),
            updatedAt = System.currentTimeMillis(),
            streamUrl = existing?.streamUrl,
            streamId = if (streamId > 0) streamId else (existing?.streamId ?: -1),
            isWatched = true,
            posterUrl = posterUrl ?: existing?.posterUrl,
            season = season ?: existing?.season,
            episode = episode ?: existing?.episode,
            tmdbId = existing?.tmdbId,
            imdbId = existing?.imdbId,
            isUpNext = false
        )
        saveMap(map)
    }

    /**
     * Self-heals a pre-existing poisoned CW entry whose (season, episode) was saved as (1, 1)
     * while the title identifies a different episode (e.g. "Show - S5E3").
     */
    @Synchronized
    fun healPoisonedEntryIfNeeded(entry: PlaybackPosition): PlaybackPosition {
        if (!entry.type.equals("SERIES", ignoreCase = true)) return entry
        if (!com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.isSuspectDefaultS1E1(
                entry.title, entry.season, entry.episode
            )
        ) {
            return entry
        }
        val parsed = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.parseEpisodeFromTitle(entry.title)
            ?: return entry
        val (trueSeason, trueEpisode) = parsed
        val newId = if (entry.streamId > 0) {
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                entry.streamId, trueSeason, trueEpisode
            )
        } else {
            entry.id
        }
        val healed = entry.copy(id = newId, season = trueSeason, episode = trueEpisode)
        val map = loadMap()
        if (newId != entry.id) {
            map.remove(entry.id)
        }
        map[newId] = healed
        saveMap(map)
        return healed
    }

    @Synchronized
    fun clearCanonicalAndLegacy(seriesId: Int, canonicalId: String) {
        val map = loadMap()
        var changed = false
        if (canonicalId.isNotBlank() && map.remove(canonicalId) != null) changed = true
        if (seriesId > 0) {
            if (map.remove(seriesId.toString()) != null) changed = true
            if (map.remove("series_$seriesId") != null) changed = true
        }
        if (changed) saveMap(map)
    }

    @Synchronized
    fun getPositionsForSeries(streamId: Int): List<PlaybackPosition> {
        if (streamId <= 0) return emptyList()
        val map = loadMap()
        return map.values
            .filter { it.type.equals("SERIES", ignoreCase = true) && it.streamId == streamId }
            .map { healPoisonedEntryIfNeeded(it) }
            .sortedByDescending { it.updatedAt }
    }

    @Synchronized
    fun getLatestSeriesPosition(streamId: Int): PlaybackPosition? {
        val all = getPositionsForSeries(streamId)
        val active = all.firstOrNull { !it.isWatched && (it.positionMs > 0L || it.isUpNext) }
        return active ?: all.firstOrNull()
    }

    @Synchronized
    fun getPosition(id: String): PlaybackPosition? {
        if (id.isBlank()) return null
        val map = loadMap()
        return map[id]
    }

    /**
     * Read-time lookup with legacy fallback (matches canonical ID first, then
     * legacy series-level or episodeId entries matching streamId + season/episode).
     */
    @Synchronized
    fun getPositionWithLegacyFallback(
        canonicalId: String,
        streamId: Int,
        season: Int? = null,
        episode: Int? = null
    ): PlaybackPosition? {
        val map = loadMap()
        map[canonicalId]?.let { return it }
        val legacyMatch: PlaybackPosition? = if (streamId > 0 && season != null && episode != null) {
            map.values
                .filter {
                    it.type.equals("SERIES", ignoreCase = true) &&
                        it.streamId == streamId &&
                        it.season == season &&
                        it.episode == episode
                }
                .maxByOrNull { it.updatedAt }
        } else {
            null
        } ?: if (streamId > 0) {
            map[streamId.toString()]?.takeIf {
                (season == null || episode == null) || (it.season == season && it.episode == episode)
            }
        } else {
            null
        }
        // Migrate healthy legacy entry into canonical key format on hit (move-not-copy)
        if (legacyMatch != null && canonicalId.isNotBlank() && legacyMatch.id != canonicalId) {
            val oldLegacyId = legacyMatch.id
            val migrated = legacyMatch.copy(id = canonicalId)
            map.remove(oldLegacyId)
            map[canonicalId] = migrated
            saveMap(map)
            return migrated
        }
        return legacyMatch
    }

    @Synchronized
    fun clearPosition(id: String) {
        if (id.isBlank()) return
        val map = loadMap()
        if (map.remove(id) != null) {
            saveMap(map)
        }
    }

    @Synchronized
    fun clearAllPositions() {
        lastLoadCorrupt = false
        saveMap(emptyMap())
    }

    @Synchronized
    fun getAllContinueWatching(): List<PlaybackPosition> {
        return getContinueWatching(sinceMs = null)
    }

    @Synchronized
    fun getContinueWatching(sinceMs: Long? = null): List<PlaybackPosition> {
        val map = loadMap()
        val healed = map.values.map { healPoisonedEntryIfNeeded(it) }
        return filterAndDeduplicateContinueWatching(healed, sinceMs)
    }

    @Synchronized
    fun reconcileServerPosition(id: String, serverPositionMs: Long): Boolean {
        if (id.isBlank() || serverPositionMs <= 0L) return false
        val map = loadMap()
        val existing = map[id] ?: return false
        if (existing.isWatched) return false
        if (existing.durationMs > 0 && serverPositionMs >= (existing.durationMs * WATCHED_THRESHOLD_RATIO).toLong()) {
            return false
        }
        if (serverPositionMs == existing.positionMs) return false
        map[id] = existing.copy(positionMs = serverPositionMs)
        saveMap(map)
        return true
    }

    @Synchronized
    fun pruneOldEntries() {
        val map = loadMap()
        val cutoff = System.currentTimeMillis() - PRUNE_RETENTION_MS
        val initialSize = map.size
        map.entries.removeIf { it.value.updatedAt < cutoff }
        if (map.size != initialSize) {
            saveMap(map)
        }
    }

    @Synchronized
    internal fun getAllPositionsSnapshot(): List<PlaybackPosition> = loadMap().values.toList()

    @Synchronized
    internal fun replaceAllPositions(positions: List<PlaybackPosition>) {
        lastLoadCorrupt = false
        val map = linkedMapOf<String, PlaybackPosition>()
        positions.forEach { pos ->
            if (pos.id.isNotBlank()) {
                map[pos.id] = pos
            }
        }
        saveMap(map)
    }
}
