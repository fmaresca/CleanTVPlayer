package com.frank.cleantvplayer.data

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.google.gson.JsonParseException
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Isolated SSRF-safe open-playlist fetcher, 3-tier cross-source alternate matcher,
 * manifest/segment health prober, atomic cache store, circuit breaker, and weekly
 * WorkManager refresh scheduler (zero new permissions required).
 */
object StreamHealthAndAlternateHelper {

    const val MAX_PLAYLIST_BYTES = 5 * 1024 * 1024L       // 5 MB
    const val MAX_MANIFEST_BYTES = 512 * 1024L            // 512 KB
    const val MAX_VARIANT_BYTES = 50 * 1024L              // 50 KB
    const val MAX_REDIRECT_HOPS = 5
    const val MAX_ALTERNATE_ATTEMPTS_PER_TUNE = 5
    const val RUNTIME_COOLDOWN_MS = 20 * 60_000L          // 20 minutes
    const val SUSTAINED_PLAY_COMMIT_MS = 5_000L           // >= 5s before committing last-good

    private const val CACHE_FILE_NAME = "stream_health_cache.json"
    private const val LAST_GOOD_FILE_NAME = "stream_last_good.json"
    private const val WEEKLY_WORK_NAME = "daotv_weekly_playlist_health_refresh"
    private const val MASTER_REFRESH_WORK_NAME = "daotv_master_playlist_refresh_24h"
    private const val PREFS_MASTER_REFRESH = "daotv_master_playlist_prefs"
    private const val KEY_LAST_MASTER_REFRESH_MS = "last_master_refresh_ms"
    private const val KEY_MASTER_ETAG = "master_playlist_etag"
    private const val KEY_MASTER_LAST_MODIFIED = "master_playlist_last_modified"

    const val MASTER_US_ASSET_NAME = "DaoTV_US_English_Free_Master.m3u"
    const val MASTER_US_PRESET_LABEL = "US English Free TV — Master (HTTPS)"
    const val MASTER_US_PRESET_TAG = "us-english-free-master"
    const val MASTER_US_REMOTE_URL = "https://raw.githubusercontent.com/fmaresca/daotv-releases/main/playlists/DaoTV_US_English_Free_Master.m3u"
    const val MASTER_REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1000L

    val PRESET_PLAYLISTS: List<Pair<String, String>> = listOf(
        MASTER_US_PRESET_LABEL to "asset://$MASTER_US_ASSET_NAME",
        "iptv-org Thai" to "https://iptv-org.github.io/iptv/languages/tha.m3u",
        "iptv-org Thailand" to "https://iptv-org.github.io/iptv/countries/th.m3u",
        "iptv-org US" to "https://iptv-org.github.io/iptv/countries/us.m3u",
        "iptv-org News" to "https://iptv-org.github.io/iptv/categories/news.m3u",
        "Free-TV" to "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"
    )

    data class ConditionalFetchResult(
        val code: Int,
        val body: String,
        val etag: String? = null,
        val lastModified: String? = null
    )

    fun isMasterRefreshStale(
        lastRefreshMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        intervalMs: Long = MASTER_REFRESH_INTERVAL_MS
    ): Boolean = lastRefreshMs <= 0L || (nowMs - lastRefreshMs) >= intervalMs

    enum class HealthStatus(val badge: String) {
        HEALTHY("Healthy"),
        SLOW("Slow"),
        DEAD("Dead"),
        BLOCKED_GEO("Blocked/Geo"),
        CLEARTEXT_INCOMPATIBLE("Cleartext incompatible"),
        UNPROBED("Unprobed")
    }

    data class StreamHealthEntry(
        val url: String,
        val status: HealthStatus,
        val latencyMs: Long = -1L,
        val httpCode: Int = 0,
        val geoBlockedFlag: Boolean = false,
        val checkedAtMs: Long = System.currentTimeMillis()
    )

    data class LastGoodEntry(
        val channelKey: String,
        val url: String,
        val bitrateBps: Long = 0L,
        val committedAtMs: Long = System.currentTimeMillis()
    )

    data class HealthCounts(
        val healthy: Int = 0,
        val slow: Int = 0,
        val dead: Int = 0,
        val blocked: Int = 0,
        val cleartextIncompatible: Int = 0
    )

    private val gson = Gson()
    private val runtimeCooldownUntil = ConcurrentHashMap<String, Long>()
    private val memoryHealthCache = ConcurrentHashMap<String, StreamHealthEntry>()
    private val memoryLastGood = ConcurrentHashMap<String, LastGoodEntry>()

    /**
     * Custom OkHttp Dns hook pinning validated public IP addresses to prevent DNS-rebinding TOCTOU.
     */
    private val ssrfSafeDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addrs = Dns.SYSTEM.lookup(hostname)
            if (addrs.isEmpty() || addrs.any { isBlockedAddress(it) }) {
                throw UnknownHostException("Blocked non-public or unsafe address for $hostname")
            }
            return addrs
        }
    }

    /**
     * Dedicated isolated OkHttpClient for untrusted open-playlist imports and health probes.
     * ZERO provider auth headers, ZERO cookies, manual redirect validation (<= 5 hops),
     * DNS-rebinding protection via ssrfSafeDns.
     */
    val isolatedProbeClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(ssrfSafeDns)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .callTimeout(8, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    // --- 3-tier cross-source matcher ---

    private val QUALITY_SUFFIX_REGEX = Regex("@(?:SD|HD|FHD|UHD|4K|720P|1080P|GEO)$", RegexOption.IGNORE_CASE)
    private val BRACKET_TAG_REGEX = Regex("\\[[^\\]]*]|\\([^)]*\\)")
    private val RESOLUTION_TAG_REGEX = Regex("\\b(?:480p|720p|1080p|2160p|4k|fhd|uhd|hd|sd)\\b", RegexOption.IGNORE_CASE)
    private val STREAM_KEY_REGEX = Regex("([A-Z0-9]{4,}_[A-Z0-9_]{3,})", RegexOption.IGNORE_CASE)

    fun normalizeTvgId(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val normalized = raw.trim().replace(QUALITY_SUFFIX_REGEX, "").lowercase(Locale.US).trim()
        return normalized.ifBlank { null }
    }

    fun normalizeChannelName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return raw
            .replace(BRACKET_TAG_REGEX, " ")
            .replace(RESOLUTION_TAG_REGEX, " ")
            .replace(Regex("[^a-zA-Z0-9\\u0E00-\\u0E7F]+"), " ")
            .trim()
            .lowercase(Locale.US)
    }

    fun extractStreamPathKey(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val path = url.toHttpUrlOrNull()?.encodedPath ?: return null
        return STREAM_KEY_REGEX.find(path)?.groupValues?.getOrNull(1)?.uppercase(Locale.US)
    }

    fun hasGeoBlockedTag(rawTitle: String?): Boolean {
        return rawTitle?.contains("[Geo-blocked]", ignoreCase = true) == true
    }

    /**
     * Tier 1: normalized tvg-id
     * Tier 2: normalized name
     * Tier 3: shared safe stream path key (e.g., N12LH_WEST_A1)
     */
    fun isMatchingAlternate(
        targetTvgId: String?,
        targetName: String?,
        targetUrl: String?,
        candidate: ImportedChannel
    ): Boolean {
        val tId = normalizeTvgId(targetTvgId)
        val cId = normalizeTvgId(candidate.tvgId)
        if (tId != null && cId != null && tId == cId) return true

        val tName = normalizeChannelName(targetName)
        val cName = normalizeChannelName(candidate.name)
        if (tName.length >= 3 && cName.length >= 3 && tName == cName) return true

        val tKey = extractStreamPathKey(targetUrl)
        val cKey = extractStreamPathKey(candidate.streamUrl)
        return tKey != null && cKey != null && tKey == cKey
    }

    // --- SSRF & IP validation ---

    fun isBlockedHostLiteral(host: String?): Boolean {
        if (host.isNullOrBlank()) return true
        val cleaned = host.trim().lowercase(Locale.US).trimEnd('.')
        if (cleaned == "localhost" || cleaned.endsWith(".localhost") || cleaned == "0.0.0.0") return true
        val isLiteralIp = cleaned.matches(Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")) || cleaned.contains(':')
        if (!isLiteralIp) return false
        return runCatching { isBlockedAddress(InetAddress.getByName(cleaned)) }.getOrDefault(true)
    }

    fun isBlockedAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress || addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress) {
            return true
        }
        if (addr.isSiteLocalAddress) return true
        return when (addr) {
            is Inet4Address -> {
                val b = addr.address
                val b0 = b[0].toInt() and 0xFF
                val b1 = b[1].toInt() and 0xFF
                // 0.0.0.0/8, 10.0.0.0/8, 100.64.0.0/10 (CGNAT), 127.0.0.0/8, 169.254.0.0/16, 172.16.0.0/12, 192.168.0.0/16
                b0 == 0 || b0 == 10 || b0 == 127 ||
                    (b0 == 100 && b1 in 64..127) ||
                    (b0 == 169 && b1 == 254) ||
                    (b0 == 172 && b1 in 16..31) ||
                    (b0 == 192 && b1 == 168)
            }
            is Inet6Address -> {
                val b0 = addr.address[0].toInt() and 0xFF
                // fc00::/7 unique local, fe80::/10 link-local
                (b0 and 0xFE) == 0xFC || addr.isLinkLocalAddress || addr.isLoopbackAddress
            }
            else -> false
        }
    }

    fun validateExternalUrl(url: String, requireHttps: Boolean): Boolean {
        val parsed = url.trim().toHttpUrlOrNull() ?: return false
        if (requireHttps && !parsed.scheme.equals("https", ignoreCase = true)) return false
        if (!parsed.scheme.equals("http", ignoreCase = true) && !parsed.scheme.equals("https", ignoreCase = true)) {
            return false
        }
        return runCatching {
            val addrs = InetAddress.getAllByName(parsed.host)
            addrs.isNotEmpty() && addrs.none { isBlockedAddress(it) }
        }.getOrDefault(false)
    }

    /**
     * Safe GET with manual redirect validation (<= 5 hops) and hard byte limit.
     * Never leaks provider auth headers or cookies.
     */
    @Throws(IOException::class)
    fun fetchBounded(
        url: String,
        requireHttps: Boolean,
        maxBytes: Long,
        userAgent: String? = null,
        referer: String? = null
    ): Pair<Int, String> {
        val r = fetchBoundedConditional(url, requireHttps, maxBytes, userAgent, referer, null, null)
        return r.code to r.body
    }

    /**
     * Safe conditional GET supporting `If-None-Match` (ETag) and `If-Modified-Since`
     * so unchanged remote playlists return HTTP 304 with zero body download or re-parse.
     */
    @Throws(IOException::class)
    fun fetchBoundedConditional(
        url: String,
        requireHttps: Boolean,
        maxBytes: Long,
        userAgent: String? = null,
        referer: String? = null,
        ifNoneMatch: String? = null,
        ifModifiedSince: String? = null
    ): ConditionalFetchResult {
        var currentUrl = url.trim()
        val initialHost = currentUrl.toHttpUrlOrNull()?.host
        val safeUa = M3uParser.sanitizeHeaderValue(userAgent) ?: "DaoTV/Playlist"
        val safeRef = M3uParser.sanitizeHeaderValue(referer)

        for (hop in 0..MAX_REDIRECT_HOPS) {
            if (!validateExternalUrl(currentUrl, requireHttps)) {
                throw IOException("Blocked unsafe or non-HTTPS URL")
            }
            val currentHost = currentUrl.toHttpUrlOrNull()?.host
            val reqBuilder = Request.Builder()
                .url(currentUrl)
                .header("User-Agent", safeUa)
            if (!ifNoneMatch.isNullOrBlank()) {
                reqBuilder.header("If-None-Match", ifNoneMatch)
            }
            if (!ifModifiedSince.isNullOrBlank()) {
                reqBuilder.header("If-Modified-Since", ifModifiedSince)
            }
            // Send configured Referer on initial hop (including cross-host IPTV streams),
            // and strip it strictly on cross-origin redirect hops.
            if (safeRef != null && (hop == 0 || (initialHost != null && currentHost.equals(initialHost, ignoreCase = true)))) {
                reqBuilder.header("Referer", safeRef)
            }
            isolatedProbeClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.isRedirect) {
                    if (hop >= MAX_REDIRECT_HOPS) {
                        throw IOException("Too many redirects (>$MAX_REDIRECT_HOPS)")
                    }
                    val location = resp.header("Location") ?: throw IOException("Redirect missing Location")
                    val resolved = resp.request.url.resolve(location)?.toString()
                        ?: throw IOException("Invalid redirect target")
                    currentUrl = resolved
                    return@use
                }
                if (resp.code == 304) {
                    return ConditionalFetchResult(
                        code = 304,
                        body = "",
                        etag = resp.header("ETag") ?: ifNoneMatch,
                        lastModified = resp.header("Last-Modified") ?: ifModifiedSince
                    )
                }
                val body = resp.body ?: return ConditionalFetchResult(
                    code = resp.code,
                    body = "",
                    etag = resp.header("ETag"),
                    lastModified = resp.header("Last-Modified")
                )
                val source = body.source()
                source.request(maxBytes + 1)
                if (source.buffer.size > maxBytes) {
                    throw IOException("Response exceeds size cap ($maxBytes bytes)")
                }
                return ConditionalFetchResult(
                    code = resp.code,
                    body = source.buffer.readUtf8(),
                    etag = resp.header("ETag"),
                    lastModified = resp.header("Last-Modified")
                )
            }
        }
        throw IOException("Redirect loop detected")
    }

    // --- Health probe ---

    fun probeStream(channel: ImportedChannel): StreamHealthEntry {
        val url = channel.streamUrl.trim()
        val geoFlag = hasGeoBlockedTag(channel.name)
        if (url.startsWith("http://", ignoreCase = true)) {
            return StreamHealthEntry(
                url = url,
                status = HealthStatus.CLEARTEXT_INCOMPATIBLE,
                geoBlockedFlag = geoFlag
            ).also { memoryHealthCache[url] = it }
        }
        val start = System.currentTimeMillis()
        val entry = try {
            val (code, body) = fetchBounded(
                url = url,
                requireHttps = true,
                maxBytes = MAX_MANIFEST_BYTES,
                userAgent = channel.userAgent,
                referer = channel.httpReferrer
            )
            val elapsed = (System.currentTimeMillis() - start).coerceAtLeast(0L)
            val status = when {
                code == 403 || code == 451 -> HealthStatus.BLOCKED_GEO
                code !in 200..299 -> HealthStatus.DEAD
                !isValidManifestBody(body) -> HealthStatus.DEAD
                elapsed > 3000L -> HealthStatus.SLOW
                else -> HealthStatus.HEALTHY
            }
            StreamHealthEntry(
                url = url,
                status = status,
                latencyMs = elapsed,
                httpCode = code,
                geoBlockedFlag = geoFlag
            )
        } catch (_: Exception) {
            StreamHealthEntry(
                url = url,
                status = HealthStatus.DEAD,
                latencyMs = System.currentTimeMillis() - start,
                geoBlockedFlag = geoFlag
            )
        }
        memoryHealthCache[url] = entry
        return entry
    }

    fun isValidManifestBody(body: String): Boolean {
        val trimmed = body.trimStart()
        return trimmed.startsWith("#EXTM3U", ignoreCase = true) ||
            trimmed.startsWith("<MPD", ignoreCase = true) ||
            trimmed.contains("<MPD", ignoreCase = true)
    }

    // --- Circuit breaker & last-good ---

    fun recordRuntimeFailure(url: String) {
        runtimeCooldownUntil[url] = System.currentTimeMillis() + RUNTIME_COOLDOWN_MS
    }

    fun isInCooldown(url: String): Boolean {
        val until = runtimeCooldownUntil[url] ?: return false
        if (System.currentTimeMillis() >= until) {
            runtimeCooldownUntil.remove(url)
            return false
        }
        return true
    }

    fun commitLastGood(context: Context, channelKey: String, url: String, bitrateBps: Long = 0L) {
        val entry = LastGoodEntry(channelKey, url, bitrateBps, System.currentTimeMillis())
        memoryLastGood[channelKey] = entry
        runtimeCooldownUntil.remove(url)
        saveLastGoodCache(context)
    }

    fun getLastGood(channelKey: String): LastGoodEntry? = memoryLastGood[channelKey]

    fun getHealthCounts(): HealthCounts {
        var healthy = 0
        var slow = 0
        var dead = 0
        var blocked = 0
        var cleartext = 0
        memoryHealthCache.values.forEach {
            when (it.status) {
                HealthStatus.HEALTHY -> healthy++
                HealthStatus.SLOW -> slow++
                HealthStatus.DEAD -> dead++
                HealthStatus.BLOCKED_GEO -> blocked++
                HealthStatus.CLEARTEXT_INCOMPATIBLE -> cleartext++
                HealthStatus.UNPROBED -> Unit
            }
        }
        return HealthCounts(healthy, slow, dead, blocked, cleartext)
    }

    fun getHealthForUrl(url: String): StreamHealthEntry? = memoryHealthCache[url.trim()]

    fun formatHealthBadge(url: String?, name: String?): String {
        val healthEntry = if (!url.isNullOrBlank()) getHealthForUrl(url) else null
        return when {
            healthEntry != null -> " • ${healthEntry.status.badge}" +
                (if (healthEntry.geoBlockedFlag && healthEntry.status != HealthStatus.BLOCKED_GEO) " [Geo-blocked]" else "")
            !name.isNullOrBlank() && hasGeoBlockedTag(name) -> " • [Geo-blocked]"
            else -> ""
        }
    }

    fun healthSortRank(url: String?): Int {
        if (url.isNullOrBlank()) return 3
        val health = memoryHealthCache[url.trim()]?.status ?: HealthStatus.UNPROBED
        val cooling = isInCooldown(url)
        return when {
            health == HealthStatus.HEALTHY && !cooling -> 0
            health == HealthStatus.SLOW && !cooling -> 1
            health == HealthStatus.UNPROBED && !cooling -> 2
            cooling -> 3
            health == HealthStatus.BLOCKED_GEO -> 4
            else -> 5
        }
    }

    fun sortChannelsHealthyFirst(channels: List<Channel>): List<Channel> =
        channels.sortedBy { healthSortRank(it.streamUrl) }

    fun sortImportedHealthyFirst(channels: List<ImportedChannel>): List<ImportedChannel> =
        channels.sortedBy { healthSortRank(it.streamUrl) }

    fun getAlternatesFor(
        context: Context,
        targetTvgId: String?,
        targetName: String?,
        targetUrl: String?
    ): List<ImportedChannel> {
        val all = ImportedChannelRepository.getInstance(context).getChannels()
        val channelKey = normalizeTvgId(targetTvgId) ?: normalizeChannelName(targetName)
        val lastGoodUrl = if (channelKey.isNotBlank()) memoryLastGood[channelKey]?.url else null
        return all
            .filter { isMatchingAlternate(targetTvgId, targetName, targetUrl, it) }
            .distinctBy { it.streamUrl }
            .sortedBy { ch ->
                val health = memoryHealthCache[ch.streamUrl]?.status ?: HealthStatus.UNPROBED
                when {
                    lastGoodUrl != null && ch.streamUrl == lastGoodUrl && !isInCooldown(ch.streamUrl) -> 0
                    health == HealthStatus.HEALTHY && !isInCooldown(ch.streamUrl) -> 1
                    health == HealthStatus.SLOW && !isInCooldown(ch.streamUrl) -> 2
                    health == HealthStatus.UNPROBED && !isInCooldown(ch.streamUrl) -> 3
                    isInCooldown(ch.streamUrl) -> 4
                    health == HealthStatus.BLOCKED_GEO -> 5
                    else -> 6
                }
            }
    }

    suspend fun probeChannelsBounded(
        channels: List<ImportedChannel>,
        maxConcurrency: Int = 5
    ): HealthCounts = coroutineScope {
        val sem = Semaphore(maxConcurrency.coerceIn(1, 6))
        channels.map { ch ->
            async {
                sem.withPermit {
                    probeStream(ch)
                }
            }
        }.awaitAll()
        getHealthCounts()
    }

    // --- Atomic cache persistence with corrupt-file quarantine ---

    fun saveHealthCache(context: Context) {
        try {
            val file = File(context.filesDir, CACHE_FILE_NAME)
            val json = gson.toJson(memoryHealthCache.values.toList())
            AtomicFileHelper.writeTextAtomic(file, json)
        } catch (_: IOException) {
            // Preserve previous cache on transient IOException
        }
    }

    fun loadHealthCache(context: Context) {
        val file = File(context.filesDir, CACHE_FILE_NAME)
        if (!file.exists()) return
        try {
            val type = object : TypeToken<List<StreamHealthEntry>>() {}.type
            val list: List<StreamHealthEntry> = gson.fromJson(file.readText(), type) ?: return
            list.forEach { memoryHealthCache[it.url] = it }
        } catch (_: JsonParseException) {
            runCatching { AtomicFileHelper.quarantineFile(file) }
        } catch (_: IOException) {
            // Transient I/O failure — keep file untouched
        }
    }

    fun loadLastGoodCache(context: Context) {
        val file = File(context.filesDir, LAST_GOOD_FILE_NAME)
        if (!file.exists()) return
        try {
            val type = object : TypeToken<List<LastGoodEntry>>() {}.type
            val list: List<LastGoodEntry> = gson.fromJson(file.readText(), type) ?: return
            list.forEach { memoryLastGood[it.channelKey] = it }
        } catch (_: JsonParseException) {
            runCatching { AtomicFileHelper.quarantineFile(file) }
        } catch (_: IOException) {
            // Transient I/O failure — keep file untouched
        }
    }

    private fun saveLastGoodCache(context: Context) {
        try {
            val file = File(context.filesDir, LAST_GOOD_FILE_NAME)
            val json = gson.toJson(memoryLastGood.values.toList())
            AtomicFileHelper.writeTextAtomic(file, json)
        } catch (_: IOException) {
            // Preserve previous cache on transient IOException
        }
    }

    // --- Weekly WorkManager refresh (zero new permissions) ---

    fun scheduleWeeklyRefresh(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<PlaylistHealthRefreshWorker>(7, TimeUnit.DAYS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
            WEEKLY_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    /**
     * Non-blocking 24h staleness-gated enqueue for the bundled Master US playlist
     * reusing the existing [PlaylistHealthRefreshWorker] (zero parallel workers).
     */
    fun enqueueMasterRefreshIfStale(context: Context) {
        val appCtx = context.applicationContext
        val repo = ImportedChannelRepository.getInstance(appCtx)
        val hasMaster = repo.getSourceUrl() == MASTER_US_PRESET_TAG ||
            repo.getSourceUrl() == MASTER_US_REMOTE_URL ||
            repo.getChannels().any { it.sourceUrl == MASTER_US_PRESET_TAG }
        if (!hasMaster) return

        val prefs = appCtx.getSharedPreferences(PREFS_MASTER_REFRESH, Context.MODE_PRIVATE)
        val lastMs = prefs.getLong(KEY_LAST_MASTER_REFRESH_MS, 0L)
        if (!isMasterRefreshStale(lastMs)) return

        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val req = androidx.work.OneTimeWorkRequestBuilder<PlaylistHealthRefreshWorker>()
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(appCtx).enqueueUniqueWork(
            MASTER_REFRESH_WORK_NAME,
            androidx.work.ExistingWorkPolicy.KEEP,
            req
        )
    }

    internal fun getMasterEtag(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS_MASTER_REFRESH, Context.MODE_PRIVATE)
            .getString(KEY_MASTER_ETAG, null)

    internal fun getMasterLastModified(context: Context): String? =
        context.applicationContext.getSharedPreferences(PREFS_MASTER_REFRESH, Context.MODE_PRIVATE)
            .getString(KEY_MASTER_LAST_MODIFIED, null)

    internal fun recordMasterRefresh(
        context: Context,
        etag: String?,
        lastModified: String?,
        nowMs: Long = System.currentTimeMillis()
    ) {
        context.applicationContext.getSharedPreferences(PREFS_MASTER_REFRESH, Context.MODE_PRIVATE)
            .edit()
            .putLong(KEY_LAST_MASTER_REFRESH_MS, nowMs)
            .putString(KEY_MASTER_ETAG, etag)
            .putString(KEY_MASTER_LAST_MODIFIED, lastModified)
            .apply()
    }
}

class PlaylistHealthRefreshWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        return try {
            StreamHealthAndAlternateHelper.loadHealthCache(applicationContext)
            StreamHealthAndAlternateHelper.loadLastGoodCache(applicationContext)
            val repo = ImportedChannelRepository.getInstance(applicationContext)
            val savedSource = repo.getSourceUrl()
            val hasMaster = savedSource == StreamHealthAndAlternateHelper.MASTER_US_PRESET_TAG ||
                savedSource == StreamHealthAndAlternateHelper.MASTER_US_REMOTE_URL ||
                repo.getChannels().any { it.sourceUrl == StreamHealthAndAlternateHelper.MASTER_US_PRESET_TAG }

            if (hasMaster) {
                runCatching {
                    val existingUrls = repo.getChannels()
                        .filter { it.sourceUrl == StreamHealthAndAlternateHelper.MASTER_US_PRESET_TAG }
                        .map { it.streamUrl }
                        .toSet()
                    val res = StreamHealthAndAlternateHelper.fetchBoundedConditional(
                        url = StreamHealthAndAlternateHelper.MASTER_US_REMOTE_URL,
                        requireHttps = true,
                        maxBytes = StreamHealthAndAlternateHelper.MAX_PLAYLIST_BYTES,
                        ifNoneMatch = StreamHealthAndAlternateHelper.getMasterEtag(applicationContext),
                        ifModifiedSince = StreamHealthAndAlternateHelper.getMasterLastModified(applicationContext)
                    )
                    when {
                        res.code == 304 -> {
                            StreamHealthAndAlternateHelper.recordMasterRefresh(
                                applicationContext, res.etag, res.lastModified
                            )
                        }
                        res.code in 200..299 && res.body.isNotBlank() -> {
                            val parsed = M3uParser.parse(
                                res.body,
                                sourceUrl = StreamHealthAndAlternateHelper.MASTER_US_PRESET_TAG,
                                requireHttps = true
                            )
                            if (parsed.imported.size >= 500) {
                                // Safe merge preserving Favorites, CustomChannelGroupsStore & lastGood
                                repo.saveOrUpdatePlaylist(
                                    parsed.imported,
                                    playlistTag = StreamHealthAndAlternateHelper.MASTER_US_PRESET_TAG
                                )
                                StreamHealthAndAlternateHelper.recordMasterRefresh(
                                    applicationContext, res.etag, res.lastModified
                                )
                                val changedOrNew = parsed.imported.filter { it.streamUrl !in existingUrls }
                                if (changedOrNew.isNotEmpty()) {
                                    StreamHealthAndAlternateHelper.probeChannelsBounded(changedOrNew, maxConcurrency = 5)
                                    StreamHealthAndAlternateHelper.saveHealthCache(applicationContext)
                                }
                            }
                        }
                    }
                }
            } else if (!savedSource.isNullOrBlank() && savedSource.startsWith("https://", ignoreCase = true)) {
                runCatching {
                    val (code, body) = StreamHealthAndAlternateHelper.fetchBounded(
                        url = savedSource,
                        requireHttps = true,
                        maxBytes = StreamHealthAndAlternateHelper.MAX_PLAYLIST_BYTES
                    )
                    if (code in 200..299 && body.isNotBlank()) {
                        val parsed = M3uParser.parse(body, sourceUrl = savedSource, requireHttps = true)
                        if (parsed.imported.isNotEmpty()) {
                            repo.saveOrUpdatePlaylist(parsed.imported, playlistTag = savedSource)
                        }
                    }
                }
            }
            if (!hasMaster) {
                val channels = repo.getChannels()
                StreamHealthAndAlternateHelper.probeChannelsBounded(channels, maxConcurrency = 5)
                StreamHealthAndAlternateHelper.saveHealthCache(applicationContext)
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}
