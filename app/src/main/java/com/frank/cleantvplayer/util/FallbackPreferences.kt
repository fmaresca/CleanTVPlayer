package com.frank.cleantvplayer.util

import android.content.Context
import android.content.SharedPreferences

object FallbackPreferences {
    private const val PREFS_NAME = "daotv_fallback_preferences"

    private const val KEY_THAI_SUBTITLES = "pref_fallback_thai_subtitles"
    private const val KEY_THAI_VOICE_SEARCH = "pref_fallback_thai_voice_search"
    private const val KEY_AGGRESSIVE_RETRY = "pref_fallback_aggressive_retry"
    private const val KEY_LOCAL_FAVORITES = "pref_fallback_local_favorites"
    private const val KEY_DVR_ENABLED = "pref_fallback_dvr_enabled"
    private const val KEY_PLAYBACK_BUFFER = "pref_fallback_playback_buffer"
    private const val KEY_HOME_SCREEN_CHANNELS = "pref_fallback_home_screen_channels"

    const val BUFFER_PRESET_STANDARD = "Standard"
    const val BUFFER_PRESET_LARGE = "Large"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isThaiSubtitlesEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_THAI_SUBTITLES, false)
    }

    fun setThaiSubtitlesEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_THAI_SUBTITLES, enabled).apply()
    }

    fun isThaiVoiceSearchEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_THAI_VOICE_SEARCH, false)
    }

    fun setThaiVoiceSearchEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_THAI_VOICE_SEARCH, enabled).apply()
    }

    fun isAggressiveRetryEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_AGGRESSIVE_RETRY, false)
    }

    fun setAggressiveRetryEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_AGGRESSIVE_RETRY, enabled).apply()
    }

    fun isLocalFavoritesCacheEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_LOCAL_FAVORITES, false)
    }

    fun setLocalFavoritesCacheEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_LOCAL_FAVORITES, enabled).apply()
    }

    fun isDvrEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_DVR_ENABLED, true)
    }

    fun setDvrEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_DVR_ENABLED, enabled).apply()
    }

    fun isHomeScreenChannelsEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_HOME_SCREEN_CHANNELS, true)
    }

    fun setHomeScreenChannelsEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_HOME_SCREEN_CHANNELS, enabled).apply()
    }

    fun getPlaybackBufferPreset(context: Context): String {
        return getPrefs(context).getString(KEY_PLAYBACK_BUFFER, BUFFER_PRESET_STANDARD) ?: BUFFER_PRESET_STANDARD
    }

    fun setPlaybackBufferPreset(context: Context, preset: String) {
        getPrefs(context).edit().putString(KEY_PLAYBACK_BUFFER, preset).apply()
    }
}
