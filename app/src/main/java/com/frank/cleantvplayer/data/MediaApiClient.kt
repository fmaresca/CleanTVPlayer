package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class EndpointDiagnostics(
    val endpointName: String,
    val url: String,
    val lastStatusCode: Int,
    val lastErrorMessage: String?,
    val lastTimestampMs: Long,
    val itemCount: Int
)

class MediaApiClient private constructor(context: Context) {
    private val appContext = context.applicationContext
    @Volatile
    private var config = ProviderConfig.load(appContext)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    fun reloadConfig() {
        config = ProviderConfig.load(appContext)
    }

    val diagnosticsMap = ConcurrentHashMap<String, EndpointDiagnostics>()

    val sharedConnectionPool: okhttp3.ConnectionPool = okhttp3.ConnectionPool(8, 5, TimeUnit.MINUTES)
    val sharedDispatcher: okhttp3.Dispatcher = okhttp3.Dispatcher()

    private val metadataHttpCache: okhttp3.Cache by lazy {
        okhttp3.Cache(java.io.File(appContext.cacheDir, "http_cache"), 30L * 1024L * 1024L)
    }

    private fun buildDns(): okhttp3.Dns {
        val dohEnabled = runCatching {
            com.frank.cleantvplayer.util.FallbackPreferences.isDnsOverHttpsEnabled(appContext)
        }.getOrDefault(false)
        if (!dohEnabled) return okhttp3.Dns.SYSTEM
        val bootstrapClient = OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
        val doh = runCatching {
            okhttp3.dnsoverhttps.DnsOverHttps.Builder()
                .client(bootstrapClient)
                .url("https://1.1.1.1/dns-query".toHttpUrlOrNull()!!)
                .bootstrapDnsHosts(
                    java.net.InetAddress.getByName("1.1.1.1"),
                    java.net.InetAddress.getByName("1.0.0.1")
                )
                .build()
        }.getOrNull() ?: return okhttp3.Dns.SYSTEM
        return object : okhttp3.Dns {
            override fun lookup(hostname: String): List<java.net.InetAddress> {
                if (hostname.equals("localhost", ignoreCase = true) ||
                    hostname == "127.0.0.1" ||
                    hostname == "::1"
                ) {
                    return okhttp3.Dns.SYSTEM.lookup(hostname)
                }
                return try {
                    doh.lookup(hostname)
                } catch (_: Exception) {
                    okhttp3.Dns.SYSTEM.lookup(hostname)
                }
            }
        }
    }

    /** Metadata/catalog HTTP client with bounded 30 MB disk cache (auth & mutations excluded). */
    val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .dns(buildDns())
            .cache(metadataHttpCache)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .addInterceptor(buildRetryInterceptor { config.userAgent })
            .build()
    }

    /** Shared uncached HTTP/2 client for live video streams (OkHttpDataSource) and Glide artwork. */
    val streamingOkHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(sharedConnectionPool)
            .dispatcher(sharedDispatcher)
            .dns(buildDns())
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    data class HttpResponse(
        val statusCode: Int,
        val body: String?,
        val errorMessage: String?
    )

    fun executeGet(url: String, headers: Map<String, String> = emptyMap()): HttpResponse {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        val request = builder.build()
        return try {
            okHttpClient.newCall(request).execute().use { resp ->
                val body = resp.body?.string()
                HttpResponse(
                    statusCode = resp.code,
                    body = body,
                    errorMessage = if (resp.isSuccessful) null else "HTTP ${resp.code}: ${resp.message}"
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
            HttpResponse(
                statusCode = -1,
                body = null,
                errorMessage = e.message ?: "Network error"
            )
        }
    }

    fun get(url: String): String? {
        return executeGet(url).body
    }

    fun getWithAuth(url: String, token: String): HttpResponse {
        val headers = if (token.isNotBlank()) mapOf("Authorization" to "Bearer $token") else emptyMap()
        return executeGet(url, headers)
    }

    fun executePostJson(url: String, jsonBody: String): HttpResponse {
        val body = jsonBody.toRequestBody(jsonMediaType)
        val request = Request.Builder().url(url).post(body).build()
        return try {
            okHttpClient.newCall(request).execute().use { resp ->
                val respBody = resp.body?.string()
                HttpResponse(
                    statusCode = resp.code,
                    body = respBody,
                    errorMessage = if (resp.isSuccessful) null else "HTTP ${resp.code}: ${resp.message}"
                )
            }
        } catch (e: Exception) {
            e.printStackTrace()
            HttpResponse(
                statusCode = -1,
                body = null,
                errorMessage = e.message ?: "Network error"
            )
        }
    }

    fun postJson(url: String, jsonBody: String): String? {
        return executePostJson(url, jsonBody).body
    }

    fun homeUrl(token: String) = joinUrl(config.baseUrl, config.homePath, token)
    fun moviesListUrl(tag: String, token: String) = joinUrl(config.baseUrl, config.moviesListPath, tag, token)
    fun seriesListUrl(tag: String, token: String) = joinUrl(config.baseUrl, config.seriesListPath, tag, token)
    fun movieDetailUrl(code: Int, token: String) = joinUrl(config.baseUrl, config.movieDetailPath, code.toString(), token)
    fun movieLinksUrl(code: Int, token: String) = joinUrl(config.baseUrl, config.movieLinksPath, code.toString(), token)
    fun seriesSeasonsUrl(code: Int, token: String) = joinUrl(config.baseUrl, config.seriesSeasonsPath, code.toString(), token)
    fun seriesLinksUrl(seriesId: Int, season: Int, episode: Int, token: String) = joinUrl(config.baseUrl, config.seriesLinksPath, seriesId.toString(), season.toString(), episode.toString(), token)
    fun liveLinksUrl(streamId: Int, token: String) = joinUrl(config.baseUrl, config.liveLinksPath, streamId.toString(), token)
    fun searchUrl(query: String, token: String) = joinUrl(config.baseUrl, config.searchPath, query, token)
    fun accountInfoUrl(token: String) = joinUrl(config.baseUrl, "4/accountinfo", token)
    fun supportInfoUrl() = joinUrl(config.baseUrl, "4/support")
    fun statusServicesUrl(token: String) = joinUrl(config.baseUrl, "4/status", token)
    fun tagsUrl(token: String) = joinUrl(config.baseUrl, config.tagsPath, token)

    fun epgUrl(token: String, tag: String? = null): String {
        val builder = config.epgUrl.toHttpUrlOrNull()?.newBuilder()
        if (token.isNotBlank()) {
            builder?.addQueryParameter("token", token)
        }
        if (!tag.isNullOrBlank()) {
            builder?.addQueryParameter("tag", tag)
        }
        return builder?.build()?.toString() ?: run {
            val base = config.epgUrl
            val params = mutableListOf<String>()
            if (token.isNotBlank()) params.add("token=${android.net.Uri.encode(token)}")
            if (!tag.isNullOrBlank()) params.add("tag=${android.net.Uri.encode(tag)}")
            if (params.isEmpty()) base else "$base${if (base.contains('?')) '&' else '?'}${params.joinToString("&")}"
        }
    }

    fun epgTagsUrl(token: String): String {
        val builder = config.epgTagsUrl.toHttpUrlOrNull()?.newBuilder()
        if (token.isNotBlank()) {
            builder?.addQueryParameter("token", token)
        }
        return builder?.build()?.toString() ?: run {
            val base = config.epgTagsUrl
            if (token.isBlank()) base else "$base${if (base.contains('?')) '&' else '?'}token=${android.net.Uri.encode(token)}"
        }
    }



    private fun isValidEpgBody(body: String?): Boolean {
        val bc = EpgTimestampNormalizer.classifyBody(body)
        return bc == EpgTimestampNormalizer.BodyClass.ARRAY || bc == EpgTimestampNormalizer.BodyClass.WRAPPER_DATA
    }

    private fun isEmptyJsonPayload(body: String?): Boolean {
        return !isValidEpgBody(body)
    }

    /**
     * Step 1 (vc98): Dual-auth GET helper for EPG endpoints (query ?token= + Authorization: Bearer).
     * Retries once with query-only if the combined request returns non-200, blank body,
     * or empty JSON payload ("[]", "{}", "null").
     * Never logs raw tokens or full URLs containing tokens.
     */
    @Volatile
    private var memoizedEpgAuthMode: String? = null
    @Volatile
    private var memoizedEpgAuthTokenHash: Int = 0

    internal fun resetEpgAuthMemo() {
        memoizedEpgAuthMode = null
        memoizedEpgAuthTokenHash = 0
    }

    private fun executeEpgGetWithFallback(
        label: String,
        urlWithToken: String,
        token: String
    ): Pair<HttpResponse, String> {
        if (token.isBlank()) {
            val exp = HttpResponse(401, null, "Session expired — please sign in again")
            android.util.Log.w("MediaApiClient", "$label skipped: blank token (401)")
            return exp to "blank_token"
        }
        val tokenHash = token.hashCode()
        val cachedMode = if (memoizedEpgAuthTokenHash == tokenHash) memoizedEpgAuthMode else null

        val result = if (cachedMode == "query_only") {
            val qResp = executeGet(urlWithToken)
            if (qResp.statusCode in 200..299 && !isEmptyJsonPayload(qResp.body)) {
                qResp to "query_only"
            } else {
                val dResp = getWithAuth(urlWithToken, token)
                if (dResp.statusCode in 200..299 && !isEmptyJsonPayload(dResp.body)) {
                    memoizedEpgAuthMode = "query+bearer"
                    memoizedEpgAuthTokenHash = tokenHash
                    dResp to "query+bearer"
                } else {
                    (if (qResp.statusCode > 0) qResp else dResp) to "failed"
                }
            }
        } else {
            val dualResp = getWithAuth(urlWithToken, token)
            if (dualResp.statusCode in 200..299 && !isEmptyJsonPayload(dualResp.body)) {
                memoizedEpgAuthMode = "query+bearer"
                memoizedEpgAuthTokenHash = tokenHash
                dualResp to "query+bearer"
            } else {
                val queryOnlyResp = executeGet(urlWithToken)
                if (queryOnlyResp.statusCode in 200..299 && !isEmptyJsonPayload(queryOnlyResp.body)) {
                    memoizedEpgAuthMode = "query_only"
                    memoizedEpgAuthTokenHash = tokenHash
                    queryOnlyResp to "query_only"
                } else {
                    (if (queryOnlyResp.statusCode > 0) queryOnlyResp else dualResp) to "failed"
                }
            }
        }
        // Step 1.1 (vc104): Coalesce HTTP 401/403 re-auth via single-flight Mutex helper when credentials exist.
        if ((result.first.statusCode == 401 || result.first.statusCode == 403) && token.isNotBlank()) {
            val authRepo = AuthRepository(appContext)
            val savedUser = authRepo.getSavedUsername().orEmpty()
            val savedPass = authRepo.getSavedPassword().orEmpty()
            if (authRepo.hasSavedCredentials() && savedUser.isNotBlank() && savedPass.isNotBlank()) {
                val refreshed = runCatching {
                    kotlinx.coroutines.runBlocking {
                        executeSingleFlightReAuth(
                            failedToken = token,
                            currentTokenProvider = { authRepo.token },
                            performLogin = {
                                val res = authRepo.login(savedUser, savedPass)
                                res.token?.takeIf { it.isNotBlank() }
                            },
                            onTokenRefreshed = { resetEpgAuthMemo() }
                        )
                    }
                }.getOrNull()
                if (!refreshed.isNullOrBlank() && refreshed != token) {
                    val retriedUrl = urlWithToken.replace(token, refreshed)
                    val retryResp = executeGet(retriedUrl)
                    if (retryResp.statusCode in 200..299 && !isEmptyJsonPayload(retryResp.body)) {
                        return retryResp to "reauth_retry"
                    }
                }
            }
        }
        return result
    }

    private val gson = Gson()

    fun getHome(token: String): List<MediaCategory> {
        val url = homeUrl(token)
        val resp = executeGet(url)
        val items: List<MediaCategory> = if (resp.body != null) {
            try {
                gson.fromJson(resp.body, object : TypeToken<List<MediaCategory>>() {}.type) ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        diagnosticsMap["getHome"] = EndpointDiagnostics(
            endpointName = "Featured (getHome)",
            url = url,
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage,
            lastTimestampMs = System.currentTimeMillis(),
            itemCount = items.size
        )
        return items
    }

    fun getMovies(tag: String, token: String): List<MediaItem> {
        val url = moviesListUrl(tag, token)
        val resp = executeGet(url)
        val items: List<MediaItem> = if (resp.body != null) {
            try {
                gson.fromJson(resp.body, object : TypeToken<List<MediaItem>>() {}.type) ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        diagnosticsMap["getMovies"] = EndpointDiagnostics(
            endpointName = "Movies (getMovies)",
            url = url,
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage,
            lastTimestampMs = System.currentTimeMillis(),
            itemCount = items.size
        )
        return items
    }

    fun getSeries(tag: String, token: String): List<MediaItem> {
        val url = seriesListUrl(tag, token)
        val resp = executeGet(url)
        val items: List<MediaItem> = if (resp.body != null) {
            try {
                gson.fromJson(resp.body, object : TypeToken<List<MediaItem>>() {}.type) ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        diagnosticsMap["getSeries"] = EndpointDiagnostics(
            endpointName = "Shows & Series (getSeries)",
            url = url,
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage,
            lastTimestampMs = System.currentTimeMillis(),
            itemCount = items.size
        )
        return items
    }

    fun getLiveChannels(token: String, tag: String? = null): List<Channel> {
        val url = epgUrl(token, tag)
        val (resp, authMode) = executeEpgGetWithFallback("getLiveChannels", url, token)
        var parseError: String? = null
        val items: List<Channel> = if (resp.statusCode in 200..299 && !resp.body.isNullOrBlank()) {
            try {
                val parsed = EpgTimestampNormalizer.parseChannelListJson(resp.body)
                if (parsed.isNotEmpty()) {
                    EpgSanitizer.sanitizeChannels(parsed)
                } else {
                    val fallback = gson.fromJson<List<Channel>>(resp.body, object : TypeToken<List<Channel>>() {}.type) ?: emptyList()
                    EpgSanitizer.sanitizeChannels(fallback)
                }
            } catch (e: Exception) {
                parseError = e.message ?: "Malformed response"
                emptyList()
            }
        } else {
            emptyList()
        }
        val nowMs = System.currentTimeMillis()
        val totalPrograms = items.sumOf { it.allRawPrograms().size }
        val coveringNow = items.count { EpgSanitizer.currentProgram(it, nowMs) != null }
        android.util.Log.i(
            "MediaApiClient",
            "getLiveChannels($authMode) HTTP ${resp.statusCode} count=${items.size} programs=$totalPrograms coveringNow=$coveringNow"
        )
        diagnosticsMap["getLiveChannels"] = EndpointDiagnostics(
            endpointName = "Live Channels (getLiveChannels)",
            url = scrubbedUrlLabel(url, token),
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage ?: parseError ?: "auth=$authMode programs=$totalPrograms coveringNow=$coveringNow",
            lastTimestampMs = nowMs,
            itemCount = items.size
        )
        return items
    }

    fun getDiagnostics(): List<EndpointDiagnostics> {
        return diagnosticsMap.values.sortedBy { it.endpointName }
    }

    fun getMovieDetail(code: Int, token: String): MovieDetailResponse? {
        val raw = get(movieDetailUrl(code, token)) ?: return null
        return try {
            gson.fromJson(raw, MovieDetailResponse::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun getMovieLinks(code: Int, token: String): StreamLinksResponse? {
        val raw = get(movieLinksUrl(code, token)) ?: return null
        return try {
            gson.fromJson(raw, StreamLinksResponse::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun getSeriesLinks(seriesId: Int, season: Int, episode: Int, token: String): StreamLinksResponse? {
        val raw = get(seriesLinksUrl(seriesId, season, episode, token)) ?: return null
        return try {
            gson.fromJson(raw, StreamLinksResponse::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun getLiveLinks(streamId: Int, token: String): StreamLinksResponse? {
        val raw = get(liveLinksUrl(streamId, token)) ?: return null
        return try {
            gson.fromJson(raw, StreamLinksResponse::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun getStreamLinks(
        type: String,
        streamId: Int,
        token: String,
        season: Int = 1,
        episode: Int = 1
    ): StreamLinksResponse? {
        return when (type.uppercase()) {
            "LIVE" -> getLiveLinks(streamId, token)
            "SERIES" -> getSeriesLinks(streamId, season, episode, token)
            else -> getMovieLinks(streamId, token)
        }
    }

    fun search(query: String, token: String): List<MediaItem> {
        val url = searchUrl(query, token)
        val resp = executeGet(url)
        val items: List<MediaItem> = if (resp.body != null) {
            try {
                gson.fromJson(resp.body, object : TypeToken<List<MediaItem>>() {}.type) ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        diagnosticsMap["search"] = EndpointDiagnostics(
            endpointName = "Search",
            url = url,
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage,
            lastTimestampMs = System.currentTimeMillis(),
            itemCount = items.size
        )
        return items
    }

    fun getAccountInfo(token: String): AccountInfo? {
        val raw = get(accountInfoUrl(token)) ?: return null
        return try {
            gson.fromJson(raw, AccountInfo::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun getSupportInfo(): SupportInfo? {
        val raw = get(supportInfoUrl()) ?: return null
        return try {
            gson.fromJson(raw, SupportInfo::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun getTags(token: String): List<Tag> {
        val pathUrl = tagsUrl(token)
        if (token.isBlank()) {
            android.util.Log.w("MediaApiClient", "getTags(blank_token) HTTP 401 count=0")
            diagnosticsMap["getTags"] = EndpointDiagnostics(
                endpointName = "Live Tags (getTags)",
                url = scrubbedUrlLabel(pathUrl, token),
                lastStatusCode = 401,
                lastErrorMessage = "Session expired — sign in again",
                lastTimestampMs = System.currentTimeMillis(),
                itemCount = 0
            )
            return emptyList()
        }

        val queryUrl = joinUrl(config.baseUrl, config.tagsPath).toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("token", token)
            ?.build()?.toString() ?: "${joinUrl(config.baseUrl, config.tagsPath)}?token=${android.net.Uri.encode(token)}"

        val attempts: List<Pair<String, () -> HttpResponse>> = listOf(
            "path+bearer" to { getWithAuth(pathUrl, token) },
            "path_only" to { executeGet(pathUrl) },
            "query+bearer" to { getWithAuth(queryUrl, token) }
        )

        var lastResp = HttpResponse(0, null, "No response")
        var lastMode = "failed"
        var parsed: List<Tag> = emptyList()
        for ((mode, call) in attempts) {
            val resp = call()
            lastResp = resp
            lastMode = mode
            if (resp.statusCode in 200..299 && !isEmptyJsonPayload(resp.body)) {
                val items = CategoryRepository.parseTagsJson(resp.body)
                if (items.isNotEmpty()) {
                    parsed = items
                    break
                }
            }
        }
        android.util.Log.i("MediaApiClient", "getTags($lastMode) HTTP ${lastResp.statusCode} count=${parsed.size}")
        diagnosticsMap["getTags"] = EndpointDiagnostics(
            endpointName = "Live Tags (getTags)",
            url = scrubbedUrlLabel(pathUrl, token),
            lastStatusCode = lastResp.statusCode,
            lastErrorMessage = if (parsed.isNotEmpty()) null else (lastResp.errorMessage ?: "empty"),
            lastTimestampMs = System.currentTimeMillis(),
            itemCount = parsed.size
        )
        return parsed
    }

    fun getEpgTags(token: String): List<Tag> {
        val url = epgTagsUrl(token)
        val (resp, authMode) = executeEpgGetWithFallback("getEpgTags", url, token)
        var parseError: String? = null
        val items: List<Tag> = if (resp.statusCode in 200..299 && !resp.body.isNullOrBlank()) {
            try {
                gson.fromJson(resp.body, object : TypeToken<List<Tag>>() {}.type) ?: emptyList()
            } catch (e: Exception) {
                parseError = e.message ?: "Malformed response"
                emptyList()
            }
        } else {
            emptyList()
        }
        android.util.Log.i("MediaApiClient", "getEpgTags($authMode) HTTP ${resp.statusCode} count=${items.size}")
        diagnosticsMap["getEpgTags"] = EndpointDiagnostics(
            endpointName = "EPG Tags (getEpgTags)",
            url = scrubbedUrlLabel(url, token),
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage ?: parseError,
            lastTimestampMs = System.currentTimeMillis(),
            itemCount = items.size
        )
        return items
    }

    fun getSeriesDetails(seriesId: Int, token: String): ListSeason? {
        val raw = get(seriesSeasonsUrl(seriesId, token)) ?: return null
        return try {
            val result = gson.fromJson(raw, ListSeason::class.java)
            if (result != null && result.seasons.isNotEmpty()) {
                result
            } else {
                val seasonsList: List<SeriesSeason>? = gson.fromJson(raw, object : TypeToken<List<SeriesSeason>>() {}.type)
                if (!seasonsList.isNullOrEmpty()) {
                    ListSeason(name = "", seasons = seasonsList)
                } else null
            }
        } catch (e: Exception) {
            try {
                val seasonsList: List<SeriesSeason>? = gson.fromJson(raw, object : TypeToken<List<SeriesSeason>>() {}.type)
                if (!seasonsList.isNullOrEmpty()) {
                    ListSeason(name = "", seasons = seasonsList)
                } else null
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun parseFavoriteMutationResponse(resp: HttpResponse): FavoritesResponse? {
        if (resp.statusCode !in 200..299) return null
        val trimmed = resp.body?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("true", true) || trimmed == "1" || trimmed.equals("ok", true)) {
            return FavoritesResponse(result = 1, success = true)
        }
        if (trimmed.equals("false", true) || trimmed == "0") {
            return FavoritesResponse(result = 0, success = false)
        }
        return try {
            val parsed = gson.fromJson(trimmed, FavoritesResponse::class.java)
                ?: return FavoritesResponse(result = 1, success = true)
            if (parsed.isExplicitFailure()) {
                parsed.copy(result = 0)
            } else {
                parsed.copy(result = parsed.result ?: 1)
            }
        } catch (_: Exception) {
            FavoritesResponse(result = 1, success = true, message = trimmed)
        }
    }

    fun addFavoriteLive(token: String, req: FavoriteRequest): FavoritesResponse? {
        val url = joinUrl(config.baseUrl, "4/favorite/add", token)
        val body = gson.toJson(req)
        val resp = executePostJson(url, body)
        val parsed = parseFavoriteMutationResponse(resp)
        diagnosticsMap["favoriteSync"] = EndpointDiagnostics(
            endpointName = "Favorites Sync (add)",
            url = url,
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage ?: if (parsed?.isExplicitFailure() == true) parsed.message ?: "Rejected by server" else null,
            lastTimestampMs = System.currentTimeMillis(),
            itemCount = if (parsed != null && !parsed.isExplicitFailure()) 1 else 0
        )
        return parsed
    }

    fun removeFavoriteLive(token: String, req: FavoriteRequest): FavoritesResponse? {
        val url = joinUrl(config.baseUrl, "4/favorite/remove", token)
        val body = gson.toJson(req)
        val resp = executePostJson(url, body)
        val parsed = parseFavoriteMutationResponse(resp)
        diagnosticsMap["favoriteSync"] = EndpointDiagnostics(
            endpointName = "Favorites Sync (remove)",
            url = url,
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage ?: if (parsed?.isExplicitFailure() == true) parsed.message ?: "Rejected by server" else null,
            lastTimestampMs = System.currentTimeMillis(),
            itemCount = if (parsed != null && !parsed.isExplicitFailure()) 1 else 0
        )
        return parsed
    }

    fun saveOrRemoveFavorite(token: String, req: FavoriteRequest, action: Int): FavoritesResponse? {
        return if (action == 1) {
            addFavoriteLive(token, req)
        } else {
            removeFavoriteLive(token, req)
        }
    }

    fun getServerFavorites(token: String): ServerFavoritesResult {
        var url = joinUrl(config.baseUrl, "4/favorite/list", token)
        var resp = executeGet(url)
        if (resp.statusCode == 404) {
            url = joinUrl(config.baseUrl, "4/favorites", token)
            resp = executeGet(url)
        }
        val entries = if (resp.statusCode in 200..299 && !resp.body.isNullOrBlank()) {
            parseServerFavoritesJson(resp.body)
        } else {
            emptyList()
        }
        val authoritative = resp.statusCode in 200..299 && entries != null
        val safeEntries = entries ?: emptyList()
        diagnosticsMap["getFavorites"] = EndpointDiagnostics(
            endpointName = "Favorites (getServerFavorites)",
            url = url,
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage,
            lastTimestampMs = System.currentTimeMillis(),
            itemCount = safeEntries.size
        )
        return ServerFavoritesResult(
            isAuthoritative = authoritative,
            entries = safeEntries,
            statusCode = resp.statusCode,
            errorMessage = resp.errorMessage
        )
    }

    fun reportLiveStreamError(token: String, error: LiveStreamError): String? {
        val url = joinUrl(config.baseUrl, "4/livestreamerror", token)
        val body = gson.toJson(error)
        return postJson(url, body)
    }

    fun getEpgV3(token: String, date: String): List<Channel> {
        val url = config.epgUrl.toHttpUrlOrNull()?.newBuilder()
            ?.apply { if (token.isNotBlank()) addQueryParameter("token", token) }
            ?.addQueryParameter("date", date)
            ?.build()?.toString() ?: run {
            val base = config.epgUrl
            val params = mutableListOf<String>()
            if (token.isNotBlank()) params.add("token=${android.net.Uri.encode(token)}")
            params.add("date=${android.net.Uri.encode(date)}")
            "$base${if (base.contains('?')) '&' else '?'}${params.joinToString("&")}"
        }
        val (resp, authMode) = executeEpgGetWithFallback("getEpgV3", url, token)
        var parseError: String? = null
        val items: List<Channel> = if (resp.statusCode in 200..299 && !resp.body.isNullOrBlank()) {
            try {
                val parsed = EpgTimestampNormalizer.parseChannelListJson(resp.body)
                if (parsed.isNotEmpty()) {
                    parsed
                } else {
                    gson.fromJson<List<Channel>>(resp.body, object : TypeToken<List<Channel>>() {}.type) ?: emptyList()
                }
            } catch (e: Exception) {
                parseError = e.message ?: "Malformed response"
                emptyList()
            }
        } else {
            emptyList()
        }
        val nowMs = System.currentTimeMillis()
        val totalPrograms = items.sumOf { it.allRawPrograms().size }
        val coveringNow = items.count { EpgSanitizer.currentProgram(it, nowMs) != null }
        val isToday = date == EpgCategoryHelper.todayDateStr()
        val diagKey = if (isToday) "getEpgV3_today" else "getEpgV3_tomorrow"
        val diagName = if (isToday) "EPG Guide Today (getEpgV3)" else "EPG Guide Tomorrow (getEpgV3)"
        android.util.Log.i(
            "MediaApiClient",
            "getEpgV3($date,$authMode) HTTP ${resp.statusCode} count=${items.size} programs=$totalPrograms coveringNow=$coveringNow"
        )
        diagnosticsMap[diagKey] = EndpointDiagnostics(
            endpointName = diagName,
            url = scrubbedUrlLabel(url, token),
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage ?: parseError ?: "auth=$authMode date=$date programs=$totalPrograms coveringNow=$coveringNow",
            lastTimestampMs = nowMs,
            itemCount = items.size
        )
        return items
    }

    fun getHistoryPosition(token: String, type: Int, id: Int, episode: Int): Long? {
        val url = joinUrl(config.baseUrl, "4/history", type.toString(), id.toString(), episode.toString(), token)
        val raw = get(url) ?: return null
        return try {
            val json = gson.fromJson(raw, Map::class.java)
            (json["position"] as? Number)?.toLong()
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private val TOKEN_SEGMENT_REGEX = Regex("^[A-Za-z0-9._~-]{20,}$")
        private val reAuthMutex = kotlinx.coroutines.sync.Mutex()

        /**
         * Step 4.3 (vc103): Single-flight Mutex-guarded 401 re-authentication helper.
         * Coalesces concurrent 401 callers into a single re-login attempt instead of
         * firing parallel login storms. If another caller already rotated the token
         * while waiting on the mutex, returns the refreshed token directly.
         */
        suspend fun executeSingleFlightReAuth(
            failedToken: String,
            currentTokenProvider: () -> String,
            performLogin: suspend () -> String?,
            onTokenRefreshed: ((String) -> Unit)? = null
        ): String? = reAuthMutex.withLock {
            val latest = currentTokenProvider()
            if (latest.isNotBlank() && latest != failedToken) {
                return@withLock latest
            }
            val newToken = performLogin()?.takeIf { it.isNotBlank() } ?: return@withLock null
            onTokenRefreshed?.invoke(newToken)
            newToken
        }

        internal fun scrubbedUrlLabel(rawUrl: String, activeToken: String? = null): String {
            val parsed = rawUrl.toHttpUrlOrNull() ?: return "invalid-url"
            val cleanToken = activeToken?.trim().orEmpty()
            val scrubbedSegments = parsed.pathSegments.map { seg ->
                val decoded = runCatching { java.net.URLDecoder.decode(seg, "UTF-8") }.getOrDefault(seg)
                when {
                    seg.isEmpty() -> seg
                    cleanToken.isNotEmpty() && (seg == cleanToken || decoded == cleanToken) -> "<redacted>"
                    seg.length >= 20 && TOKEN_SEGMENT_REGEX.matches(seg) -> "<redacted>"
                    else -> seg
                }
            }
            val path = "/" + scrubbedSegments.joinToString("/")
            return "${parsed.scheme}://${parsed.host}$path"
        }
        private val IDEMPOTENT_METHODS = setOf("GET", "HEAD", "OPTIONS")

        fun buildRetryInterceptor(
            retryBaseDelayMs: Long = 500L,
            userAgentProvider: () -> String = { "DaoTV/1.0" }
        ): okhttp3.Interceptor = okhttp3.Interceptor { chain ->
            val original = chain.request()
            val req = original.newBuilder()
                .header("User-Agent", userAgentProvider())
                .build()

            val isIdempotent = req.method.uppercase() in IDEMPOTENT_METHODS
            val maxAttempts = if (isIdempotent) 3 else 1

            var attempt = 0
            var response: okhttp3.Response? = null
            var lastException: IOException? = null

            while (attempt < maxAttempts) {
                if (chain.call().isCanceled()) {
                    throw IOException("Canceled")
                }
                attempt++
                try {
                    response?.close()
                    response = chain.proceed(req)
                    if (response.isSuccessful || response.code !in 500..599 || attempt == maxAttempts) {
                        return@Interceptor response
                    }
                } catch (e: IOException) {
                    lastException = e
                    if (attempt == maxAttempts || chain.call().isCanceled()) {
                        throw e
                    }
                }
                if (chain.call().isCanceled()) {
                    throw IOException("Canceled")
                }
                if (retryBaseDelayMs > 0L) {
                    try {
                        Thread.sleep(attempt * retryBaseDelayMs)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw IOException("Interrupted")
                    }
                }
            }
            response ?: throw (lastException ?: IOException("Request failed after $maxAttempts attempts"))
        }

        @Volatile
        private var instance: MediaApiClient? = null

        fun getInstance(context: Context): MediaApiClient {
            return instance ?: synchronized(this) {
                instance ?: MediaApiClient(context).also { instance = it }
            }
        }

        fun joinUrl(base: String, vararg segments: String): String {
            val cleanBase = base.trimEnd('/')
            val path = segments.filter { it.isNotBlank() }.joinToString("/") { it.trim('/') }
            return "$cleanBase/$path"
        }

        fun parseServerFavoritesJson(raw: String): List<ServerFavoriteEntry>? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return emptyList()
            return try {
                val root = com.google.gson.JsonParser.parseString(trimmed)
                val array = when {
                    root.isJsonArray -> root.asJsonArray
                    root.isJsonObject -> {
                        val obj = root.asJsonObject
                        val key = listOf("data", "favorites", "items", "channels", "list")
                            .firstOrNull { obj.has(it) && obj.get(it).isJsonArray }
                        if (key != null) obj.getAsJsonArray(key) else return emptyList()
                    }
                    else -> return null
                }
                val result = mutableListOf<ServerFavoriteEntry>()
                for (el in array) {
                    if (el.isJsonPrimitive) {
                        val sid = el.asString.toIntOrNull() ?: continue
                        if (sid > 0) {
                            result.add(ServerFavoriteEntry(id = sid.toString(), streamId = sid, type = "LIVE"))
                        }
                    } else if (el.isJsonObject) {
                        val o = el.asJsonObject
                        fun str(vararg keys: String): String? =
                            keys.firstOrNull { o.has(it) && !o.get(it).isJsonNull }?.let { o.get(it).asString }
                        fun intVal(vararg keys: String): Int? =
                            keys.firstOrNull { o.has(it) && !o.get(it).isJsonNull }?.let {
                                runCatching { o.get(it).asInt }.getOrNull() ?: o.get(it).asString.toIntOrNull()
                            }

                        val streamIdVal = intVal("stream_id", "streamId", "title_id", "titleId", "code", "id") ?: 0
                        if (streamIdVal <= 0) continue

                        val titleType = intVal("title_type", "titleType")
                        val rawType = str("type", "mediaType", "stream_type")?.uppercase()
                        val isSeries = str("is_series")
                        val resolvedType = when {
                            titleType == 1 || rawType == "LIVE" -> "LIVE"
                            titleType == 2 || isSeries == "1" || rawType == "SERIES" -> "SERIES"
                            titleType == 0 || (o.has("title_id") && (intVal("title_id") ?: 0) > 0) -> "MOVIE"
                            rawType == "MOVIE" -> "MOVIE"
                            o.has("stream_id") && (intVal("stream_id") ?: 0) > 0 -> "LIVE"
                            else -> "MOVIE"
                        }

                        result.add(
                            ServerFavoriteEntry(
                                id = streamIdVal.toString(),
                                streamId = streamIdVal,
                                type = resolvedType,
                                title = str("name", "title", "stream_name"),
                                posterUrl = str("stream_icon", "logoUrl", "logo", "cover", "posterUrl"),
                                backdropUrl = str("background", "backdropUrl"),
                                streamUrl = str("live_url", "streamUrl", "url")
                            )
                        )
                    }
                }
                result
            } catch (_: Exception) {
                null
            }
        }
    }
}
