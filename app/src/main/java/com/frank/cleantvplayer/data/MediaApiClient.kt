package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

class MediaApiClient(private val context: Context) {
    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val config: ProviderConfig
        get() = ProviderConfig.load(context)

    suspend fun login(user: String, pass: String): Result<LoginResponse> = withContext(Dispatchers.IO) {
        try {
            val url = "${config.baseUrl}${config.loginPath}"
            val jsonBody = gson.toJson(LoginRequest(user, pass))
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", config.userAgent)
                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    return@withContext Result.failure(IOException("HTTP error code: ${response.code}"))
                }
                val loginResponse = gson.fromJson(bodyStr, LoginResponse::class.java)
                Result.success(loginResponse)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun getHome(token: String?): Result<List<MediaCategory>> = withContext(Dispatchers.IO) {
        executeGet("${config.baseUrl}${config.homePath}", token, object : TypeToken<List<MediaCategory>>() {}.type)
    }

    suspend fun getMovies(token: String?): Result<List<MediaItem>> = withContext(Dispatchers.IO) {
        executeGet("${config.baseUrl}${config.moviesListPath}", token, object : TypeToken<List<MediaItem>>() {}.type)
    }

    suspend fun getSeries(token: String?): Result<List<MediaItem>> = withContext(Dispatchers.IO) {
        executeGet("${config.baseUrl}${config.seriesListPath}", token, object : TypeToken<List<MediaItem>>() {}.type)
    }

    suspend fun getLiveChannels(token: String?): Result<List<Channel>> = withContext(Dispatchers.IO) {
        val url = if (config.epgUrl.startsWith("http://") || config.epgUrl.startsWith("https://")) {
            config.epgUrl
        } else {
            "${config.baseUrl}${config.epgUrl}"
        }
        executeGet(url, token, object : TypeToken<List<Channel>>() {}.type)
    }

    suspend fun getStreamLinks(type: String, streamId: Int, token: String?): Result<StreamLinksResponse> = withContext(Dispatchers.IO) {
        val path = when (type.uppercase()) {
            "LIVE" -> config.liveLinksPath
            "SERIES" -> config.seriesLinksPath
            else -> config.movieLinksPath
        }
        val url = "${config.baseUrl}$path/$streamId${if (!token.isNullOrBlank()) "?token=$token" else ""}"
        executeGet(url, token, StreamLinksResponse::class.java)
    }

    suspend fun search(query: String, token: String?): Result<List<MediaItem>> = withContext(Dispatchers.IO) {
        val url = "${config.baseUrl}${config.searchPath}?q=${java.net.URLEncoder.encode(query, "UTF-8")}"
        executeGet(url, token, object : TypeToken<List<MediaItem>>() {}.type)
    }

    private fun <T> executeGet(url: String, token: String?, returnType: java.lang.reflect.Type): Result<T> {
        return try {
            val requestBuilder = Request.Builder()
                .url(url)
                .header("User-Agent", config.userAgent)

            if (!token.isNullOrBlank()) {
                requestBuilder.header("Authorization", "Bearer $token")
            }

            client.newCall(requestBuilder.build()).execute().use { response ->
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
}
