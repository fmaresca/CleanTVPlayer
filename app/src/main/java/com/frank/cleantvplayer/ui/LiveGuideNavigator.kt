package com.frank.cleantvplayer.ui

import android.content.Context
import android.content.Intent
import com.frank.cleantvplayer.data.MediaItem

/**
 * Single shared launcher for TV Guide / Live TV Categories / Browse by Category / All Channels
 * and Favorite Live TV across TV & Phone.
 *
 * Always routes to [LiveTvCategoriesActivity] with identical dataset (`ALL` + `FAVORITES` +
 * grouped categories), order, and counts, invoking optional TV focus-capture callback before launch.
 */
object LiveGuideNavigator {
    private val NON_ALNUM_RE = Regex("[^a-z0-9\\s]+")
    private val MULTI_SPACE_RE = Regex("\\s+")

    private val TV_GUIDE_TITLES = setOf(
        "tv guide",
        "epg guide",
        "live tv guide",
        "live guide",
        "channel guide",
        "all channels"
    )

    fun normalizeLabel(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return MULTI_SPACE_RE.replace(NON_ALNUM_RE.replace(raw.trim().lowercase(), " "), " ").trim()
    }

    fun isTvGuideOrPopularChannelRow(header: String?): Boolean {
        val norm = normalizeLabel(header)
        if (norm.isBlank()) return false
        return (norm.contains("live tv") && norm.contains("trending")) ||
            norm.contains("popular channels") ||
            norm.contains("live channels")
    }

    fun isTvGuideItem(item: MediaItem): Boolean {
        val normTitle = normalizeLabel(item.title)
        if (normTitle in TV_GUIDE_TITLES) return true
        return normTitle.contains("tv guide") ||
            normTitle.contains("epg guide") ||
            (item.isLive && normTitle.contains("guide"))
    }

    fun openCategories(context: Context, onBeforeLaunch: (() -> Unit)? = null) {
        onBeforeLaunch?.invoke()
        context.startActivity(Intent(context, LiveTvCategoriesActivity::class.java))
    }

    fun openEpgGuide(context: Context, initialQuery: String? = null, onBeforeLaunch: (() -> Unit)? = null) {
        onBeforeLaunch?.invoke()
        val target = if (com.frank.cleantvplayer.util.DeviceModeManager.isTv(context)) {
            EpgActivity::class.java
        } else {
            com.frank.cleantvplayer.ui.phone.PhoneEpgActivity::class.java
        }
        val intent = Intent(context, target).apply {
            if (!initialQuery.isNullOrBlank()) {
                putExtra(EpgActivity.EXTRA_INITIAL_SEARCH_QUERY, initialQuery.trim())
            }
        }
        context.startActivity(intent)
    }

    fun openFavoriteLive(context: Context, onBeforeLaunch: (() -> Unit)? = null) {
        onBeforeLaunch?.invoke()
        context.startActivity(Intent(context, FavoritesLiveEpgActivity::class.java))
    }
}
