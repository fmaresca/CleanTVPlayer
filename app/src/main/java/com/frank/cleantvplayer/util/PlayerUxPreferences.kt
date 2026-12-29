package com.frank.cleantvplayer.util

import android.content.Context
import android.view.View

/**
 * Lightweight Phase 4 (v1.55.0) Player & UX Parity preferences:
 * - Per-channel relative volume offset (bounded 0.2f..1.0f, default 1.0f)
 * - TV overscan / screen margin padding in dp (0..48dp, helpful on Fire OS 6 / older TVs)
 * - Group channel counts toggle (default ON)
 * - Hold-Left jump-to-top toggle (default ON)
 */
object PlayerUxPreferences {
    private const val PREFS_NAME = "daotv_player_ux_prefs"
    private const val KEY_OVERSCAN_DP = "tv_overscan_margin_dp"
    private const val KEY_SHOW_GROUP_COUNTS = "show_group_channel_counts"
    private const val KEY_HOLD_LEFT_TOP = "hold_left_jump_to_top"
    private const val KEY_VOL_PREFIX = "ch_vol_"

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getChannelVolumeScale(ctx: Context, channelKey: String?): Float {
        if (channelKey.isNullOrBlank()) return 1.0f
        return prefs(ctx).getFloat("$KEY_VOL_PREFIX$channelKey", 1.0f).coerceIn(0.2f, 1.0f)
    }

    fun setChannelVolumeScale(ctx: Context, channelKey: String, scale: Float) {
        if (channelKey.isBlank()) return
        val clamped = scale.coerceIn(0.2f, 1.0f)
        prefs(ctx).edit().apply {
            if (clamped >= 0.99f) remove("$KEY_VOL_PREFIX$channelKey")
            else putFloat("$KEY_VOL_PREFIX$channelKey", clamped)
        }.apply()
    }

    fun getOverscanMarginDp(ctx: Context): Int =
        prefs(ctx).getInt(KEY_OVERSCAN_DP, 0).coerceIn(0, 48)

    fun setOverscanMarginDp(ctx: Context, dp: Int) {
        prefs(ctx).edit().putInt(KEY_OVERSCAN_DP, dp.coerceIn(0, 48)).apply()
    }

    private const val TAG_ORIG_PADDING = 0x7F0A9F01

    /**
     * Applies TV overscan padding while snapshotting each view's original (l, t, r, b) padding
     * in a view tag so returning overscan to 0% restores the exact original padding immediately.
     */
    fun applyOverscanPadding(ctx: Context, rootView: View?) {
        if (rootView == null || !DeviceModeManager.isTv(ctx)) return
        val existing = rootView.getTag(TAG_ORIG_PADDING) as? IntArray
        val orig = existing ?: intArrayOf(
            rootView.paddingLeft,
            rootView.paddingTop,
            rootView.paddingRight,
            rootView.paddingBottom
        ).also { rootView.setTag(TAG_ORIG_PADDING, it) }

        val dp = getOverscanMarginDp(ctx)
        if (dp <= 0) {
            rootView.setPadding(orig[0], orig[1], orig[2], orig[3])
            return
        }
        val px = (dp * ctx.resources.displayMetrics.density).toInt()
        rootView.setPadding(orig[0] + px, orig[1] + px, orig[2] + px, orig[3] + px)
    }

    fun isShowGroupCounts(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_SHOW_GROUP_COUNTS, true)

    fun setShowGroupCounts(ctx: Context, show: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_SHOW_GROUP_COUNTS, show).apply()
    }

    fun isHoldLeftJumpToTopEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean(KEY_HOLD_LEFT_TOP, true)

    fun setHoldLeftJumpToTopEnabled(ctx: Context, enabled: Boolean) {
        prefs(ctx).edit().putBoolean(KEY_HOLD_LEFT_TOP, enabled).apply()
    }

    /** Formats a category/group title with optional "(N)" count suffix. */
    fun formatGroupTitle(ctx: Context, groupName: String, count: Int): String =
        if (isShowGroupCounts(ctx) && count >= 0) "$groupName ($count)" else groupName

    /** Applies persisted per-channel relative volume scale (1.0f for VOD or default channels). */
    fun applyChannelVolumeScale(
        ctx: Context,
        player: androidx.media3.common.Player?,
        channelKey: String?,
        isLive: Boolean
    ) {
        if (player == null) return
        val scale = if (isLive && !channelKey.isNullOrBlank()) {
            getChannelVolumeScale(ctx, channelKey)
        } else {
            1.0f
        }
        player.volume = scale
    }

    /** Cycles per-channel relative volume offset between 100%, 85%, 70%, 50%. */
    fun stepChannelVolumeScale(ctx: Context, channelKey: String): Float {
        val steps = listOf(1.0f, 0.85f, 0.70f, 50f / 100f)
        val cur = getChannelVolumeScale(ctx, channelKey)
        val idx = steps.indexOfFirst { kotlin.math.abs(it - cur) < 0.05f }
        val next = steps[(idx + 1) % steps.size]
        setChannelVolumeScale(ctx, channelKey, next)
        return next
    }

    /** Overscan percentage (0%..10% in 1% steps) mapped cleanly to dp padding for Fire OS 6 / TVs. */
    fun getOverscanPercent(ctx: Context): Int =
        (getOverscanMarginDp(ctx) / 4).coerceIn(0, 10)

    fun setOverscanPercent(ctx: Context, percent: Int) {
        val clamped = percent.coerceIn(0, 10)
        setOverscanMarginDp(ctx, clamped * 4)
    }

    fun showDisplayAndUxDialog(activity: android.app.Activity, onChanged: () -> Unit = {}) {
        val curPct = getOverscanPercent(activity)
        val showCounts = isShowGroupCounts(activity)
        val holdLeft = isHoldLeftJumpToTopEnabled(activity)
        val items = arrayOf(
            "TV Overscan / Screen Margin: $curPct%",
            "Show Channel Counts in Groups: ${if (showCounts) "ON" else "OFF"}",
            "Hold-Left Jump to Top (TV D-pad): ${if (holdLeft) "ON" else "OFF"}"
        )
        android.app.AlertDialog.Builder(activity)
            .setTitle("Display & UX Settings")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        val nextPct = (curPct + 1) % 11
                        setOverscanPercent(activity, nextPct)
                        applyOverscanPadding(activity, activity.window?.decorView?.findViewById(android.R.id.content))
                        onChanged()
                        showDisplayAndUxDialog(activity, onChanged)
                    }
                    1 -> {
                        setShowGroupCounts(activity, !showCounts)
                        onChanged()
                        showDisplayAndUxDialog(activity, onChanged)
                    }
                    2 -> {
                        setHoldLeftJumpToTopEnabled(activity, !holdLeft)
                        onChanged()
                        showDisplayAndUxDialog(activity, onChanged)
                    }
                }
            }
            .setPositiveButton("Done", null)
            .show()
    }
}
