package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

data class FavoriteRecord(
    val id: String,
    val title: String,
    val type: String, // "LIVE", "MOVIE", "SERIES"
    val streamId: Int? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val streamUrl: String? = null,
    val addedTimestamp: Long = System.currentTimeMillis()
)

class FavoritesRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, "favorites.json")
    private val gson = Gson()
    private val favoritesMap = LinkedHashMap<String, FavoriteRecord>()
    private val coroutineScope = CoroutineScope(Dispatchers.IO)

    init {
        loadFromFile()
    }

    @Synchronized
    private fun loadFromFile() {
        if (!file.exists()) return
        try {
            val json = file.readText()
            val listType = object : TypeToken<List<FavoriteRecord>>() {}.type
            val list: List<FavoriteRecord>? = gson.fromJson(json, listType)
            favoritesMap.clear()
            list?.forEach { favoritesMap[it.id] = it }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    private fun persistToFile() {
        try {
            val list = favoritesMap.values.toList()
            val json = gson.toJson(list)
            file.writeText(json)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    fun isFavorite(id: String): Boolean {
        return favoritesMap.containsKey(id)
    }

    @Synchronized
    fun getAllFavoriteRecords(): List<FavoriteRecord> {
        return favoritesMap.values.toList().sortedByDescending { it.addedTimestamp }
    }

    @Synchronized
    fun getAllFavoriteMediaItems(): List<MediaItem> {
        return favoritesMap.values.map { rec ->
            MediaItem(
                code = rec.streamId,
                rawId = rec.id,
                title = rec.title,
                cover = rec.posterUrl,
                background = rec.backdropUrl,
                streamUrl = rec.streamUrl,
                explicitType = rec.type
            )
        }.sortedWith { a, b ->
            val aNum = a.id.toLongOrNull()
            val bNum = b.id.toLongOrNull()
            when {
                aNum != null && bNum != null -> bNum.compareTo(aNum)
                aNum != null -> -1
                bNum != null -> 1
                else -> 0
            }
        }
    }

    fun addFavorite(item: MediaItem, token: String? = null) {
        val record = FavoriteRecord(
            id = item.id,
            title = item.title,
            type = item.type,
            streamId = item.streamId,
            posterUrl = item.posterUrl,
            backdropUrl = item.backdropUrl,
            streamUrl = item.streamUrl
        )
        synchronized(this) {
            favoritesMap[record.id] = record
            persistToFile()
        }
        syncToProvider(record, action = 1, token = token)
    }

    fun addFavoriteChannel(channel: Channel, token: String? = null) {
        val record = FavoriteRecord(
            id = channel.id,
            title = channel.name,
            type = "LIVE",
            streamId = channel.streamId,
            posterUrl = channel.logoUrl,
            backdropUrl = channel.logoUrl,
            streamUrl = channel.streamUrl
        )
        synchronized(this) {
            favoritesMap[record.id] = record
            persistToFile()
        }
        syncToProvider(record, action = 1, token = token)
    }

    fun removeFavorite(id: String, token: String? = null) {
        val removed = synchronized(this) {
            val rec = favoritesMap.remove(id)
            if (rec != null) {
                persistToFile()
            }
            rec
        }
        if (removed != null) {
            syncToProvider(removed, action = 2, token = token)
        }
    }

    fun toggleFavorite(item: MediaItem, token: String? = null): Boolean {
        return if (isFavorite(item.id)) {
            removeFavorite(item.id, token)
            false
        } else {
            addFavorite(item, token)
            true
        }
    }

    fun toggleFavoriteChannel(channel: Channel, token: String? = null): Boolean {
        return if (isFavorite(channel.id)) {
            removeFavorite(channel.id, token)
            false
        } else {
            addFavoriteChannel(channel, token)
            true
        }
    }

    private fun syncToProvider(record: FavoriteRecord, action: Int, token: String?) {
        if (token.isNullOrBlank() || record.streamId == null || record.streamId <= 0) return
        coroutineScope.launch {
            try {
                val client = MediaApiClient.getInstance(appContext)
                val typeCode = when (record.type.uppercase()) {
                    "LIVE" -> 1
                    "SERIES" -> 2
                    else -> 0 // MOVIE
                }
                val req = FavoriteRequest(
                    stream_id = if (record.type.uppercase() == "LIVE") record.streamId else 0,
                    title_id = if (record.type.uppercase() != "LIVE") record.streamId else 0,
                    title_type = typeCode
                )
                client.saveOrRemoveFavorite(token, req, action)
            } catch (e: Exception) {
                // Provider-first with graceful offline fallback
                e.printStackTrace()
            }
        }
    }

    companion object {
        @Volatile
        private var instance: FavoritesRepository? = null

        fun getInstance(context: Context): FavoritesRepository {
            return instance ?: synchronized(this) {
                instance ?: FavoritesRepository(context).also { instance = it }
            }
        }
    }
}
