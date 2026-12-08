package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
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

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", config.userAgent)
                .build()

            var attempt = 0
            var response: okhttp3.Response? = null
            var lastException: IOException? = null

            // 1 initial try + up to 2 retries (total 3 attempts)
            while (attempt < 3) {
                attempt++
                try {
                    response?.close()
                    response = chain.proceed(req)
                    if (response.isSuccessful || response.code !in 500..599 || attempt == 3) {
                        return@addInterceptor response
                    }
                } catch (e: IOException) {
                    lastException = e
                    if (attempt == 3) {
                        throw e
                    }
                }
                try {
                    Thread.sleep(attempt * 500L)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            response ?: throw (lastException ?: IOException("Request failed after 3 attempts"))
        }
        .build()

    data class HttpResponse(
        val statusCode: Int,
        val body: String?,
        val errorMessage: String?
    )

    fun executeGet(url: String): HttpResponse {
        val request = Request.Builder().url(url).get().build()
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

    fun postJson(url: String, jsonBody: String): String? {
        val body = jsonBody.toRequestBody(jsonMediaType)
        val request = Request.Builder().url(url).post(body).build()
        return try {
            okHttpClient.newCall(request).execute().use { resp ->
                resp.body?.string()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    fun homeUrl(token: String) = joinUrl(config.baseUrl, config.homePath, token)
    fun moviesListUrl(tag: String, token: String) = joinUrl(config.baseUrl, config.moviesListPath, tag, token)
    fun seriesListUrl(tag: String, token: String) = joinUrl(config.baseUrl, config.seriesListPath, tag, token)
    fun movieDetailUrl(code: Int, token: String) = joinUrl(config.baseUrl, config.movieDetailPath, code.toString(), token)
    fun movieLinksUrl(code: Int, token: String) = joinUrl(config.baseUrl, config.movieLinksPath, code.toString(), token)
    fun seriesSeasonsUrl(code: Int, token: String) = joinUrl(config.baseUrl, config.seriesSeasonsPath, code.toString(), token)
    fun seriesEpisodesUrl(code: Int, season: Int, token: String) = joinUrl(config.baseUrl, config.seriesEpisodesPath, code.toString(), season.toString(), token)
    fun seriesLinksUrl(seriesId: Int, season: Int, episode: Int, token: String) = joinUrl(config.baseUrl, config.seriesLinksPath, seriesId.toString(), season.toString(), episode.toString(), token)
    fun liveLinksUrl(streamId: Int, token: String) = joinUrl(config.baseUrl, config.liveLinksPath, streamId.toString(), token)
    fun searchUrl(query: String, token: String) = joinUrl(config.baseUrl, config.searchPath, query, token)
    fun accountInfoUrl(token: String) = joinUrl(config.baseUrl, "4/accountinfo", token)
    fun supportInfoUrl() = joinUrl(config.baseUrl, "4/support")
    fun statusServicesUrl(token: String) = joinUrl(config.baseUrl, "4/status", token)
    fun tagsUrl(token: String) = joinUrl(config.baseUrl, "4/tag", token)

    fun epgUrl(token: String, tag: String? = null): String {
        val builder = config.epgUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("token", token)
        if (!tag.isNullOrBlank()) {
            builder?.addQueryParameter("tag", tag)
        }
        return builder?.build()?.toString() ?: "${config.epgUrl}?token=$token"
    }

    fun epgTagsUrl(token: String): String {
        return config.epgTagsUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("token", token)
            ?.build()?.toString() ?: "${config.epgTagsUrl}?token=$token"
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
        val resp = executeGet(url)
        val items: List<Channel> = if (resp.body != null) {
            try {
                gson.fromJson(resp.body, object : TypeToken<List<Channel>>() {}.type) ?: emptyList()
            } catch (e: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        diagnosticsMap["getLiveChannels"] = EndpointDiagnostics(
            endpointName = "Live Channels (getLiveChannels)",
            url = url,
            lastStatusCode = resp.statusCode,
            lastErrorMessage = resp.errorMessage,
            lastTimestampMs = System.currentTimeMillis(),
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

    fun getStatusServices(token: String): StatusServices? {
        val raw = get(statusServicesUrl(token)) ?: return null
        return try {
            gson.fromJson(raw, StatusServices::class.java)
        } catch (e: Exception) {
            null
        }
    }

    fun getTags(token: String): List<Tag> {
        val raw = get(tagsUrl(token)) ?: return emptyList()
        return try {
            gson.fromJson(raw, object : TypeToken<List<Tag>>() {}.type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun getEpgTags(token: String): List<Tag> {
        val raw = get(epgTagsUrl(token)) ?: return emptyList()
        return try {
            gson.fromJson(raw, object : TypeToken<List<Tag>>() {}.type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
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

    fun addFavoriteLive(token: String, req: FavoriteRequest): FavoritesResponse? {
        val url = joinUrl(config.baseUrl, "4/favorite/add", token)
        val body = gson.toJson(req)
        val resp = postJson(url, body) ?: return null
        return try {
            gson.fromJson(resp, FavoritesResponse::class.java)
        } catch (_: Exception) {
            null
        }
    }

    fun removeFavoriteLive(token: String, req: FavoriteRequest): FavoritesResponse? {
        val url = joinUrl(config.baseUrl, "4/favorite/remove", token)
        val body = gson.toJson(req)
        val resp = postJson(url, body) ?: return null
        return try {
            gson.fromJson(resp, FavoritesResponse::class.java)
        } catch (_: Exception) {
            null
        }
    }

    fun saveOrRemoveFavorite(token: String, req: FavoriteRequest, action: Int): FavoritesResponse? {
        return if (action == 1) {
            addFavoriteLive(token, req)
        } else {
            removeFavoriteLive(token, req)
        }
    }

    fun reportLiveStreamError(token: String, error: LiveStreamError): String? {
        val url = joinUrl(config.baseUrl, "4/livestreamerror", token)
        val body = gson.toJson(error)
        return postJson(url, body)
    }

    fun saveLiveStreamHistory(token: String, error: LiveStreamError): String? {
        val url = joinUrl(config.baseUrl, "4/livestreamhistory", token)
        val body = gson.toJson(error)
        return postJson(url, body)
    }

    fun getEpgV3(token: String, date: String): List<Channel> {
        val url = config.epgUrl.toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("token", token)
            ?.addQueryParameter("date", date)
            ?.build()?.toString() ?: "${config.epgUrl}?token=$token&date=$date"
        val raw = get(url) ?: return emptyList()
        return try {
            gson.fromJson(raw, object : TypeToken<List<Channel>>() {}.type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveHistoryPosition(token: String, type: Int, id: Int, episode: Int, positionMs: Long) {
        val url = joinUrl(config.baseUrl, "4/history", token)
        val payload = mapOf(
            "title_type" to type,
            "title_id" to id,
            "episode_id" to episode,
            "position" to positionMs
        )
        postJson(url, gson.toJson(payload))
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
        @Volatile
        private var instance: MediaApiClient? = null

        fun getInstance(context: Context): MediaApiClient {
            return instance ?: synchronized(this) {
                instance ?: MediaApiClient(context).also { instance = it }
            }
        }

        fun resetInstance() {
            synchronized(this) {
                instance = null
            }
        }

        fun joinUrl(base: String, vararg segments: String): String {
            val cleanBase = base.trimEnd('/')
            val path = segments.filter { it.isNotBlank() }.joinToString("/") { it.trim('/') }
            return "$cleanBase/$path"
        }
    }
}
