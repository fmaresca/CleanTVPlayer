package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

class MediaApiClient private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val config = ProviderConfig.load(appContext)
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", config.userAgent)
                .build()
            chain.proceed(req)
        }
        .build()

    fun get(url: String): String? {
        val request = Request.Builder().url(url).get().build()
        return try {
            okHttpClient.newCall(request).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else resp.body?.string()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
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
        val raw = get(homeUrl(token)) ?: return emptyList()
        return try {
            gson.fromJson(raw, object : TypeToken<List<MediaCategory>>() {}.type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun getMovies(tag: String, token: String): List<MediaItem> {
        val raw = get(moviesListUrl(tag, token)) ?: return emptyList()
        return try {
            gson.fromJson(raw, object : TypeToken<List<MediaItem>>() {}.type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun getSeries(tag: String, token: String): List<MediaItem> {
        val raw = get(seriesListUrl(tag, token)) ?: return emptyList()
        return try {
            gson.fromJson(raw, object : TypeToken<List<MediaItem>>() {}.type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun getLiveChannels(token: String, tag: String? = null): List<Channel> {
        val raw = get(epgUrl(token, tag)) ?: return emptyList()
        return try {
            gson.fromJson(raw, object : TypeToken<List<Channel>>() {}.type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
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

    fun getStreamLinks(type: String, streamId: Int, token: String): StreamLinksResponse? {
        return when (type.uppercase()) {
            "LIVE" -> getLiveLinks(streamId, token)
            "SERIES" -> getSeriesLinks(streamId, 1, 1, token)
            else -> getMovieLinks(streamId, token)
        }
    }

    fun search(query: String, token: String): List<MediaItem> {
        val raw = get(searchUrl(query, token)) ?: return emptyList()
        return try {
            gson.fromJson(raw, object : TypeToken<List<MediaItem>>() {}.type) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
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

        fun joinUrl(base: String, vararg segments: String): String {
            val cleanBase = base.trimEnd('/')
            val path = segments.joinToString("/") { it.trim('/') }
            return "$cleanBase/$path"
        }
    }
}
