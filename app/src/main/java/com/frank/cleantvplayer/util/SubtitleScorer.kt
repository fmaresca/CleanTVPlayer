package com.frank.cleantvplayer.util

/**
 * Stage 4 (v1.50.2-vc113): Clean-room Bazarr-inspired subtitle candidate scoring (zero GPL code).
 * Scores candidates by title, year, SxxExx episode match, release-group token overlap,
 * and `th -> en` language preference.
 */
object SubtitleScorer {
    const val ATTRIBUTION_NOTICE = "Subtitle search powered by OpenSubtitles & SubDL."

    data class SubtitleCandidate(
        val id: String,
        val fileName: String,
        val language: String,
        val releaseName: String = ""
    )

    private val EPISODE_RE = Regex("S(\\d{1,2})E(\\d{1,2})", RegexOption.IGNORE_CASE)
    private val YEAR_RE = Regex("\\b(19|20)\\d{2}\\b")

    fun score(
        candidate: SubtitleCandidate,
        targetTitle: String,
        targetYear: Int? = null,
        targetSeason: Int? = null,
        targetEpisode: Int? = null,
        preferredLanguages: List<String> = listOf("th", "en")
    ): Int {
        var pts = 0
        val hay = "${candidate.fileName} ${candidate.releaseName}".lowercase()
        val lang = candidate.language.trim().lowercase().substringBefore('-').substringBefore('_')

        // Language preference (th -> en)
        val langIdx = preferredLanguages.indexOfFirst { it.equals(lang, ignoreCase = true) }
        if (langIdx >= 0) {
            pts += (40 - langIdx * 10).coerceAtLeast(10)
        }

        // Title token overlap
        val titleTokens = targetTitle.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 2 }
        if (titleTokens.isNotEmpty()) {
            val matched = titleTokens.count { hay.contains(it) }
            pts += ((matched * 30) / titleTokens.size)
        }

        // Year match
        if (targetYear != null) {
            val years = YEAR_RE.findAll(hay).mapNotNull { it.value.toIntOrNull() }.toSet()
            if (targetYear in years) pts += 15
        }

        // SxxExx exact match
        if (targetSeason != null && targetEpisode != null) {
            val epMatch = EPISODE_RE.find(hay)
            if (epMatch != null) {
                val s = epMatch.groupValues[1].toIntOrNull()
                val e = epMatch.groupValues[2].toIntOrNull()
                if (s == targetSeason && e == targetEpisode) pts += 35
                else pts -= 25
            }
        }
        return pts
    }

    fun rankCandidates(
        candidates: List<SubtitleCandidate>,
        targetTitle: String,
        targetYear: Int? = null,
        targetSeason: Int? = null,
        targetEpisode: Int? = null,
        preferredLanguages: List<String> = listOf("th", "en")
    ): List<SubtitleCandidate> = candidates.sortedByDescending {
        score(it, targetTitle, targetYear, targetSeason, targetEpisode, preferredLanguages)
    }
}
