package com.frank.cleantvplayer.util

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import androidx.media3.ui.CaptionStyleCompat

object SubtitleStylePreferences {
    private const val PREFS_NAME = "daotv_subtitle_style_prefs"

    private const val KEY_SIZE = "sub_text_size"
    private const val KEY_COLOR = "sub_text_color"
    private const val KEY_BG = "sub_bg_color"
    private const val KEY_POS = "sub_position"
    private const val KEY_POS_MIGRATED_V14922 = "sub_position_migrated_v14922"
    private const val KEY_OFFSET_PREFIX = "sub_offset_ms_"

    const val SIZE_SMALL = "Small"
    const val SIZE_MEDIUM = "Medium"
    const val SIZE_LARGE = "Large"

    const val COLOR_WHITE = "White"
    const val COLOR_YELLOW = "Yellow"
    const val COLOR_CYAN = "Cyan"

    const val BG_TRANSLUCENT = "Translucent Black"
    const val BG_SOLID_BLACK = "Solid Black"
    const val BG_NONE = "None"

    const val POS_TOP_CENTER = "Top Centre"
    const val POS_BOTTOM = "Bottom"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun getSize(context: Context): String {
        return getPrefs(context).getString(KEY_SIZE, SIZE_MEDIUM) ?: SIZE_MEDIUM
    }

    fun setSize(context: Context, size: String) {
        getPrefs(context).edit().putString(KEY_SIZE, size).apply()
    }

    fun getColor(context: Context): String {
        return getPrefs(context).getString(KEY_COLOR, COLOR_WHITE) ?: COLOR_WHITE
    }

    fun setColor(context: Context, color: String) {
        getPrefs(context).edit().putString(KEY_COLOR, color).apply()
    }

    fun getBackground(context: Context): String {
        return getPrefs(context).getString(KEY_BG, BG_SOLID_BLACK) ?: BG_SOLID_BLACK
    }

    fun setBackground(context: Context, bg: String) {
        getPrefs(context).edit().putString(KEY_BG, bg).apply()
    }

    fun getPosition(context: Context): String {
        val prefs = getPrefs(context)
        if (!prefs.getBoolean(KEY_POS_MIGRATED_V14922, false)) {
            val stored = prefs.getString(KEY_POS, null)
            prefs.edit().apply {
                if (stored == POS_TOP_CENTER) {
                    putString(KEY_POS, POS_BOTTOM)
                }
                putBoolean(KEY_POS_MIGRATED_V14922, true)
            }.apply()
        }
        return prefs.getString(KEY_POS, POS_BOTTOM) ?: POS_BOTTOM
    }

    fun setPosition(context: Context, pos: String) {
        getPrefs(context).edit()
            .putString(KEY_POS, pos)
            .putBoolean(KEY_POS_MIGRATED_V14922, true)
            .apply()
    }

    @Volatile
    private var cachedThaiTypeface: android.graphics.Typeface? = null

    fun getThaiTypeface(context: Context): android.graphics.Typeface? {
        cachedThaiTypeface?.let { return it }
        return runCatching {
            androidx.core.content.res.ResourcesCompat.getFont(
                context.applicationContext,
                com.frank.cleantvplayer.R.font.noto_sans_thai_subset
            )
        }.getOrNull()?.also { cachedThaiTypeface = it }
    }

    fun getBottomPaddingFraction(context: Context): Float {
        return if (getPosition(context) == POS_BOTTOM) 0.10f else 0.78f
    }

    fun getFractionalTextSize(context: Context): Float {
        return when (getSize(context)) {
            SIZE_SMALL -> 0.040f
            SIZE_LARGE -> 0.070f
            else -> 0.0533f // Medium
        }
    }

    fun getCaptionStyle(context: Context, useThaiFont: Boolean = false): CaptionStyleCompat {
        val fgColor = when (getColor(context)) {
            COLOR_YELLOW -> Color.parseColor("#FFEB3B")
            COLOR_CYAN -> Color.parseColor("#00E5FF")
            else -> Color.WHITE
        }

        val bgColor = when (getBackground(context)) {
            BG_SOLID_BLACK -> Color.BLACK
            BG_NONE -> Color.TRANSPARENT
            else -> Color.parseColor("#B0000000") // Translucent Black
        }

        val typeface = if (useThaiFont) getThaiTypeface(context) else null

        return CaptionStyleCompat(
            fgColor,
            bgColor,
            Color.TRANSPARENT,
            CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            Color.BLACK,
            typeface
        )
    }

    fun getSubtitleOffsetMs(context: Context, mediaKey: String): Long {
        if (mediaKey.isBlank()) return 0L
        return getPrefs(context).getLong("$KEY_OFFSET_PREFIX$mediaKey", 0L)
    }

    fun setSubtitleOffsetMs(context: Context, mediaKey: String, offsetMs: Long) {
        if (mediaKey.isBlank()) return
        val clamped = offsetMs.coerceIn(-10_000L, 10_000L)
        getPrefs(context).edit().putLong("$KEY_OFFSET_PREFIX$mediaKey", clamped).apply()
    }

    fun formatOffsetLabel(offsetMs: Long): String {
        if (offsetMs == 0L) return "0.0s"
        val sec = offsetMs / 1000.0
        return String.format(java.util.Locale.US, "%+.1fs", sec)
    }
}
