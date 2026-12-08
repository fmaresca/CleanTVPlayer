package com.frank.cleantvplayer.data

import android.content.Context
import android.util.Log
import com.google.gson.Gson
import java.io.InputStreamReader

object ProviderConfigLoader {
    private const val TAG = "ProviderConfigLoader"
    private const val ASSET_FILE = "provider_config.json"
    private const val PREFS_NAME = "provider_config_prefs"
    private const val KEY_BASE_URL = "custom_base_url"
    private const val KEY_USER_AGENT = "custom_user_agent"

    private val gson = Gson()

    fun parseConfigJson(rawJson: String): ProviderConfig {
        val clean = rawJson.trimStart('\uFEFF')
        return gson.fromJson(clean, ProviderConfig::class.java) ?: ProviderConfig()
    }

    fun load(context: Context): ProviderConfig {
        val baseConfig: ProviderConfig = try {
            context.assets.open(ASSET_FILE).use { stream ->
                InputStreamReader(stream, Charsets.UTF_8).use { reader ->
                    parseConfigJson(reader.readText())
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load $ASSET_FILE from assets, using default configuration", e)
            ProviderConfig()
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val customBaseUrl = prefs.getString(KEY_BASE_URL, null)
        val customUserAgent = prefs.getString(KEY_USER_AGENT, null)

        return baseConfig.copy(
            baseUrl = if (!customBaseUrl.isNullOrBlank()) customBaseUrl.trim() else baseConfig.baseUrl.trim(),
            userAgent = if (!customUserAgent.isNullOrBlank()) customUserAgent.trim() else baseConfig.userAgent.trim()
        )
    }

    fun saveOverrides(context: Context, baseUrl: String?, userAgent: String?) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            if (!baseUrl.isNullOrBlank()) putString(KEY_BASE_URL, baseUrl.trim()) else remove(KEY_BASE_URL)
            if (!userAgent.isNullOrBlank()) putString(KEY_USER_AGENT, userAgent.trim()) else remove(KEY_USER_AGENT)
            apply()
        }
    }

    fun clearOverrides(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
    }
}
