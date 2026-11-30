package com.frank.cleantvplayer.util

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration

object DeviceModeManager {
    const val MODE_AUTO = "auto"
    const val MODE_TV = "tv"
    const val MODE_PHONE = "phone"

    private const val PREFS_NAME = "cleantv_prefs"
    private const val KEY_INTERFACE_MODE = "interface_mode"

    fun getInterfaceMode(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getString(KEY_INTERFACE_MODE, MODE_AUTO) ?: MODE_AUTO
    }

    fun setInterfaceMode(context: Context, mode: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit().putString(KEY_INTERFACE_MODE, mode).apply()
    }

    /**
     * Determines whether to display the TV interface or Phone interface.
     * Rule R2: Default to TV on any doubt.
     */
    fun isTv(context: Context): Boolean {
        val mode = getInterfaceMode(context)
        if (mode == MODE_TV) return true
        if (mode == MODE_PHONE) return false

        // Auto-detection:
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        val hasTouch = context.packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        val hasLeanback = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

        // Default to TV on any TV characteristic or lack of touchscreen
        if (uiMode == Configuration.UI_MODE_TYPE_TELEVISION || hasLeanback || !hasTouch) {
            return true
        }

        // Only handset devices with touch and without TV features use Phone mode
        return false
    }
}
