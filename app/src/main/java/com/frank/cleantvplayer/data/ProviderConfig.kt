package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.io.InputStreamReader

data class ProviderConfig(
    @SerializedName("baseUrl") val baseUrl: String = "https://api.example.com/api",
    @SerializedName("userAgent") val userAgent: String = "CleanTVPlayer/1.0",
    @SerializedName("loginPath") val loginPath: String = "/v1/authenticate",
    @SerializedName("logoutPath") val logoutPath: String = "/v1/logout/",
    @SerializedName("homePath") val homePath: String = "/v1/home/",
    @SerializedName("moviesListPath") val moviesListPath: String = "/v1/list/movies/",
    @SerializedName("seriesListPath") val seriesListPath: String = "/v1/list/series/",
    @SerializedName("movieDetailPath") val movieDetailPath: String = "/v1/movie/detail/",
    @SerializedName("movieLinksPath") val movieLinksPath: String = "/v1/movie/links/",
    @SerializedName("seriesSeasonsPath") val seriesSeasonsPath: String = "/v1/seasons/",
    @SerializedName("seriesEpisodesPath") val seriesEpisodesPath: String = "/v1/episodes/",
    @SerializedName("seriesLinksPath") val seriesLinksPath: String = "/v1/series/links/",
    @SerializedName("liveLinksPath") val liveLinksPath: String = "/v1/live-tv/links/",
    @SerializedName("searchPath") val searchPath: String = "/v1/search/",
    @SerializedName("epgUrl") val epgUrl: String = "https://api.example.com/epg.php",
    @SerializedName("epgTagsUrl") val epgTagsUrl: String = "https://api.example.com/epg_tags.php"
) {
    companion object {
        private const val PREFS_NAME = "provider_config_prefs"
        private const val KEY_BASE_URL = "custom_base_url"
        private const val KEY_USER_AGENT = "custom_user_agent"

        fun load(context: Context): ProviderConfig {
            val baseConfig: ProviderConfig = try {
                context.assets.open("provider_config.json").use { stream ->
                    InputStreamReader(stream).use { reader ->
                        Gson().fromJson(reader, ProviderConfig::class.java)
                    }
                }
            } catch (e: Exception) {
                ProviderConfig()
            }

            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val customBaseUrl = prefs.getString(KEY_BASE_URL, null)
            val customUserAgent = prefs.getString(KEY_USER_AGENT, null)

            return baseConfig.copy(
                baseUrl = if (!customBaseUrl.isNullOrBlank()) customBaseUrl else baseConfig.baseUrl,
                userAgent = if (!customUserAgent.isNullOrBlank()) customUserAgent else baseConfig.userAgent
            )
        }

        fun saveOverrides(context: Context, baseUrl: String?, userAgent: String?) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().apply {
                if (baseUrl != null) putString(KEY_BASE_URL, baseUrl) else remove(KEY_BASE_URL)
                if (userAgent != null) putString(KEY_USER_AGENT, userAgent) else remove(KEY_USER_AGENT)
                apply()
            }
        }
    }
}
