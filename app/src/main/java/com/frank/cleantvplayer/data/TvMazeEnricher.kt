package com.frank.cleantvplayer.data

import android.content.Context
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Stage 3 (v1.50.1-vc112): No-key TVMaze series/episode gap-fill enricher (https://api.tvmaze.com).
 * - 24h local cache, 3s timeout, HTTP 429 rate-limit backoff.
 * - Gap-fill ONLY: never overwrites provider overview or poster.
 * - Required CC BY-SA attribution exposed via [ATTRIBUTION_NOTICE].
 */
object TvMazeEnricher {
    const val API_BASE = "https://api.tvmaze.com/singlesearch/shows"
    const val CACHE_TTL_MS = 24L * 60L * 60L * 1000L
    const val DEFAULT_BACKOFF_MS = 60_000L
    const val ATTRIBUTION_NOTICE =
        "Series metadata gap-fill: TVMaze (https://www.tvmaze.com), licensed under CC BY-SA."

    private const val CACHE_FILE_NAME = "tvmaze_cache.json"
    private const val BACKOFF_PREFS = "daotv_enricher_prefs"
    private const val KEY_TVMAZE_BACKOFF = "tvmaze_backoff_until_ms"
    const val MAX_CACHE_ENTRIES = 200

    data class ShowInfo(
        @SerializedName("queryKey") val queryKey: String,
        @SerializedName("summary") val summary: String? = null,
        @SerializedName("imageUrl") val imageUrl: String? = null,
        @SerializedName("fetchedAtMs") val fetchedAtMs: Long = 0L
    )

    private val gson = Gson()
    private val cache = ConcurrentHashMap<String, ShowInfo>()
    @Volatile private var loaded = false
    @Volatile private var backoffUntilMs = 0L

    fun isBackedOff(nowMs: Long = System.currentTimeMillis()): Boolean = nowMs < backoffUntilMs

    internal fun recordRateLimit(
        retryAfterSeconds: Long? = null,
        nowMs: Long = System.currentTimeMillis(),
        context: Context? = null
    ) {
        val delayMs = ((retryAfterSeconds ?: 60L).coerceIn(5L, 600L)) * 1000L
        val until = nowMs + delayMs
        backoffUntilMs = until
        context?.applicationContext?.getSharedPreferences(BACKOFF_PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putLong(KEY_TVMAZE_BACKOFF, until)?.apply()
    }

    internal fun stripHtml(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        return raw.replace(Regex("<[^>]+>"), "").trim().takeIf { it.isNotBlank() }
    }

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            val file = File(context.applicationContext.filesDir, CACHE_FILE_NAME)
            val result = AtomicFileHelper.readJsonListWithRecovery(file, gson, ShowInfo::class.java)
            if (!result.quarantined) {
                val now = System.currentTimeMillis()
                result.items.forEach { info ->
                    if (info.queryKey.isNotBlank() && (now - info.fetchedAtMs) < CACHE_TTL_MS) {
                        cache[info.queryKey] = info
                    }
                }
            }
            loaded = true
        }
    }

    private fun persist(context: Context) {
        runCatching {
            val pruned = cache.values.sortedByDescending { it.fetchedAtMs }.take(MAX_CACHE_ENTRIES)
            if (pruned.size < cache.size) {
                cache.keys.retainAll(pruned.map { it.queryKey }.toSet())
            }
            val file = File(context.applicationContext.filesDir, CACHE_FILE_NAME)
            AtomicFileHelper.writeTextAtomic(file, gson.toJson(pruned))
        }
    }

    /**
     * Looks up a show ONLY when provider summary or poster is missing.
     * Respects 24h cache, 3s timeout, and HTTP 429 rate-limit backoff.
     */
    fun fetchGapFill(
        context: Context,
        title: String,
        providerSummary: String?,
        providerImageUrl: String?
    ): ShowInfo? {
        if (!com.frank.cleantvplayer.util.FallbackPreferences.isThirdPartyMetadataEnabled(context)) return null
        if (!providerSummary.isNullOrBlank() && !providerImageUrl.isNullOrBlank()) return null
        val key = title.trim().lowercase()
        if (key.isBlank()) return null
        ensureLoaded(context)
        val now = System.currentTimeMillis()
        cache[key]?.let { existing ->
            if ((now - existing.fetchedAtMs) < CACHE_TTL_MS) return existing
        }
        if (isBackedOff(now)) return null
        val url = API_BASE.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("q", title.trim())
            ?.build() ?: return null
        return try {
            val client = MediaApiClient.getInstance(context).okHttpClient.newBuilder()
                .connectTimeout(3, TimeUnit.SECONDS)
                .readTimeout(3, TimeUnit.SECONDS)
                .build()
            client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (resp.code == 429) {
                    recordRateLimit(resp.header("Retry-After")?.toLongOrNull(), now, context)
                    return null
                }
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val obj = JsonParser.parseString(body).asJsonObject
                val summary = stripHtml(obj.get("summary")?.takeIf { !it.isJsonNull }?.asString)
                val imgObj = obj.get("image")?.takeIf { it.isJsonObject }?.asJsonObject
                val img = imgObj?.get("medium")?.takeIf { !it.isJsonNull }?.asString
                    ?: imgObj?.get("original")?.takeIf { !it.isJsonNull }?.asString
                val info = ShowInfo(
                    queryKey = key,
                    summary = summary,
                    imageUrl = img?.takeIf { it.startsWith("https://") },
                    fetchedAtMs = now
                )
                cache[key] = info
                persist(context)
                info
            }
        } catch (_: Exception) {
            null
        }
    }
}
