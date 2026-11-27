package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson

data class ProviderConfig(
    val baseUrl: String,
    val userAgent: String,
    val loginPath: String,
    val logoutPath: String,
    val homePath: String,
    val moviesListPath: String,
    val seriesListPath: String,
    val movieDetailPath: String,
    val movieLinksPath: String,
    val seriesSeasonsPath: String,
    val seriesEpisodesPath: String,
    val seriesLinksPath: String,
    val liveLinksPath: String,
    val searchPath: String,
    val epgUrl: String,
    val epgTagsUrl: String
) {
    companion object {
        @Volatile
        private var cached: ProviderConfig? = null

        fun load(context: Context): ProviderConfig {
            cached?.let { return it }
            val json = context.assets.open("provider_config.json").bufferedReader().use { it.readText() }
            val parsed = Gson().fromJson(json, ProviderConfig::class.java)
            val prefs = context.getSharedPreferences("cleantv_prefs", Context.MODE_PRIVATE)
            val effective = parsed.copy(
                baseUrl = prefs.getString("override_base_url", null)?.takeIf { it.isNotBlank() } ?: parsed.baseUrl,
                userAgent = prefs.getString("override_user_agent", null)?.takeIf { it.isNotBlank() } ?: parsed.userAgent
            )
            cached = effective
            return effective
        }

        fun saveOverrides(context: Context, baseUrl: String?, userAgent: String?) {
            val prefs = context.getSharedPreferences("cleantv_prefs", Context.MODE_PRIVATE)
            prefs.edit().apply {
                if (!baseUrl.isNullOrBlank()) putString("override_base_url", baseUrl.trim()) else remove("override_base_url")
                if (!userAgent.isNullOrBlank()) putString("override_user_agent", userAgent.trim()) else remove("override_user_agent")
                apply()
            }
            cached = null
        }

        fun clearOverrides(context: Context) {
            val prefs = context.getSharedPreferences("cleantv_prefs", Context.MODE_PRIVATE)
            prefs.edit().apply {
                remove("override_base_url")
                remove("override_user_agent")
                apply()
            }
            cached = null
        }
    }
}
