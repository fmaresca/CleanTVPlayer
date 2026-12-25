package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * M1 (v1.53.1-vc122): 6-hour TTL in-memory + disk cache for [ListSeason] per seriesId.
 * Enables offline Up-Next CW + Watch Next publishing even if connectivity drops before STATE_ENDED.
 */
object SeriesDetailsCache {
    const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L
    private const val CACHE_SUBDIR = "series_details_cache"

    private data class CacheEntry(
        val savedAtMs: Long = 0L,
        val details: ListSeason? = null
    )

    private val gson = Gson()
    private val memory = ConcurrentHashMap<Int, CacheEntry>()

    fun put(context: Context?, streamId: Int, details: ListSeason, nowMs: Long = System.currentTimeMillis()) {
        if (streamId <= 0 || details.seasons.isEmpty()) return
        val entry = CacheEntry(savedAtMs = nowMs, details = details)
        memory[streamId] = entry
        context?.let { ctx ->
            runCatching {
                val dir = File(ctx.applicationContext.cacheDir, CACHE_SUBDIR).apply { if (!exists()) mkdirs() }
                File(dir, "series_$streamId.json").writeText(gson.toJson(entry), Charsets.UTF_8)
            }
        }
    }

    fun get(
        context: Context?,
        streamId: Int,
        maxAgeMs: Long = CACHE_TTL_MS,
        nowMs: Long = System.currentTimeMillis()
    ): ListSeason? {
        if (streamId <= 0) return null
        memory[streamId]?.let { entry ->
            if (entry.details != null && (nowMs - entry.savedAtMs) <= maxAgeMs) {
                return entry.details
            }
        }
        val file = context?.let { File(File(it.applicationContext.cacheDir, CACHE_SUBDIR), "series_$streamId.json") }
        if (file != null && file.exists()) {
            val parsed = runCatching {
                gson.fromJson(file.readText(Charsets.UTF_8), CacheEntry::class.java)
            }.getOrNull()
            if (parsed?.details != null && (nowMs - parsed.savedAtMs) <= maxAgeMs) {
                memory[streamId] = parsed
                return parsed.details
            }
        }
        return null
    }

    /**
     * Returns any cached entry even if stale (used as offline fallback when network is unavailable).
     */
    fun getAllowStale(context: Context?, streamId: Int): ListSeason? =
        get(context, streamId, maxAgeMs = Long.MAX_VALUE)

    fun clearMemoryForTest() {
        memory.clear()
    }
}
