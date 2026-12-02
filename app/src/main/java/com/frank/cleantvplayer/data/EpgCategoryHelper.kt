package com.frank.cleantvplayer.data

import android.content.Context
import kotlinx.coroutines.async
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

    private val META_TAGS = setOf("ALL", "FAVORITES")

    /**
     * Loads live channels and groups them into:
     * 1. "★ Favorites" (pinned first, if any favorite channels exist)
     * 2. Category groups in API/tag order (from Channel.tags / epg_tags.php or non-numeric Channel.streamType)
     * 3. "Other" (at the end, if any uncategorized channels exist)
     *
     * Every channel appears in exactly one group (no duplicates, no missing channels).
     */
    suspend fun loadGroupedChannels(
        context: Context,
        apiClient: MediaApiClient,
        token: String
    ): List<EpgGroup> = coroutineScope {
        val channelsDeferred = async { apiClient.getLiveChannels(token) }
        val tagsDeferred = async { apiClient.getEpgTags(token) }
        val channels = channelsDeferred.await()
        if (channels.isEmpty()) return@coroutineScope emptyList()
        val tags = tagsDeferred.await()

        val favRepo = FavoritesRepository.getInstance(context)
        groupChannels(channels, tags) { favRepo.isFavorite(it.id) }
    }

    internal fun groupChannels(
        channels: List<Channel>,
        tags: List<Tag>,
        isFavorite: (Channel) -> Boolean
    ): List<EpgGroup> {
        val canonicalByKey = LinkedHashMap<String, String>()
        val tagOrder = mutableListOf<String>()
        for (tag in tags) {
            val label = tag.name.ifBlank { tag.id }.trim()
            if (label.isBlank()) continue
            val upper = label.uppercase()
            if (upper in META_TAGS) continue
            if (!tagOrder.contains(label)) tagOrder.add(label)
            canonicalByKey.putIfAbsent(label.lowercase(), label)
            val paramKey = tag.id.trim().replace('_', ' ').lowercase()
            if (paramKey.isNotBlank()) {
                canonicalByKey.putIfAbsent(paramKey, label)
            }
        }

        val favoriteChannels = mutableListOf<Channel>()
        val categorized = LinkedHashMap<String, MutableList<Channel>>()
        for (tagName in tagOrder) {
            categorized[tagName] = mutableListOf()
        }
        val otherChannels = mutableListOf<Channel>()

        for (ch in channels) {
            if (isFavorite(ch)) {
                favoriteChannels.add(ch)
                continue
            }
            val category = resolveCategory(ch, canonicalByKey)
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
        return result
    }

    private fun resolveCategory(ch: Channel, canonicalByKey: Map<String, String>): String? {
        // Ignore numeric stream_type values (e.g. "1" from epgjson.php); only use real category names.
        val rawStreamType = ch.streamType?.trim()?.takeIf { it.isNotBlank() && !it.all(Char::isDigit) }
        if (rawStreamType != null) {
            return canonicalByKey[rawStreamType.lowercase()] ?: rawStreamType
        }

        val rawTags = ch.tags?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            .orEmpty()
        for (tag in rawTags) {
            val canonical = canonicalByKey[tag.lowercase()]
            if (canonical != null) return canonical
        }
        return rawTags.firstOrNull()?.uppercase()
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
