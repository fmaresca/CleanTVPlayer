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
    private val gson = Gson()
    private val itemsMap = LinkedHashMap<String, WatchLaterRecord>()

    init {
        loadFromFile()
    }

    @Synchronized
    private fun loadFromFile() {
        if (!file.exists()) return
        try {
            val json = file.readText()
            val listType = object : TypeToken<List<WatchLaterRecord>>() {}.type
            val list: List<WatchLaterRecord>? = gson.fromJson(json, listType)
            itemsMap.clear()
            list?.forEach { itemsMap[it.id] = it }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    private fun persistToFile() {
        try {
            val json = gson.toJson(itemsMap.values.toList())
            file.writeText(json)
        } catch (e: Exception) {
            e.printStackTrace()
        }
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

    fun toggle(item: MediaItem): Boolean {
        return if (isWatchLater(item.id)) {
            remove(item.id)
            false
        } else {
            add(item)
            true
        }
    }

    companion object {
        @Volatile
        private var instance: WatchLaterRepository? = null

        fun getInstance(context: Context): WatchLaterRepository {
            return instance ?: synchronized(this) {
                instance ?: WatchLaterRepository(context).also { instance = it }
            }
        }
    }
}
