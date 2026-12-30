package com.frank.cleantvplayer.data

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LastWatchedLive(
    val streamId: Int,
    val title: String,
    val streamUrl: String?,
    val logoUrl: String?,
    val isImported: Boolean,
    val userAgent: String?,
    val httpReferrer: String?,
    val watchedAtMs: Long
)

/**
 * Lightweight local persistence & pure-Kotlin Now/Next progress math for
 * "Jump Back In" (last watched live channel) — zero extra network fetches.
 */
object JumpBackInStore {
    private const val PREFS = "daotv_jump_back_in"
    private const val K_STREAM_ID = "stream_id"
    private const val K_TITLE = "title"
    private const val K_URL = "stream_url"
    private const val K_LOGO = "logo_url"
    private const val K_IMPORTED = "is_imported"
    private const val K_UA = "user_agent"
    private const val K_REF = "http_referrer"
    private const val K_WATCHED_MS = "watched_at_ms"

    fun save(
        context: Context,
        streamId: Int,
        title: String,
        streamUrl: String?,
        logoUrl: String?,
        isImported: Boolean,
        userAgent: String? = null,
        httpReferrer: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (streamId <= 0 && streamUrl.isNullOrBlank()) return
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(K_STREAM_ID, streamId)
            .putString(K_TITLE, title.trim().ifEmpty { "Live Channel" })
            .putString(K_URL, streamUrl)
            .putString(K_LOGO, logoUrl)
            .putBoolean(K_IMPORTED, isImported)
            .putString(K_UA, userAgent)
            .putString(K_REF, httpReferrer)
            .putLong(K_WATCHED_MS, nowMs)
            .apply()
    }

    fun load(context: Context): LastWatchedLive? {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val watched = p.getLong(K_WATCHED_MS, 0L)
        if (watched <= 0L) return null
        val sid = p.getInt(K_STREAM_ID, -1)
        val url = p.getString(K_URL, null)?.takeIf { it.isNotBlank() }
        if (sid <= 0 && url == null) return null
        return LastWatchedLive(
            streamId = sid,
            title = p.getString(K_TITLE, "Live Channel").orEmpty().ifBlank { "Live Channel" },
            streamUrl = url,
            logoUrl = p.getString(K_LOGO, null)?.takeIf { it.isNotBlank() },
            isImported = p.getBoolean(K_IMPORTED, false),
            userAgent = p.getString(K_UA, null)?.takeIf { it.isNotBlank() },
            httpReferrer = p.getString(K_REF, null)?.takeIf { it.isNotBlank() },
            watchedAtMs = watched
        )
    }

    fun computeProgressPercent(startEpochMs: Long, endEpochMs: Long, nowMs: Long): Int {
        if (startEpochMs <= 0L || endEpochMs <= startEpochMs) return 0
        val elapsed = (nowMs - startEpochMs).coerceIn(0L, endEpochMs - startEpochMs)
        return ((elapsed * 100L) / (endEpochMs - startEpochMs)).toInt().coerceIn(0, 100)
    }

    fun formatRemaining(endEpochMs: Long, nowMs: Long): String {
        val remMs = endEpochMs - nowMs
        if (remMs <= 0L) return "Ending"
        val mins = ((remMs + 59_999L) / 60_000L).toInt()
        return if (mins >= 60) "${mins / 60}h ${mins % 60}m left" else "${mins}m left"
    }

    fun formatEndTime(endEpochMs: Long): String {
        if (endEpochMs <= 0L) return ""
        return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(endEpochMs))
    }

    fun buildProgressBar(percent: Int, width: Int = 10): String {
        val p = percent.coerceIn(0, 100)
        val filled = (p * width + 50) / 100
        return buildString(width) {
            repeat(width) { i -> append(if (i < filled) '█' else '░') }
        }
    }
}
