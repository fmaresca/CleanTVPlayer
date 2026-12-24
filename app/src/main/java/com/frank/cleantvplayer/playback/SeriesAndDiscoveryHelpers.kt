package com.frank.cleantvplayer.playback

import android.content.Context
import android.provider.Settings

/**
 * Step 2 (v1.52.0-vc117): Shared SxxExx episode identity, Up Next countdown trigger logic,
 * and reduced-motion helper (animator_duration_scale == 0).
 */
object EpisodeIdentityHelper {
    private val SXXEXX_RE = Regex("S(\\d{1,2})\\s*E(\\d{1,3})", RegexOption.IGNORE_CASE)

    data class EpisodeKey(val season: Int, val episode: Int) {
        fun format(): String = "S%02dE%02d".format(season, episode)
    }

    fun formatSxxExx(season: Int, episode: Int): String = "S%02dE%02d".format(season, episode)

    fun parseSxxExx(raw: String?): EpisodeKey? {
        if (raw.isNullOrBlank()) return null
        val m = SXXEXX_RE.find(raw) ?: return null
        val s = m.groupValues[1].toIntOrNull() ?: return null
        val e = m.groupValues[2].toIntOrNull() ?: return null
        return EpisodeKey(s, e)
    }
}

object UpNextCountdownPolicy {
    const val FINAL_WINDOW_MS = 20_000L
    const val COUNTDOWN_SECONDS = 10

    fun shouldShowUpNext(
        isSeriesEpisode: Boolean,
        hasNextEpisode: Boolean,
        isEnded: Boolean,
        positionMs: Long,
        durationMs: Long,
        dismissedByUser: Boolean
    ): Boolean {
        if (!isSeriesEpisode || !hasNextEpisode || dismissedByUser) return false
        if (isEnded) return true
        if (durationMs <= FINAL_WINDOW_MS || positionMs < 0L) return false
        return (durationMs - positionMs) <= FINAL_WINDOW_MS
    }

    fun formatOverlayLabel(season: Int?, episode: Int?, title: String, secondsLeft: Int): String {
        val code = if (season != null && episode != null) {
            "${EpisodeIdentityHelper.formatSxxExx(season, episode)} — "
        } else ""
        return "Up Next in ${secondsLeft}s: $code$title"
    }

    fun isReducedMotionEnabled(context: Context): Boolean {
        return runCatching {
            val scale = Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1.0f
            )
            scale == 0f
        }.getOrDefault(false)
    }
}
