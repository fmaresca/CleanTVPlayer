package com.frank.cleantvplayer.data

import android.content.Context
import android.content.SharedPreferences

enum class ChannelSortMode(val displayName: String) {
    DEFAULT("Default (Provider Order)"),
    A_TO_Z("Name (A to Z)"),
    FAVORITES_FIRST("Favorites First"),
    CATEGORY("Category / Group"),
    HEALTHY_FIRST("Healthy First")
}

class ChannelPreferencesRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences = appContext.getSharedPreferences("daotv_channel_preferences", Context.MODE_PRIVATE)

    private val KEY_HIDDEN_CHANNELS = "hidden_channel_ids"
    private val KEY_SORT_MODE = "channel_sort_mode"

    fun getHiddenChannelIds(): Set<String> {
        return prefs.getStringSet(KEY_HIDDEN_CHANNELS, emptySet()) ?: emptySet()
    }

    fun isChannelHidden(channelId: String): Boolean {
        return getHiddenChannelIds().contains(channelId)
    }

    fun setChannelHidden(channelId: String, hidden: Boolean) {
        val current = getHiddenChannelIds().toMutableSet()
        if (hidden) {
            current.add(channelId)
        } else {
            current.remove(channelId)
        }
        prefs.edit().putStringSet(KEY_HIDDEN_CHANNELS, current).apply()
    }

    fun unhideAllChannels() {
        prefs.edit().remove(KEY_HIDDEN_CHANNELS).apply()
    }

    fun getSortMode(): ChannelSortMode {
        val modeStr = prefs.getString(KEY_SORT_MODE, ChannelSortMode.DEFAULT.name)
        return try {
            ChannelSortMode.valueOf(modeStr ?: ChannelSortMode.DEFAULT.name)
        } catch (_: Exception) {
            ChannelSortMode.DEFAULT
        }
    }

    fun setSortMode(mode: ChannelSortMode) {
        prefs.edit().putString(KEY_SORT_MODE, mode.name).apply()
    }

    fun filterAndSort(channels: List<Channel>, favoritesRepo: FavoritesRepository? = null): List<Channel> {
        val hiddenIds = getHiddenChannelIds()
        val visible = channels.filter { !hiddenIds.contains(it.id) }
        return when (getSortMode()) {
            ChannelSortMode.DEFAULT -> visible
            ChannelSortMode.A_TO_Z -> visible.sortedBy { it.name.lowercase() }
            ChannelSortMode.FAVORITES_FIRST -> {
                if (favoritesRepo == null) visible
                else {
                    visible.sortedWith(
                        compareByDescending<Channel> { favoritesRepo.isFavorite("LIVE", it.id) }
                            .thenByDescending { favoritesRepo.isPinned(it.id) }
                            .thenBy { favoritesRepo.getSortRank(it.id) }
                            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name.trim() }
                            .thenBy { it.id }
                    )
                }
            }
            ChannelSortMode.CATEGORY -> visible.sortedWith(
                compareBy<Channel> { it.streamType ?: "Other" }.thenBy { it.name.lowercase() }
            )
            ChannelSortMode.HEALTHY_FIRST -> StreamHealthAndAlternateHelper.sortChannelsHealthyFirst(visible)
        }
    }

    companion object {
        @Volatile
        private var instance: ChannelPreferencesRepository? = null

        fun getInstance(context: Context): ChannelPreferencesRepository {
            return instance ?: synchronized(this) {
                instance ?: ChannelPreferencesRepository(context).also { instance = it }
            }
        }
    }
}
