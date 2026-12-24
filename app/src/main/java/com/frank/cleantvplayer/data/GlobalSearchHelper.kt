package com.frank.cleantvplayer.data

import android.content.Context

data class LiveSearchResult(
    val name: String,
    val category: String,
    val isImported: Boolean,
    val channel: Channel? = null,
    val importedChannel: ImportedChannel? = null
)

data class MergedSearchResults(
    val movies: List<MediaItem>,
    val series: List<MediaItem>,
    val liveChannels: List<LiveSearchResult>,
    val hasNetworkError: Boolean = false
) {
    val isEmpty: Boolean
        get() = movies.isEmpty() && series.isEmpty() && liveChannels.isEmpty()
}

object GlobalSearchHelper {
    @Volatile
    private var cachedProviderChannels: List<Channel>? = null

    fun updateCachedProviderChannels(channels: List<Channel>) {
        if (channels.isNotEmpty()) {
            cachedProviderChannels = channels
        }
    }

    fun search(context: Context, query: String, token: String): MergedSearchResults {
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            return MergedSearchResults(emptyList(), emptyList(), emptyList())
        }

        val apiClient = MediaApiClient.getInstance(context)

        // 1. Provider VOD search (movies & series)
        val vodResults = apiClient.search(trimmed, token)
        val movies = sortExactFirst(
            vodResults.filter { !it.isSeries && !it.isLive },
            trimmed
        ) { it.title }
        val series = sortExactFirst(
            vodResults.filter { it.isSeries },
            trimmed
        ) { it.title }

        // 2. Client-side live channel search (provider live list + imported M3U + provider-search live hits)
        val existingCache = cachedProviderChannels
        val providerChannels = if (!existingCache.isNullOrEmpty()) {
            existingCache
        } else {
            val fetched = apiClient.getLiveChannels(token)
            if (fetched.isNotEmpty()) {
                cachedProviderChannels = fetched
            }
            fetched
        }
        val importedChannels = ImportedChannelRepository.getInstance(context).getChannels()

        val liveMatches = mutableListOf<LiveSearchResult>()
        val seenLiveKeys = HashSet<String>()
        fun addUniqueLive(res: LiveSearchResult) {
            val key = "${res.isImported}:${res.channel?.streamId ?: res.importedChannel?.id ?: ""}:${res.name.trim().lowercase()}"
            if (seenLiveKeys.add(key)) {
                liveMatches.add(res)
            }
        }
        providerChannels.forEachIndexed { idx, ch ->
            if (SearchMatcher.matchesChannel(ch, trimmed, idx + 1)) {
                addUniqueLive(
                    LiveSearchResult(
                        name = ch.name,
                        category = ch.streamType?.takeIf { it.isNotBlank() } ?: "Live TV",
                        isImported = false,
                        channel = ch
                    )
                )
            }
        }
        // Map any live items returned directly by provider search (never drop them)
        vodResults.filter { it.isLive }.forEach { item ->
            val ch = Channel(
                streamId = item.streamId ?: item.id.toIntOrNull() ?: 0,
                name = item.title,
                logoUrl = item.posterUrl ?: item.backdropUrl,
                streamUrl = item.streamUrl
            )
            addUniqueLive(
                LiveSearchResult(
                    name = item.title,
                    category = "Live TV",
                    isImported = false,
                    channel = ch
                )
            )
        }
        importedChannels.forEachIndexed { idx, imp ->
            if (SearchMatcher.matchesImportedChannel(imp, trimmed, idx + 1)) {
                addUniqueLive(
                    LiveSearchResult(
                        name = imp.name,
                        category = imp.groupTitle.ifBlank { "Imported M3U" },
                        isImported = true,
                        importedChannel = imp
                    )
                )
            }
        }

        val sortedLive = sortExactFirst(liveMatches, trimmed) { it.name }
        val searchStatus = apiClient.diagnosticsMap["search"]?.lastStatusCode ?: 200
        val liveStatus = apiClient.diagnosticsMap["getLiveChannels"]?.lastStatusCode ?: 200
        val liveFetchFailed = providerChannels.isEmpty() && liveStatus !in 200..299
        return MergedSearchResults(
            movies = movies,
            series = series,
            liveChannels = sortedLive,
            hasNetworkError = (searchStatus !in 200..299) || liveFetchFailed
        )
    }

    fun <T> sortExactFirst(items: List<T>, query: String, nameSelector: (T) -> String): List<T> {
        if (items.size <= 1) return items
        val exact = mutableListOf<T>()
        val rest = mutableListOf<T>()
        for (item in items) {
            if (nameSelector(item).trim().equals(query, ignoreCase = true)) {
                exact.add(item)
            } else {
                rest.add(item)
            }
        }
        return exact + rest
    }
}
