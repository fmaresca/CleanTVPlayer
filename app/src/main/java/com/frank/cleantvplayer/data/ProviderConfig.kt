package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.io.InputStreamReader

data class ProviderConfig(
    @SerializedName("baseUrl") val baseUrl: String = "https://api.example.com",
    @SerializedName("userAgent") val userAgent: String = "CleanTVPlayer/1.0 (Android TV)",
    @SerializedName("loginPath") val loginPath: String = "/api/v1/auth/login",
    @SerializedName("homePath") val homePath: String = "/api/v1/content/home",
    @SerializedName("moviesPath") val moviesPath: String = "/api/v1/content/movies",
    @SerializedName("seriesPath") val seriesPath: String = "/api/v1/content/series",
    @SerializedName("liveLinksPath") val liveLinksPath: String = "/api/v1/live/links",
    @SerializedName("movieLinksPath") val movieLinksPath: String = "/api/v1/movies/links",
    @SerializedName("seriesLinksPath") val seriesLinksPath: String = "/api/v1/series/links",
    @SerializedName("searchPath") val searchPath: String = "/api/v1/content/search",
    @SerializedName("epgPath") val epgPath: String = "/api/v1/live/epg"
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
