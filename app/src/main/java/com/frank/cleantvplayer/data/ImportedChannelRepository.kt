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

    @Volatile private var quarantined = false

    @Synchronized
    private fun loadData(): StorageContainer {
        if (cachedData != null) return cachedData!!
        if (!storageFile.exists()) {
            cachedData = StorageContainer()
            return cachedData!!
        }
        val raw = try {
            storageFile.readText(Charsets.UTF_8)
        } catch (_: java.io.IOException) {
            quarantined = true
            return StorageContainer()
        }
        if (raw.isBlank()) {
            cachedData = StorageContainer()
            return cachedData!!
        }
        return try {
            val obj = com.google.gson.JsonParser.parseString(raw).asJsonObject
            val sourceUrl = (obj.get("source_url") ?: obj.get("sourceUrl"))
                ?.takeIf { !it.isJsonNull }?.asString
            val lastUpdated = (obj.get("last_updated") ?: obj.get("lastUpdated"))
                ?.takeIf { !it.isJsonNull }?.asLong ?: 0L
            val channels = mutableListOf<ImportedChannel>()
            val arr = obj.getAsJsonArray("channels")
            if (arr != null) {
                for (el in arr) {
                    if (!el.isJsonObject) {
                        runCatching { android.util.Log.w("ImportedChannelRepo", "Skipping non-object channel element") }
                        continue
                    }
                    try {
                        val ch = gson.fromJson(el, ImportedChannel::class.java)
                        if (ch != null) channels.add(ch)
                    } catch (_: Exception) {}
                }
            }
            val data = StorageContainer(sourceUrl = sourceUrl, lastUpdated = lastUpdated, channels = channels)
            quarantined = false
            cachedData = data
            data
        } catch (_: com.google.gson.JsonParseException) {
            val bak = com.frank.cleantvplayer.util.AtomicFileHelper.quarantineFile(storageFile)
            quarantined = (bak == null)
            StorageContainer()
        } catch (_: IllegalStateException) {
            val bak = com.frank.cleantvplayer.util.AtomicFileHelper.quarantineFile(storageFile)
            quarantined = (bak == null)
            StorageContainer()
        } catch (_: ClassCastException) {
            val bak = com.frank.cleantvplayer.util.AtomicFileHelper.quarantineFile(storageFile)
            quarantined = (bak == null)
            StorageContainer()
        } catch (_: NumberFormatException) {
            val bak = com.frank.cleantvplayer.util.AtomicFileHelper.quarantineFile(storageFile)
            quarantined = (bak == null)
            StorageContainer()
        } catch (_: UnsupportedOperationException) {
            val bak = com.frank.cleantvplayer.util.AtomicFileHelper.quarantineFile(storageFile)
            quarantined = (bak == null)
            StorageContainer()
        } catch (_: IllegalArgumentException) {
            val bak = com.frank.cleantvplayer.util.AtomicFileHelper.quarantineFile(storageFile)
            quarantined = (bak == null)
            StorageContainer()
        } catch (_: Exception) {
            quarantined = true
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
        if (quarantined && channels.isEmpty()) return
        val currentSource = sourceUrl ?: loadData().sourceUrl
        val newContainer = StorageContainer(
            sourceUrl = currentSource,
            lastUpdated = System.currentTimeMillis(),
            channels = channels
        )
        try {
            val json = gson.toJson(newContainer)
            com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(storageFile, json)
            quarantined = false
            cachedData = newContainer
        } catch (t: Throwable) {
            t.printStackTrace()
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
            com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(storageFile, json)
            quarantined = false
            cachedData = newContainer
        } catch (t: Throwable) {
            t.printStackTrace()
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
        } catch (t: Throwable) {
            t.printStackTrace()
        }
    }
}
