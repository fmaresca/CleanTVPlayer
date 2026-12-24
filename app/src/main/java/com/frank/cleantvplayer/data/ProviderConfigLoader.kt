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
        val rawCustomBaseUrl = prefs.getString(KEY_BASE_URL, null)?.trim()
        val customBaseUrl = rawCustomBaseUrl?.takeIf { it.startsWith("https://", ignoreCase = true) }
        val customUserAgent = prefs.getString(KEY_USER_AGENT, null)

        fun rebaseOrigin(originalUrl: String, newBaseUrl: String): String {
            return runCatching {
                val origUri = android.net.Uri.parse(originalUrl)
                val baseUri = android.net.Uri.parse(newBaseUrl)
                val newScheme = baseUri.scheme ?: return@runCatching originalUrl
                val newAuthority = baseUri.encodedAuthority ?: return@runCatching originalUrl
                origUri.buildUpon().scheme(newScheme).encodedAuthority(newAuthority).build().toString()
            }.getOrDefault(originalUrl)
        }

        val effectiveBase = if (!customBaseUrl.isNullOrBlank()) customBaseUrl else baseConfig.baseUrl.trim()
        val effectiveEpgUrl = if (!customBaseUrl.isNullOrBlank()) {
            rebaseOrigin(baseConfig.epgUrl.trim(), customBaseUrl)
        } else {
            baseConfig.epgUrl.trim()
        }
        val effectiveEpgTagsUrl = if (!customBaseUrl.isNullOrBlank()) {
            rebaseOrigin(baseConfig.epgTagsUrl.trim(), customBaseUrl)
        } else {
            baseConfig.epgTagsUrl.trim()
        }

        return baseConfig.copy(
            baseUrl = effectiveBase,
            userAgent = if (!customUserAgent.isNullOrBlank()) customUserAgent.trim() else baseConfig.userAgent.trim(),
            epgUrl = effectiveEpgUrl,
            epgTagsUrl = effectiveEpgTagsUrl
        )
    }

    fun isUsingCustomBaseUrl(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_BASE_URL, null)?.trim()
        return !raw.isNullOrBlank() && raw.startsWith("https://", ignoreCase = true)
    }

    fun saveOverrides(context: Context, baseUrl: String?, userAgent: String?) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().apply {
            val cleanedBase = baseUrl?.trim()
            if (!cleanedBase.isNullOrBlank() && cleanedBase.startsWith("https://", ignoreCase = true)) {
                putString(KEY_BASE_URL, cleanedBase)
            } else if (cleanedBase.isNullOrBlank()) {
                remove(KEY_BASE_URL)
            }
            if (!userAgent.isNullOrBlank()) putString(KEY_USER_AGENT, userAgent.trim()) else remove(KEY_USER_AGENT)
            apply()
        }
    }

    fun clearOverrides(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
    }

    /**
     * Step 8: Pre-save host-naming confirmation dialog whenever custom_base_url changes.
     * Prevents silent override of the provider base URL.
     */
    fun confirmBaseUrlChangeIfNeeded(
        context: Context,
        currentBaseUrl: String,
        newBaseUrl: String,
        onConfirmed: () -> Unit
    ) {
        val cleanedCurrent = currentBaseUrl.trim()
        val cleanedNew = newBaseUrl.trim()
        if (cleanedNew.isEmpty() || cleanedNew.equals(cleanedCurrent, ignoreCase = true)) {
            onConfirmed()
            return
        }
        if (!cleanedNew.startsWith("https://", ignoreCase = true)) {
            android.app.AlertDialog.Builder(context)
                .setTitle("HTTPS Required")
                .setMessage("Custom Provider Base URL must start with https://.\n\nNo change was saved.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val targetHost = runCatching { android.net.Uri.parse(cleanedNew).host }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: cleanedNew
        android.app.AlertDialog.Builder(context)
            .setTitle("Confirm Provider Server Change")
            .setMessage(
                "You are about to change your Provider Base URL to host:\n\n" +
                    "$targetHost\n\n" +
                    "Only continue if you trust this server. Your login token and API requests will be sent to it."
            )
            .setPositiveButton("Save & Use $targetHost") { _, _ -> onConfirmed() }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
