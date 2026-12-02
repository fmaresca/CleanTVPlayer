package com.frank.cleantvplayer.data

import android.content.Context
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

data class EpgGroup(
    val title: String,
    val channels: List<Channel>,
    val isFavorites: Boolean = false
)

sealed class EpgListItem {
    data class Header(
        val title: String,
        val count: Int,
        val isCollapsed: Boolean,
        val isFavorites: Boolean = false
    ) : EpgListItem()

    data class ChannelItem(
        val channel: Channel
    ) : EpgListItem()
}

object EpgCategoryHelper {
    const val FAVORITES_HEADER = "★ Favorites"
    const val OTHER_HEADER = "Other"

    /**
     * Loads live channels and groups them into:
     * 1. "★ Favorites" (pinned first, if any favorite channels exist)
     * 2. Category groups in API/tag order (from Channel.streamType or epg_tags.php fallback)
     * 3. "Other" (at the end, if any uncategorized channels exist)
     *
     * Every channel appears in exactly one group (no duplicates, no missing channels).
     */
    suspend fun loadGroupedChannels(
        context: Context,
        apiClient: MediaApiClient,
        token: String
    ): List<EpgGroup> = coroutineScope {
        val channels = apiClient.getLiveChannels(token)
        if (channels.isEmpty()) return@coroutineScope emptyList()

        // If getLiveChannels didn't carry a category field, try epg_tags.php + per-tag channel IDs
        val tagNameByStreamId = mutableMapOf<Int, String>()
        val tagOrder = mutableListOf<String>()
        if (channels.all { it.streamType.isNullOrBlank() }) {
            val tags = apiClient.getEpgTags(token)
            if (tags.isNotEmpty()) {
                val taggedLists = tags.map { tag ->
                    async {
                        val tagLabel = tag.name.ifBlank { tag.id }.trim()
                        val tagChannels = if (tag.id.isNotBlank()) apiClient.getLiveChannels(token, tag.id) else emptyList()
                        tagLabel to tagChannels
                    }
                }.awaitAll()
                for ((tagLabel, tagChannels) in taggedLists) {
                    if (tagLabel.isNotBlank() && tagChannels.isNotEmpty()) {
                        if (!tagOrder.contains(tagLabel)) tagOrder.add(tagLabel)
                        for (ch in tagChannels) {
                            tagNameByStreamId.putIfAbsent(ch.streamId, tagLabel)
                        }
                    }
                }
            }
        }

        val favRepo = FavoritesRepository.getInstance(context)
        val favoriteChannels = mutableListOf<Channel>()
        val categorized = LinkedHashMap<String, MutableList<Channel>>()
        for (tagName in tagOrder) {
            categorized[tagName] = mutableListOf()
        }
        val otherChannels = mutableListOf<Channel>()

        for (ch in channels) {
            if (favRepo.isFavorite(ch.id)) {
                favoriteChannels.add(ch)
                continue
            }
            val category = ch.streamType?.trim()?.takeIf { it.isNotBlank() }
                ?: tagNameByStreamId[ch.streamId]?.takeIf { it.isNotBlank() }
            if (category != null) {
                categorized.getOrPut(category) { mutableListOf() }.add(ch)
            } else {
                otherChannels.add(ch)
            }
        }

        val result = mutableListOf<EpgGroup>()
        if (favoriteChannels.isNotEmpty()) {
            result.add(EpgGroup(FAVORITES_HEADER, favoriteChannels, isFavorites = true))
        }
        for ((cat, list) in categorized) {
            if (list.isNotEmpty()) {
                result.add(EpgGroup(cat, list))
            }
        }
        if (otherChannels.isNotEmpty()) {
            result.add(EpgGroup(OTHER_HEADER, otherChannels))
        }
        result
    }

    fun flattenGroups(
        groups: List<EpgGroup>,
        collapsedHeaders: Set<String>
    ): List<EpgListItem> {
        val items = mutableListOf<EpgListItem>()
        for (group in groups) {
            val isCollapsed = collapsedHeaders.contains(group.title)
            items.add(EpgListItem.Header(group.title, group.channels.size, isCollapsed, group.isFavorites))
            if (!isCollapsed) {
                for (ch in group.channels) {
                    items.add(EpgListItem.ChannelItem(ch))
                }
            }
        }
        return items
    }
}
