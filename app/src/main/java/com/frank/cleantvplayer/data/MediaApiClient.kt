package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.lang.reflect.Type
import java.util.concurrent.TimeUnit

class MediaApiClient(private val context: Context) {

    private val gson = Gson()

    val config: ProviderConfig
        get() = ProviderConfigLoader.load(context)

    companion object {
        @Volatile
        private var sharedHttpClient: OkHttpClient? = null

        @Volatile
        private var instance: MediaApiClient? = null

        fun getInstance(context: Context): MediaApiClient {
            return instance ?: synchronized(this) {
                instance ?: MediaApiClient(context.applicationContext).also { instance = it }
            }
        }

        private fun getClient(context: Context): OkHttpClient {
            return sharedHttpClient ?: synchronized(this) {
                sharedHttpClient ?: OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(20, TimeUnit.SECONDS)
                    .addInterceptor(UserAgentInterceptor(context))
                    .build()
                    .also { sharedHttpClient = it }
            }
        }

        /**
         * Normalizes any accidental double slashes in paths after 'http://' or 'https://'.
         */
        fun cleanDoubleSlashes(url: String): String {
            val protocolIndex = url.indexOf("://")
            return if (protocolIndex != -1) {
                val protocol = url.substring(0, protocolIndex + 3)
                val rest = url.substring(protocolIndex + 3).replace(Regex("/+"), "/")
                protocol + rest
            } else {
                url.replace(Regex("/+"), "/")
            }
        }
    }

    private class UserAgentInterceptor(private val context: Context) : Interceptor {
        override fun intercept(chain: Interceptor.Chain): Response {
            val config = ProviderConfigLoader.load(context)
            val request = chain.request().newBuilder()
                .header("User-Agent", config.userAgent)
                .build()
            return chain.proceed(request)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Dynamic Route URL Builders
    // ---------------------------------------------------------------------------------------------

    /**
     * Builds a token-suffixed endpoint URL: ${config.baseUrl}${path}${token}
     */
    fun buildTokenUrl(path: String, token: String? = null): String {
        val tokenSuffix = token ?: ""
        return cleanDoubleSlashes("${config.baseUrl}$path$tokenSuffix")
    }

    /**
     * Builds movie links path: ${config.baseUrl}${config.movieLinksPath}${id}/${token}
     */
    fun buildMovieLinksUrl(id: String, token: String? = null): String {
        val tokenSuffix = token ?: ""
        return cleanDoubleSlashes("${config.baseUrl}${config.movieLinksPath}$id/$tokenSuffix")
    }

    /**
     * Builds series links path: ${config.baseUrl}${config.seriesLinksPath}${seriesId}/${season}/${episode}/${token}
     */
    fun buildSeriesLinksUrl(seriesId: String, season: Int, episode: Int, token: String? = null): String {
        val tokenSuffix = token ?: ""
        return cleanDoubleSlashes("${config.baseUrl}${config.seriesLinksPath}$seriesId/$season/$episode/$tokenSuffix")
    }

    /**
     * Builds live stream links path: ${config.baseUrl}${config.liveLinksPath}${channelId}/${token}
     */
    fun buildLiveLinksUrl(channelId: String, token: String? = null): String {
        val tokenSuffix = token ?: ""
        return cleanDoubleSlashes("${config.baseUrl}${config.liveLinksPath}$channelId/$tokenSuffix")
    }

    /**
     * Builds query-parameterized EPG URL appending token and tag where applicable.
     */
    fun buildEpgUrl(token: String? = null, tag: String? = null): String {
        val rawUrl = if (config.epgUrl.startsWith("http://") || config.epgUrl.startsWith("https://")) {
            config.epgUrl
        } else {
            cleanDoubleSlashes("${config.baseUrl}${config.epgUrl}")
        }

        val parsedUrl = HttpUrl.parse(rawUrl) ?: return rawUrl
        val urlBuilder = parsedUrl.newBuilder()

        if (!token.isNullOrBlank()) {
            urlBuilder.addQueryParameter("token", token)
        }
        if (!tag.isNullOrBlank()) {
            urlBuilder.addQueryParameter("tag", tag)
        }
        return urlBuilder.build().toString()
    }

    /**
     * Builds query-parameterized EPG Tags URL appending token.
     */
    fun buildEpgTagsUrl(token: String? = null): String {
        val rawUrl = if (config.epgTagsUrl.startsWith("http://") || config.epgTagsUrl.startsWith("https://")) {
            config.epgTagsUrl
        } else {
            cleanDoubleSlashes("${config.baseUrl}${config.epgTagsUrl}")
        }

        val parsedUrl = HttpUrl.parse(rawUrl) ?: return rawUrl
        val urlBuilder = parsedUrl.newBuilder()

        if (!token.isNullOrBlank()) {
            urlBuilder.addQueryParameter("token", token)
        }
        return urlBuilder.build().toString()
    }

    // ---------------------------------------------------------------------------------------------
    // Generic HTTP Call Executors
    // ---------------------------------------------------------------------------------------------

    fun <T> executeGet(url: String, token: String? = null, returnType: Type): Result<T> {
        return try {
            val requestBuilder = Request.Builder().url(url)
            if (!token.isNullOrBlank()) {
                requestBuilder.header("Authorization", "Bearer $token")
            }

            getClient(context).newCall(requestBuilder.build()).execute().use { response ->
                val bodyStr = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    return Result.failure(IOException("HTTP ${response.code}: $bodyStr"))
                }
                val data: T = gson.fromJson(bodyStr, returnType)
                Result.success(data)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun <T> executePost(url: String, jsonBody: String, token: String? = null, returnType: Type): Result<T> {
        return try {
            val mediaType = "application/json; charset=utf-8".toMediaType()
            val requestBuilder = Request.Builder()
                .url(url)
                .post(jsonBody.toRequestBody(mediaType))

            if (!token.isNullOrBlank()) {
                requestBuilder.header("Authorization", "Bearer $token")
            }

            getClient(context).newCall(requestBuilder.build()).execute().use { response ->
                val bodyStr = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    return Result.failure(IOException("HTTP ${response.code}: $bodyStr"))
                }
                val data: T = gson.fromJson(bodyStr, returnType)
                Result.success(data)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // ---------------------------------------------------------------------------------------------
    // High-Level Domain Endpoints
    // ---------------------------------------------------------------------------------------------

    suspend fun login(user: String, pass: String): Result<LoginResponse> = withContext(Dispatchers.IO) {
        val url = cleanDoubleSlashes("${config.baseUrl}${config.loginPath}")
        val jsonPayload = gson.toJson(LoginRequest(user, pass))
        executePost(url, jsonPayload, null, LoginResponse::class.java)
    }

    suspend fun getHome(token: String?): Result<List<MediaCategory>> = withContext(Dispatchers.IO) {
        val url = buildTokenUrl(config.homePath, token)
        executeGet(url, token, object : TypeToken<List<MediaCategory>>() {}.type)
    }

    suspend fun getMovies(token: String?): Result<List<MediaItem>> = withContext(Dispatchers.IO) {
        val url = buildTokenUrl(config.moviesListPath, token)
        executeGet(url, token, object : TypeToken<List<MediaItem>>() {}.type)
    }

    suspend fun getSeries(token: String?): Result<List<MediaItem>> = withContext(Dispatchers.IO) {
        val url = buildTokenUrl(config.seriesListPath, token)
        executeGet(url, token, object : TypeToken<List<MediaItem>>() {}.type)
    }

    suspend fun getLiveChannels(token: String?): Result<List<Channel>> = withContext(Dispatchers.IO) {
        val url = buildEpgUrl(token)
        executeGet(url, token, object : TypeToken<List<Channel>>() {}.type)
    }

    suspend fun getStreamLinks(type: String, streamId: Int, token: String?): Result<StreamLinksResponse> = withContext(Dispatchers.IO) {
        val url = when (type.uppercase()) {
            "LIVE" -> buildLiveLinksUrl(streamId.toString(), token)
            "SERIES" -> buildTokenUrl("${config.seriesLinksPath}$streamId/", token)
            else -> buildMovieLinksUrl(streamId.toString(), token)
        }
        executeGet(url, token, StreamLinksResponse::class.java)
    }

    suspend fun getMovieLinks(movieId: String, token: String?): Result<StreamLinksResponse> = withContext(Dispatchers.IO) {
        val url = buildMovieLinksUrl(movieId, token)
        executeGet(url, token, StreamLinksResponse::class.java)
    }

    suspend fun getSeriesLinks(seriesId: String, season: Int, episode: Int, token: String?): Result<StreamLinksResponse> = withContext(Dispatchers.IO) {
        val url = buildSeriesLinksUrl(seriesId, season, episode, token)
        executeGet(url, token, StreamLinksResponse::class.java)
    }

    suspend fun search(query: String, token: String?): Result<List<MediaItem>> = withContext(Dispatchers.IO) {
        val baseUrl = buildTokenUrl(config.searchPath, token)
        val fullUrl = if (baseUrl.contains("?")) {
            "$baseUrl&q=${java.net.URLEncoder.encode(query, "UTF-8")}"
        } else {
            "$baseUrl?q=${java.net.URLEncoder.encode(query, "UTF-8")}"
        }
        executeGet(fullUrl, token, object : TypeToken<List<MediaItem>>() {}.type)
    }
}
