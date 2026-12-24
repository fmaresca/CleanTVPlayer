package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File

data class WatchLaterRecord(
    val id: String,
    val title: String,
    val type: String, // "MOVIE", "SERIES"
    val streamId: Int? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val streamUrl: String? = null,
    val addedTimestamp: Long = System.currentTimeMillis()
)

class WatchLaterRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "watch_later.json")
    private val dismissedFile = File(appContext.filesDir, "dismissed_portal_watchlist.json")
    private val gson = Gson()
    private val itemsMap = LinkedHashMap<String, WatchLaterRecord>()
    private val dismissedPortalIds = LinkedHashSet<String>()

    @Volatile private var itemsQuarantined = false
    @Volatile private var dismissedQuarantined = false

    init {
        loadFromFile()
        loadDismissedFromFile()
    }

    @Synchronized
    private fun loadFromFile() {
        val result = com.frank.cleantvplayer.util.AtomicFileHelper.readJsonListWithRecovery(
            file,
            gson,
            WatchLaterRecord::class.java
        )
        itemsQuarantined = result.quarantined && result.quarantinedFile == null
        if (!result.quarantined) {
            itemsMap.clear()
            result.items.forEach { itemsMap[it.id] = it }
        }
    }

    @Synchronized
    private fun persistToFile() {
        if (itemsQuarantined) return
        try {
            val json = gson.toJson(itemsMap.values.toList())
            com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(file, json)
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }

    @Synchronized
    internal fun replaceAllRecords(records: List<WatchLaterRecord>) {
        itemsQuarantined = false
        itemsMap.clear()
        records.forEach { rec ->
            if (rec.id.isNotBlank()) {
                itemsMap[rec.id] = rec
            }
        }
        persistToFile()
    }

    @Synchronized
    fun isWatchLater(id: String): Boolean = itemsMap.containsKey(id)

    @Synchronized
    fun getAllRecords(): List<WatchLaterRecord> {
        return itemsMap.values
            .sortedByDescending { if (it.addedTimestamp > 0L) it.addedTimestamp else Long.MIN_VALUE }
    }

    @Synchronized
    fun getAll(): List<MediaItem> {
        return getAllRecords()
            .map { rec ->
                MediaItem(
                    code = rec.streamId,
                    rawId = rec.id,
                    title = rec.title,
                    cover = rec.posterUrl,
                    background = rec.backdropUrl,
                    streamUrl = rec.streamUrl,
                    explicitType = rec.type
                )
            }
    }

    fun add(item: MediaItem, addedTimestamp: Long = System.currentTimeMillis()) {
        val record = WatchLaterRecord(
            id = item.id,
            title = item.title,
            type = item.type,
            streamId = item.streamId,
            posterUrl = item.posterUrl,
            backdropUrl = item.backdropUrl,
            streamUrl = item.streamUrl,
            addedTimestamp = addedTimestamp
        )
        synchronized(this) {
            itemsMap[record.id] = record
            persistToFile()
            if (dismissedPortalIds.remove(record.id)) {
                persistDismissedToFile()
            }
        }
    }

    fun remove(id: String) {
        synchronized(this) {
            if (itemsMap.remove(id) != null) {
                persistToFile()
            }
        }
    }

    fun clearAll() {
        synchronized(this) {
            if (itemsMap.isNotEmpty()) {
                itemsMap.clear()
                persistToFile()
            }
        }
    }

    @Synchronized
    private fun loadDismissedFromFile() {
        val result = com.frank.cleantvplayer.util.AtomicFileHelper.readJsonListWithRecovery(
            dismissedFile,
            gson,
            String::class.java
        )
        dismissedQuarantined = result.quarantined && result.quarantinedFile == null
        if (!result.quarantined) {
            dismissedPortalIds.clear()
            result.items.forEach { dismissedPortalIds.add(it) }
        }
    }

    @Synchronized
    private fun persistDismissedToFile() {
        if (dismissedQuarantined) return
        try {
            com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(
                dismissedFile,
                gson.toJson(dismissedPortalIds.toList())
            )
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }

    @Synchronized
    fun dismissPortalWatchlistItems(ids: Collection<String>) {
        if (dismissedPortalIds.addAll(ids)) {
            persistDismissedToFile()
        }
    }

    @Synchronized
    fun getDismissedPortalWatchlistIds(): Set<String> = dismissedPortalIds.toSet()

    @Synchronized
    fun getDismissedPortalWatchlistCount(): Int = dismissedPortalIds.size

    @Synchronized
    fun clearDismissedPortalWatchlist() {
        if (dismissedPortalIds.isNotEmpty()) {
            dismissedPortalIds.clear()
            persistDismissedToFile()
        }
    }

    companion object {
        @Volatile
        private var instance: WatchLaterRepository? = null

        fun isWatchListHeader(header: String): Boolean {
            val h = header.trim().lowercase()
            return h.contains("watch list") || h.contains("watchlist") || h.contains("watch later")
        }

        fun getInstance(context: Context): WatchLaterRepository {
            return instance ?: synchronized(this) {
                instance ?: WatchLaterRepository(context).also { instance = it }
            }
        }
    }
}
