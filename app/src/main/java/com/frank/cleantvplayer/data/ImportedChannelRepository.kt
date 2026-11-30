package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import java.io.File

class ImportedChannelRepository private constructor(private val context: Context) {

    private data class StorageContainer(
        @SerializedName("source_url") val sourceUrl: String? = null,
        @SerializedName("last_updated") val lastUpdated: Long = 0L,
        @SerializedName("channels") val channels: List<ImportedChannel> = emptyList()
    )

    private val gson = Gson()
    private val storageFile: File by lazy {
        File(context.filesDir, "imported_channels.json")
    }

    private var cachedData: StorageContainer? = null

    companion object {
        @Volatile
        private var instance: ImportedChannelRepository? = null

        fun getInstance(context: Context): ImportedChannelRepository {
            return instance ?: synchronized(this) {
                instance ?: ImportedChannelRepository(context.applicationContext).also { instance = it }
            }
        }
    }

    @Synchronized
    private fun loadData(): StorageContainer {
        if (cachedData != null) return cachedData!!
        if (!storageFile.exists()) {
            cachedData = StorageContainer()
            return cachedData!!
        }
        return try {
            val json = storageFile.readText()
            val data = gson.fromJson(json, StorageContainer::class.java) ?: StorageContainer()
            cachedData = data
            data
        } catch (_: Exception) {
            StorageContainer()
        }
    }

    @Synchronized
    fun getChannels(): List<ImportedChannel> {
        return loadData().channels
    }

    @Synchronized
    fun getSourceUrl(): String? {
        return loadData().sourceUrl
    }

    @Synchronized
    fun getLastUpdated(): Long {
        return loadData().lastUpdated
    }

    @Synchronized
    fun saveChannels(channels: List<ImportedChannel>, sourceUrl: String? = null) {
        val currentSource = sourceUrl ?: loadData().sourceUrl
        val newContainer = StorageContainer(
            sourceUrl = currentSource,
            lastUpdated = System.currentTimeMillis(),
            channels = channels
        )
        try {
            val json = gson.toJson(newContainer)
            storageFile.writeText(json)
            cachedData = newContainer
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    fun saveOrUpdatePlaylist(newChannels: List<ImportedChannel>, playlistTag: String) {
        val current = getChannels()
        val retained = current.filter { it.sourceUrl != playlistTag }
        val combined = retained + newChannels
        val newContainer = StorageContainer(
            sourceUrl = playlistTag,
            lastUpdated = System.currentTimeMillis(),
            channels = combined
        )
        try {
            val json = gson.toJson(newContainer)
            storageFile.writeText(json)
            cachedData = newContainer
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    fun removeChannel(id: String) {
        val current = getChannels()
        val updated = current.filter { it.id != id }
        saveChannels(updated)
    }

    @Synchronized
    fun clearAll() {
        try {
            if (storageFile.exists()) {
                storageFile.delete()
            }
            cachedData = StorageContainer()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    @Synchronized
    fun getGroups(): List<String> {
        val set = linkedSetOf<String>()
        getChannels().forEach { set.add(it.groupTitle) }
        return set.toList()
    }

    @Synchronized
    fun getChannelsByGroup(group: String): List<ImportedChannel> {
        return getChannels().filter { it.groupTitle.equals(group, ignoreCase = true) }
    }
}
