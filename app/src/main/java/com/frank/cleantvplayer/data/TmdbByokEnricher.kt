package com.frank.cleantvplayer.data

import android.content.Context
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.frank.cleantvplayer.util.ByokKeyStore
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Stage 4/vc115: Optional BYOK TMDB enricher (NO baked API key).
 * - Gap-fill ONLY: provider poster/overview always win.
 * - Uses uncached OkHttp client (`cache(null)`) so `?api_key=...` NEVER touches plaintext `http_cache`.
 * - Supports both v3 `api_key` and v4 JWT `Authorization: Bearer` tokens.
 * - Enforces cache TTL <= 6 months (180 days), max 200 entries, and persisted HTTP 429 backoff.
 */
object TmdbByokEnricher {
    const val API_BASE = "https://api.themoviedb.org/3/search/multi"
    const val MAX_CACHE_TTL_MS = 180L * 24L * 60L * 60L * 1000L
    const val MAX_CACHE_ENTRIES = 200
    const val ATTRIBUTION_NOTICE =
        "This product uses the TMDB API but is not endorsed or certified by TMDB."

    private const val CACHE_FILE_NAME = "tmdb_byok_cache.json"
    private const val BACKOFF_PREFS = "daotv_enricher_prefs"
    private const val KEY_TMDB_BACKOFF = "tmdb_backoff_until_ms"

    data class TmdbEntry(
        @SerializedName("queryKey") val queryKey: String,
        @SerializedName("overview") val overview: String? = null,
        @SerializedName("posterUrl") val posterUrl: String? = null,
        @SerializedName("fetchedAtMs") val fetchedAtMs: Long = 0L
    )

    private val gson = Gson()
    private val cache = ConcurrentHashMap<String, TmdbEntry>()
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
            ?.edit()?.putLong(KEY_TMDB_BACKOFF, until)?.apply()
    }

    internal fun isCacheEntryValid(entry: TmdbEntry, nowMs: Long = System.currentTimeMillis()): Boolean {
        return entry.fetchedAtMs > 0L && (nowMs - entry.fetchedAtMs) in 0L..MAX_CACHE_TTL_MS
    }

    internal fun buildRequest(title: String, language: String, apiKey: String): Request? {
        val isBearerToken = apiKey.startsWith("eyJ")
        val url = API_BASE.toHttpUrlOrNull()?.newBuilder()
            ?.apply { if (!isBearerToken) addQueryParameter("api_key", apiKey) }
            ?.addQueryParameter("query", title.trim())
            ?.addQueryParameter("language", language)
            ?.build() ?: return null
        val rb = Request.Builder().url(url)
        if (isBearerToken) rb.header("Authorization", "Bearer $apiKey")
        return rb.build()
    }

    fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            backoffUntilMs = maxOf(
                backoffUntilMs,
                context.applicationContext.getSharedPreferences(BACKOFF_PREFS, Context.MODE_PRIVATE)
                    .getLong(KEY_TMDB_BACKOFF, 0L)
            )
            val file = File(context.applicationContext.filesDir, CACHE_FILE_NAME)
            val res = AtomicFileHelper.readJsonListWithRecovery(file, gson, TmdbEntry::class.java)
            if (!res.quarantined) {
                val now = System.currentTimeMillis()
                res.items.forEach { entry ->
                    if (entry.queryKey.isNotBlank() && isCacheEntryValid(entry, now)) {
                        cache[entry.queryKey] = entry
                    }
                }
            }
            loaded = true
        }
    }

    private fun persist(context: Context) {
        runCatching {
            val pruned = cache.values
                .sortedByDescending { it.fetchedAtMs }
                .take(MAX_CACHE_ENTRIES)
            if (pruned.size < cache.size) {
                val keep = pruned.map { it.queryKey }.toSet()
                cache.keys.retainAll(keep)
            }
            val file = File(context.applicationContext.filesDir, CACHE_FILE_NAME)
            AtomicFileHelper.writeTextAtomic(file, gson.toJson(pruned))
        }
    }

    fun fetchGapFill(
        context: Context,
        title: String,
        language: String = "en-US",
        providerOverview: String?,
        providerPosterUrl: String?
    ): TmdbEntry? {
        if (!com.frank.cleantvplayer.util.FallbackPreferences.isThirdPartyMetadataEnabled(context)) return null
        if (!providerOverview.isNullOrBlank() && !providerPosterUrl.isNullOrBlank()) return null
        val apiKey = ByokKeyStore.getTmdbApiKey(context) ?: return null
        if (title.isBlank()) return null
        ensureLoaded(context)
        val key = "${language.lowercase()}|${title.trim().lowercase()}"
        val now = System.currentTimeMillis()
        cache[key]?.let { existing ->
            if (isCacheEntryValid(existing, now)) return existing
        }
        if (isBackedOff(now)) return null
        val request = buildRequest(title, language, apiKey) ?: return null
        return try {
            // SECURITY: Always disable OkHttp disk cache so API keys never reach plaintext http_cache.
            val client = MediaApiClient.getInstance(context).streamingOkHttpClient.newBuilder()
                .cache(null)
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .build()
            client.newCall(request).execute().use { resp ->
                if (resp.code == 429) {
                    recordRateLimit(resp.header("Retry-After")?.toLongOrNull(), now, context)
                    return null
                }
                if (!resp.isSuccessful) return null
                val body = resp.body?.string() ?: return null
                val results = JsonParser.parseString(body).asJsonObject
                    .getAsJsonArray("results") ?: return null
                if (results.size() == 0) return null
                val first = results.get(0).asJsonObject
                val overview = first.get("overview")?.takeIf { !it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotEmpty() }
                val posterPath = first.get("poster_path")?.takeIf { !it.isJsonNull }?.asString?.trim()?.takeIf { it.isNotEmpty() }
                val posterUrl = posterPath?.let { "https://image.tmdb.org/t/p/w500$it" }
                val entry = TmdbEntry(queryKey = key, overview = overview, posterUrl = posterUrl, fetchedAtMs = now)
                cache[key] = entry
                persist(context)
                entry
            }
        } catch (_: Exception) {
            null
        }
    }
}
