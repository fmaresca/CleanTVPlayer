package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class PlaybackPositionRepository private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val gson = Gson()

    companion object {
        private const val PREFS_NAME = "playback_positions_prefs"
        private const val KEY_POSITIONS_MAP = "positions_map"
        const val PRUNE_RETENTION_MS = 30L * 24 * 60 * 60 * 1000L // 30 days
        const val WATCHED_THRESHOLD_RATIO = 0.95

        @Volatile
        private var instance: PlaybackPositionRepository? = null

        fun getInstance(context: Context): PlaybackPositionRepository {
            return instance ?: synchronized(this) {
                instance ?: PlaybackPositionRepository(context).also { instance = it }
            }
        }
    }

    @Synchronized
    private fun loadMap(): MutableMap<String, PlaybackPosition> {
        val raw = prefs.getString(KEY_POSITIONS_MAP, null) ?: return mutableMapOf()
        return try {
            val type = object : TypeToken<MutableMap<String, PlaybackPosition>>() {}.type
            gson.fromJson(raw, type) ?: mutableMapOf()
        } catch (e: Exception) {
            mutableMapOf()
        }
    }

    @Synchronized
    private fun saveMap(map: Map<String, PlaybackPosition>) {
        val json = gson.toJson(map)
        prefs.edit().putString(KEY_POSITIONS_MAP, json).apply()
    }

    fun savePosition(
        id: String,
        title: String,
        type: String,
        positionMs: Long,
        durationMs: Long,
        streamUrl: String? = null,
        streamId: Int = -1,
        posterUrl: String? = null,
        isLive: Boolean = false,
        season: Int? = null,
        episode: Int? = null
    ) {
        if (isLive || type.equals("LIVE", ignoreCase = true) || id.isBlank()) return

        val now = System.currentTimeMillis()
        val isCompleted = durationMs > 0 && positionMs >= (durationMs * WATCHED_THRESHOLD_RATIO).toLong()

        val map = loadMap()
        val existing = map[id]
        val resolvedPoster = posterUrl ?: existing?.posterUrl
        val resolvedSeason = season ?: existing?.season
        val resolvedEpisode = episode ?: existing?.episode

        if (isCompleted) {
            map[id] = PlaybackPosition(
                id = id,
                title = title,
                type = type,
                positionMs = 0L,
                durationMs = durationMs,
                updatedAt = now,
                streamUrl = streamUrl ?: existing?.streamUrl,
                streamId = if (streamId > 0) streamId else (existing?.streamId ?: -1),
                isWatched = true,
                posterUrl = resolvedPoster,
                season = resolvedSeason,
                episode = resolvedEpisode
            )
        } else if (positionMs > 0) {
            map[id] = PlaybackPosition(
                id = id,
                title = title,
                type = type,
                positionMs = positionMs,
                durationMs = durationMs,
                updatedAt = now,
                streamUrl = streamUrl ?: existing?.streamUrl,
                streamId = if (streamId > 0) streamId else (existing?.streamId ?: -1),
                isWatched = false,
                posterUrl = resolvedPoster,
                season = resolvedSeason,
                episode = resolvedEpisode
            )
        }
        saveMap(map)
    }

    fun getPosition(id: String): PlaybackPosition? {
        if (id.isBlank()) return null
        val map = loadMap()
        return map[id]
    }

    fun markWatched(id: String) {
        if (id.isBlank()) return
        val map = loadMap()
        val existing = map[id]
        if (existing != null) {
            map[id] = existing.copy(isWatched = true, positionMs = 0L, updatedAt = System.currentTimeMillis())
            saveMap(map)
        }
    }

    fun isWatched(id: String): Boolean {
        if (id.isBlank()) return false
        val map = loadMap()
        return map[id]?.isWatched == true
    }

    fun clearPosition(id: String) {
        if (id.isBlank()) return
        val map = loadMap()
        if (map.remove(id) != null) {
            saveMap(map)
        }
    }

    fun clearAllPositions() {
        saveMap(emptyMap())
    }

    fun getAllContinueWatching(): List<PlaybackPosition> {
        return getContinueWatching(sinceMs = null)
    }

    fun getContinueWatching(sinceMs: Long? = null): List<PlaybackPosition> {
        val map = loadMap()
        return map.values
            .filter {
                !it.isWatched &&
                    it.positionMs > 0 &&
                    (it.durationMs <= 0 || it.positionMs < (it.durationMs * WATCHED_THRESHOLD_RATIO).toLong()) &&
                    (sinceMs == null || it.updatedAt >= sinceMs)
            }
            .sortedByDescending { it.updatedAt }
    }

    fun reconcileServerPosition(id: String, serverPositionMs: Long): Boolean {
        if (id.isBlank() || serverPositionMs <= 0L) return false
        val map = loadMap()
        val existing = map[id] ?: return false
        if (existing.isWatched) return false
        if (existing.durationMs > 0 && serverPositionMs >= (existing.durationMs * WATCHED_THRESHOLD_RATIO).toLong()) {
            return false
        }
        if (serverPositionMs == existing.positionMs) return false
        map[id] = existing.copy(positionMs = serverPositionMs)
        saveMap(map)
        return true
    }

    fun pruneOldEntries() {
        val map = loadMap()
        val cutoff = System.currentTimeMillis() - PRUNE_RETENTION_MS
        val initialSize = map.size
        map.entries.removeIf { it.value.updatedAt < cutoff }
        if (map.size != initialSize) {
            saveMap(map)
        }
    }
}
