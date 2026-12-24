package com.frank.cleantvplayer.util

import android.content.Context

object AutoplayPreferences {
    private const val PREFS_NAME = "daotv_autoplay_prefs"
    private const val KEY_PREFIX = "autoplay_series_"

    fun isAutoplayEnabled(context: Context, seriesId: String): Boolean {
        if (seriesId.isBlank()) return true
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getBoolean("$KEY_PREFIX$seriesId", true)
    }

    fun setAutoplayEnabled(context: Context, seriesId: String, enabled: Boolean) {
        if (seriesId.isBlank()) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putBoolean("$KEY_PREFIX$seriesId", enabled).apply()
    }

    fun toggleAutoplay(context: Context, seriesId: String): Boolean {
        val next = !isAutoplayEnabled(context, seriesId)
        setAutoplayEnabled(context, seriesId, next)
        return next
    }

    fun getAllSeriesPreferences(context: Context): Map<String, Boolean> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val result = linkedMapOf<String, Boolean>()
        for ((key, value) in prefs.all) {
            if (key.startsWith(KEY_PREFIX) && value is Boolean) {
                val seriesId = key.removePrefix(KEY_PREFIX)
                if (seriesId.isNotBlank()) {
                    result[seriesId] = value
                }
            }
        }
        return result
    }

    fun restoreAllSeriesPreferences(context: Context, prefsMap: Map<String, Boolean>) {
        val editor = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
        editor.clear()
        for ((seriesId, enabled) in prefsMap) {
            if (seriesId.isNotBlank()) {
                editor.putBoolean("$KEY_PREFIX$seriesId", enabled)
            }
        }
        editor.apply()
    }
}
