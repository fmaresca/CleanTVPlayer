package com.frank.cleantvplayer.util

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgSanitizer
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.ImportedChannel
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.tv.HomeScreenSyncManager

/**
 * Shared single-source-of-truth Favorite toggle helper for TV long-press OK,
 * EPG rows, Episode cards, Search results, and Phone parity.
 */
object FavoriteToggleHelper {

    private const val PREFS_HINTS = "daotv_ux_hints"
    private const val KEY_LONG_PRESS_HINT_SHOWN = "long_press_fav_hint_shown"
    private const val BADGE_TAG = "daotv_fav_star_badge"

    fun toggleChannel(
        context: Context,
        channel: Channel,
        triggerView: View? = null,
        onResult: ((nowFavorite: Boolean) -> Unit)? = null
    ): Boolean {
        val appCtx = context.applicationContext
        val token = runCatching { AuthRepository(appCtx).token }.getOrDefault("")
        val favRepo = FavoritesRepository.getInstance(appCtx)
        val displayName = EpgSanitizer.displayChannelName(channel)

        performHaptic(triggerView)
        val nowFav = favRepo.toggleFavoriteChannel(channel, token)
        HomeScreenSyncManager.triggerSync(appCtx, if (nowFav) "fav_add_live" else "fav_remove_live")
        showTvToast(
            context,
            if (nowFav) "Added to Favorites: $displayName" else "Removed from Favorites: $displayName"
        )
        maybeShowOneTimeHint(context)
        onResult?.invoke(nowFav)
        return nowFav
    }

    fun toggleMedia(
        context: Context,
        item: MediaItem,
        labelOverride: String? = null,
        triggerView: View? = null,
        onResult: ((nowFavorite: Boolean) -> Unit)? = null
    ): Boolean {
        val appCtx = context.applicationContext
        val token = runCatching { AuthRepository(appCtx).token }.getOrDefault("")
        val favRepo = FavoritesRepository.getInstance(appCtx)
        val label = labelOverride ?: item.title

        performHaptic(triggerView)
        val nowFav = favRepo.toggleFavorite(item, token)
        HomeScreenSyncManager.triggerSync(appCtx, if (nowFav) "fav_add_vod" else "fav_remove_vod")
        showTvToast(
            context,
            if (nowFav) "Added to Favorites: $label" else "Removed from Favorites: $label"
        )
        maybeShowOneTimeHint(context)
        onResult?.invoke(nowFav)
        return nowFav
    }

    fun toggleImportedChannel(
        context: Context,
        channel: ImportedChannel,
        triggerView: View? = null,
        onResult: ((nowFavorite: Boolean) -> Unit)? = null
    ): Boolean {
        val mi = MediaItem(
            rawId = channel.id,
            title = channel.name,
            explicitType = "LIVE",
            isLiveRaw = 1,
            streamUrl = channel.streamUrl,
            cover = channel.logoUrl
        )
        return toggleMedia(context, mi, labelOverride = channel.name, triggerView = triggerView, onResult = onResult)
    }

    fun applyAccessibility(
        view: View,
        baseDescription: String,
        isFavorite: Boolean,
        onToggle: () -> Unit
    ) {
        view.contentDescription = if (isFavorite) {
            "$baseDescription, Favorited"
        } else {
            "$baseDescription, Not favorited"
        }
        ViewCompat.replaceAccessibilityAction(
            view,
            AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_LONG_CLICK,
            if (isFavorite) "Remove from Favorites" else "Add to Favorites"
        ) { _, _ ->
            onToggle()
            true
        }
    }

    fun bindStarBadge(container: ViewGroup, isFavorite: Boolean, animate: Boolean = false) {
        var badge = container.findViewWithTag<TextView>(BADGE_TAG)
        if (!isFavorite) {
            badge?.visibility = View.GONE
            return
        }
        if (badge == null) {
            val density = container.resources.displayMetrics.density
            val dp = { v: Int -> (v * density).toInt() }
            badge = TextView(container.context).apply {
                tag = BADGE_TAG
                text = "★"
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#FFD54F"))
                gravity = Gravity.CENTER
                setPadding(dp(5), dp(2), dp(5), dp(2))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#CC0D131E"))
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), Color.parseColor("#80FFD54F"))
                }
            }
            val lp = when (container) {
                is FrameLayout -> FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply {
                    val m = (4 * container.resources.displayMetrics.density).toInt()
                    setMargins(m, m, m, m)
                }
                else -> ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            container.addView(badge, lp)
        }
        badge.visibility = View.VISIBLE
        if (animate) {
            badge.scaleX = 0.65f
            badge.scaleY = 0.65f
            badge.animate().scaleX(1.18f).scaleY(1.18f).setDuration(110L).withEndAction {
                badge.animate().scaleX(1.0f).scaleY(1.0f).setDuration(100L).start()
            }.start()
        }
    }

    private fun performHaptic(view: View?) {
        if (view == null) return
        runCatching {
            view.isHapticFeedbackEnabled = true
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        }
    }

    private fun showTvToast(context: Context, message: String) {
        val toast = Toast.makeText(context, message, Toast.LENGTH_SHORT)
        if (DeviceModeManager.isTv(context)) {
            toast.setGravity(Gravity.TOP or Gravity.CENTER_HORIZONTAL, 0, 48)
        }
        toast.show()
    }

    private fun maybeShowOneTimeHint(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_HINTS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_LONG_PRESS_HINT_SHOWN, false)) {
            prefs.edit().putBoolean(KEY_LONG_PRESS_HINT_SHOWN, true).apply()
        }
    }

    fun showOnboardingHintIfNeeded(context: Context) {
        if (!DeviceModeManager.isTv(context)) return
        val prefs = context.getSharedPreferences(PREFS_HINTS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_LONG_PRESS_HINT_SHOWN, false)) {
            prefs.edit().putBoolean(KEY_LONG_PRESS_HINT_SHOWN, true).apply()
            showTvToast(context, "Tip: Long-press OK on any item to toggle Favorite")
        }
    }
}
