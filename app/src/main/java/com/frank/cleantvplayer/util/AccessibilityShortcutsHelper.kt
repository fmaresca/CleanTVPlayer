package com.frank.cleantvplayer.util

import android.app.Activity
import android.app.AlertDialog
import android.content.Context

/**
 * Lightweight TV Remote Shortcuts Help dialog + Extra-Large / Low-Vision Mode preference
 * (Tier 1 #5 — zero new dependencies, high-contrast D-pad friendly).
 */
object AccessibilityShortcutsHelper {
    private const val PREFS = "daotv_accessibility_prefs"
    private const val KEY_LOW_VISION = "extra_large_low_vision_enabled"

    fun isLowVisionModeEnabled(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_LOW_VISION, false)

    fun setLowVisionModeEnabled(context: Context, enabled: Boolean) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_LOW_VISION, enabled).apply()
    }

    fun textScaleFor(enabled: Boolean): Float = if (enabled) 1.25f else 1.0f

    fun textScaleMultiplier(context: Context): Float =
        textScaleFor(isLowVisionModeEnabled(context))

    /** Wraps an Activity base context to apply 1.25x fontScale when Low-Vision Mode is ON. */
    fun wrapContext(base: Context): Context {
        if (!isLowVisionModeEnabled(base.applicationContext ?: base)) return base
        val config = android.content.res.Configuration(base.resources.configuration)
        config.fontScale = (config.fontScale * 1.25f).coerceAtMost(1.75f)
        return base.createConfigurationContext(config)
    }

    fun shortcutLines(): List<String> = listOf(
        "D-Pad OK: Play / Toggle controls",
        "Long-Press OK: Favorite / Pin / Reorder / Options",
        "CH+ / CH- (or Up/Down in Live TV): Zap channels (skips hidden, respects sort)",
        "Hold Left: Jump to top of list",
        "Back: Return / Exit player (background DVR keeps running)",
        "Quality Dialog: ABR cap & Audio-Only / Video ON toggle",
        "Multiview: Secondary pane capped automatically (Swap preserves cap)",
        "Favorites Live EPG: Inline Now & Next progress bar with time remaining",
        "Settings -> Cloudflare R2 DVR: Dual Test Connection, QR token paste, HW compression"
    )

    fun showRemoteShortcutsDialog(activity: Activity) {
        val text = shortcutLines().joinToString("\n\n") { "• $it" }
        AlertDialog.Builder(activity)
            .setTitle("TV Remote Shortcuts")
            .setMessage(text)
            .setPositiveButton("Close", null)
            .show()
    }
}
