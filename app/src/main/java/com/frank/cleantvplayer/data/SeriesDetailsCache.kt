package com.frank.cleantvplayer.data

import android.content.Context
import android.os.Build
import com.google.gson.Gson
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * M1 (v1.53.2-vc123): Origin/account-scoped, atomic 6-hour TTL cache for [ListSeason] per seriesId.
 * - Rejects future timestamps (> now + 5 min).
 * - Caps stale offline fallback at 30 days.
 * - Writes atomically via temp file + rename under lock.
 */
object SeriesDetailsCache {
    const val CACHE_TTL_MS = 6L * 60L * 60L * 1000L
    const val STALE_CAP_MS = 30L * 24L * 60L * 60L * 1000L
    const val FUTURE_SKEW_MS = 5L * 60L * 1000L
    private const val CACHE_SUBDIR = "series_details_cache"

    private data class CacheEntry(
        val savedAtMs: Long = 0L,
        val details: ListSeason? = null
    )

    private val gson = Gson()
    private val fileLock = Any()
    private val memory = ConcurrentHashMap<String, CacheEntry>()

    fun buildCacheKey(streamId: Int, originKey: String = ""): String {
        val rawOrigin = originKey.trim().lowercase()
        val scope = if (rawOrigin.isEmpty()) "default" else sha256Short(rawOrigin)
        return "${scope}_series_$streamId"
    }

    private fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun resolveOriginKey(context: Context?): String {
        if (context == null) return ""
        return runCatching {
            val base = ProviderConfig.load(context).baseUrl
            val user = AuthRepository(context).getSavedUsername().orEmpty()
            "$base|$user"
        }.getOrDefault("")
    }

    private fun isEntryFresh(savedAtMs: Long, maxAgeMs: Long, nowMs: Long): Boolean {
        if (savedAtMs <= 0L) return false
        if (savedAtMs > nowMs + FUTURE_SKEW_MS) return false
        return (nowMs - savedAtMs) <= maxAgeMs
    }

    fun put(
        context: Context?,
        streamId: Int,
        details: ListSeason,
        nowMs: Long = System.currentTimeMillis(),
        originKey: String? = null
    ) {
        if (streamId <= 0 || details.seasons.isEmpty()) return
        val key = buildCacheKey(streamId, originKey ?: resolveOriginKey(context))
        val entry = CacheEntry(savedAtMs = nowMs, details = details)
        memory[key] = entry
        context?.let { ctx ->
            writeAtomic(File(ctx.applicationContext.cacheDir, CACHE_SUBDIR), "$key.json", entry)
        }
    }

    fun writeAtomic(dir: File, filename: String, payload: Any): Boolean {
        return synchronized(fileLock) {
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                val target = File(dir, filename)
                val tmp = File(dir, "$filename.tmp")
                tmp.writeText(gson.toJson(payload), Charsets.UTF_8)
                // Preserve live target file on rename failure: retry rename once instead of truncating target.
                if (tmp.renameTo(target)) return@runCatching true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val moved = runCatching {
                        java.nio.file.Files.move(
                            tmp.toPath(),
                            target.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE
                        )
                        true
                    }.getOrDefault(false)
                    if (moved) return@runCatching true
                }
                false
            }.getOrDefault(false)
        }
    }

    fun get(
        context: Context?,
        streamId: Int,
        maxAgeMs: Long = CACHE_TTL_MS,
        nowMs: Long = System.currentTimeMillis(),
        originKey: String? = null
    ): ListSeason? {
        if (streamId <= 0) return null
        val key = buildCacheKey(streamId, originKey ?: resolveOriginKey(context))
        memory[key]?.let { entry ->
            if (entry.details != null && isEntryFresh(entry.savedAtMs, maxAgeMs, nowMs)) {
                return entry.details
            }
        }
        val file = context?.let { File(File(it.applicationContext.cacheDir, CACHE_SUBDIR), "$key.json") }
        if (file != null && file.exists()) {
            val parsed = synchronized(fileLock) {
                runCatching {
                    gson.fromJson(file.readText(Charsets.UTF_8), CacheEntry::class.java)
                }.getOrNull()
            }
            if (parsed?.details != null && isEntryFresh(parsed.savedAtMs, maxAgeMs, nowMs)) {
                memory[key] = parsed
                return parsed.details
            }
        }
        return null
    }

    /**
     * Offline fallback capped at 30 days (rejects future timestamps and entries older than 30 days).
     */
    fun getAllowStale(
        context: Context?,
        streamId: Int,
        nowMs: Long = System.currentTimeMillis(),
        originKey: String? = null
    ): ListSeason? = get(context, streamId, maxAgeMs = STALE_CAP_MS, nowMs = nowMs, originKey = originKey)

    fun clearMemoryForTest() {
        memory.clear()
    }

    /**
     * Unified cache-miss fetch with blank-token login + 1 expired-token re-login retry.
     * Caches only non-empty seasons via [put].
     */
    suspend fun fetchWithRelogin(
        context: Context?,
        streamId: Int,
        initialToken: String,
        hasSavedCredentials: Boolean,
        login: suspend () -> String,
        fetch: suspend (token: String) -> ListSeason?,
        allowStaleFallback: Boolean = false
    ): ListSeason? {
        if (streamId <= 0) return null
        get(context, streamId)?.let { return it }
        var token = initialToken
        if (token.isBlank() && hasSavedCredentials) {
            token = try {
                login()
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) {
                ""
            }
        }
        if (token.isNotBlank()) {
            var fetched = try {
                fetch(token)
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
            if ((fetched == null || fetched.seasons.isEmpty()) && hasSavedCredentials) {
                val refreshedToken = try {
                    login()
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    ""
                }
                if (refreshedToken.isNotBlank()) {
                    fetched = try {
                        fetch(refreshedToken)
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    }
                }
            }
            if (fetched != null && fetched.seasons.isNotEmpty()) {
                put(context, streamId, fetched)
                return fetched
            }
        }
        return if (allowStaleFallback) getAllowStale(context, streamId) else null
    }
}
