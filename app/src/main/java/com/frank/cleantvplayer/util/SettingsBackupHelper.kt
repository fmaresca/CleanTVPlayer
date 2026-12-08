package com.frank.cleantvplayer.util

import android.content.Context
import android.net.Uri
import com.frank.cleantvplayer.data.*
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import java.io.InputStream
import java.io.OutputStream

data class SettingsBackup(
    @SerializedName("formatVersion") val formatVersion: Int = 2,
    @SerializedName("version") val version: Int = 2,
    @SerializedName("app") val app: String? = "DaoTV",
    @SerializedName("exportTimestamp") val exportTimestamp: Long = System.currentTimeMillis(),
    @SerializedName("favorites") val favorites: List<FavoriteRecord>? = emptyList(),
    @SerializedName("hiddenChannels") val hiddenChannels: List<String>? = emptyList(),
    @SerializedName("sortMode") val sortMode: String? = "DEFAULT",
    @SerializedName("reminders") val reminders: List<ReminderItem>? = emptyList(),
    @SerializedName("searchHistory") val searchHistory: List<String>? = emptyList(),
    @SerializedName("subtitleStyles") val subtitleStyles: Map<String, String>? = emptyMap(),
    @SerializedName("bufferPreset") val bufferPreset: String? = "Standard",
    @SerializedName("fallbackToggles") val fallbackToggles: Map<String, Boolean>? = emptyMap(),
    @SerializedName("watchLater") val watchLater: List<WatchLaterRecord>? = emptyList(),
    @SerializedName("playbackPositions") val playbackPositions: List<PlaybackPosition>? = emptyList(),
    @SerializedName("importedChannels") val importedChannels: List<ImportedChannel>? = emptyList()
)

object SettingsBackupHelper {
    private val gson = Gson()

    fun exportToJson(context: Context): String {
        val favRepo = FavoritesRepository.getInstance(context)
        val chanRepo = ChannelPreferencesRepository.getInstance(context)
        val remRepo = ReminderRepository.getInstance(context)
        val searchRepo = SearchHistoryRepository.getInstance(context)
        val wlRepo = WatchLaterRepository.getInstance(context)
        val posRepo = PlaybackPositionRepository.getInstance(context)
        val impRepo = ImportedChannelRepository.getInstance(context)

        val subStyles = mapOf(
            "size" to SubtitleStylePreferences.getSize(context),
            "color" to SubtitleStylePreferences.getColor(context),
            "background" to SubtitleStylePreferences.getBackground(context)
        )

        val toggles = mapOf(
            "thai_subtitles" to FallbackPreferences.isThaiSubtitlesEnabled(context),
            "thai_voice" to FallbackPreferences.isThaiVoiceSearchEnabled(context),
            "aggressive_retry" to FallbackPreferences.isAggressiveRetryEnabled(context),
            "local_favorites" to FallbackPreferences.isLocalFavoritesCacheEnabled(context),
            "dvr_enabled" to FallbackPreferences.isDvrEnabled(context)
        )

        val backup = SettingsBackup(
            favorites = favRepo.getAllFavoriteRecords(),
            hiddenChannels = chanRepo.getHiddenChannelIds().toList(),
            sortMode = chanRepo.getSortMode().name,
            reminders = remRepo.getAllReminders(),
            searchHistory = searchRepo.getRecentSearches(),
            subtitleStyles = subStyles,
            bufferPreset = FallbackPreferences.getPlaybackBufferPreset(context),
            fallbackToggles = toggles,
            watchLater = wlRepo.getAllRecords(),
            playbackPositions = posRepo.getAllContinueWatching(),
            importedChannels = impRepo.getChannels()
        )

        val json = gson.toJson(backup)
        check(json.contains("\"formatVersion\"") && json.contains("\"watchLater\"")) {
            "Backup JSON missing required literal keys"
        }
        return json
    }

    private fun parseBackup(json: String): SettingsBackup? {
        val obj = JsonParser.parseString(json).asJsonObject
        if (obj.has("formatVersion") || obj.has("favorites") || obj.has("app")) {
            return gson.fromJson(obj, SettingsBackup::class.java)
        }
        // Legacy reader for v38/v39 obfuscated-key backups (a=version, b=app, c=timestamp, ...)
        if (obj.has("b") && obj.get("b").isJsonPrimitive && obj.get("b").asString == "DaoTV") {
            return SettingsBackup(
                formatVersion = 1,
                version = obj.get("a")?.asInt ?: 1,
                app = obj.get("b")?.asString,
                exportTimestamp = obj.get("c")?.asLong ?: System.currentTimeMillis(),
                favorites = obj.get("d")?.let { gson.fromJson(it, object : TypeToken<List<FavoriteRecord>>() {}.type) } ?: emptyList(),
                hiddenChannels = obj.get("e")?.let { gson.fromJson(it, object : TypeToken<List<String>>() {}.type) } ?: emptyList(),
                sortMode = obj.get("f")?.asString ?: "DEFAULT",
                reminders = obj.get("g")?.let { gson.fromJson(it, object : TypeToken<List<ReminderItem>>() {}.type) } ?: emptyList(),
                searchHistory = obj.get("h")?.let { gson.fromJson(it, object : TypeToken<List<String>>() {}.type) } ?: emptyList(),
                subtitleStyles = obj.get("i")?.let { gson.fromJson(it, object : TypeToken<Map<String, String>>() {}.type) } ?: emptyMap(),
                bufferPreset = obj.get("j")?.asString ?: FallbackPreferences.BUFFER_PRESET_STANDARD,
                fallbackToggles = obj.get("k")?.let { gson.fromJson(it, object : TypeToken<Map<String, Boolean>>() {}.type) } ?: emptyMap(),
                watchLater = obj.get("l")?.let { gson.fromJson(it, object : TypeToken<List<WatchLaterRecord>>() {}.type) } ?: emptyList(),
                playbackPositions = obj.get("m")?.let { gson.fromJson(it, object : TypeToken<List<PlaybackPosition>>() {}.type) } ?: emptyList(),
                importedChannels = obj.get("n")?.let { gson.fromJson(it, object : TypeToken<List<ImportedChannel>>() {}.type) } ?: emptyList()
            )
        }
        return gson.fromJson(obj, SettingsBackup::class.java)
    }

    fun exportToUri(context: Context, uri: Uri): Boolean {
        return try {
            val json = exportToJson(context)
            val os = context.contentResolver.openOutputStream(uri) ?: return false
            os.use { stream: OutputStream ->
                stream.write(json.toByteArray(Charsets.UTF_8))
                stream.flush()
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun importFromJson(context: Context, json: String): Boolean {
        val favRepo = FavoritesRepository.getInstance(context)
        val chanRepo = ChannelPreferencesRepository.getInstance(context)
        val remRepo = ReminderRepository.getInstance(context)
        val searchRepo = SearchHistoryRepository.getInstance(context)
        val wlRepo = WatchLaterRepository.getInstance(context)
        val posRepo = PlaybackPositionRepository.getInstance(context)
        val impRepo = ImportedChannelRepository.getInstance(context)

        // Parse and validate before mutating any repository
        val backup = try {
            parseBackup(json) ?: return false
        } catch (e: Exception) {
            e.printStackTrace()
            return false
        }
        if (backup.app != null && backup.app != "DaoTV") return false

        val favorites = backup.favorites.orEmpty()
        val hiddenChannels = backup.hiddenChannels.orEmpty()
        val sortMode = backup.sortMode ?: "DEFAULT"
        val reminders = backup.reminders.orEmpty()
        val watchLater = backup.watchLater.orEmpty()
        val playbackPositions = backup.playbackPositions.orEmpty()
        val importedChannels = backup.importedChannels.orEmpty()
        val searchHistory = backup.searchHistory.orEmpty()
        val subtitleStyles = backup.subtitleStyles.orEmpty()
        val fallbackToggles = backup.fallbackToggles.orEmpty()
        val bufferPreset = backup.bufferPreset ?: FallbackPreferences.BUFFER_PRESET_STANDARD

        if (favorites.any { it == null || it.id.isBlank() || it.title.isBlank() }) return false
        if (reminders.any { it == null || it.id.isBlank() || it.channelId.isBlank() }) return false
        if (watchLater.any { it == null || it.id.isBlank() || it.title.isBlank() }) return false
        if (playbackPositions.any { it == null || it.id.isBlank() }) return false

        // Snapshot current state for transactional rollback
        val snapFavs = favRepo.getAllFavoriteRecords()
        val snapHidden = chanRepo.getHiddenChannelIds().toSet()
        val snapSort = chanRepo.getSortMode()
        val snapReminders = remRepo.getAllReminders()
        val snapWatchLater = wlRepo.getAllRecords()

        return try {
            // Restore favorites
            favorites.forEach { rec ->
                favRepo.addFavorite(
                    MediaItem(
                        code = rec.streamId,
                        rawId = rec.id,
                        title = rec.title,
                        cover = rec.posterUrl,
                        background = rec.backdropUrl,
                        streamUrl = rec.streamUrl,
                        explicitType = rec.type
                    )
                )
            }

            // Restore hidden channels & sort
            hiddenChannels.forEach { id ->
                chanRepo.setChannelHidden(id, true)
            }
            try {
                chanRepo.setSortMode(ChannelSortMode.valueOf(sortMode))
            } catch (_: Exception) {}

            // Restore reminders & re-arm future alarms
            val now = System.currentTimeMillis()
            reminders.forEach { rem ->
                remRepo.addReminder(rem)
                if (!rem.notified && rem.startEpochMs > now) {
                    ReminderNotificationManager.scheduleReminderAlarm(context, rem)
                }
            }

            // Restore Watch Later
            watchLater.forEach { rec ->
                wlRepo.add(
                    MediaItem(
                        code = rec.streamId,
                        rawId = rec.id,
                        title = rec.title,
                        cover = rec.posterUrl,
                        background = rec.backdropUrl,
                        streamUrl = rec.streamUrl,
                        explicitType = rec.type
                    ),
                    addedTimestamp = rec.addedTimestamp
                )
            }

            // Restore Playback Positions
            playbackPositions.forEach { pos ->
                posRepo.savePosition(
                    id = pos.id,
                    title = pos.title,
                    type = pos.type,
                    positionMs = pos.positionMs,
                    durationMs = pos.durationMs,
                    streamUrl = pos.streamUrl,
                    streamId = pos.streamId,
                    posterUrl = pos.posterUrl,
                    isLive = false,
                    season = pos.season,
                    episode = pos.episode
                )
            }

            // Restore Imported Channels
            if (importedChannels.isNotEmpty()) {
                impRepo.saveOrUpdatePlaylist(importedChannels, playlistTag = "Restored Backup")
            }

            // Restore search history
            searchHistory.reversed().forEach { q ->
                searchRepo.addSearch(q)
            }

            // Restore subtitle styles
            subtitleStyles["size"]?.let { SubtitleStylePreferences.setSize(context, it) }
            subtitleStyles["color"]?.let { SubtitleStylePreferences.setColor(context, it) }
            subtitleStyles["background"]?.let { SubtitleStylePreferences.setBackground(context, it) }

            // Restore toggles
            fallbackToggles["thai_subtitles"]?.let { FallbackPreferences.setThaiSubtitlesEnabled(context, it) }
            fallbackToggles["thai_voice"]?.let { FallbackPreferences.setThaiVoiceSearchEnabled(context, it) }
            fallbackToggles["aggressive_retry"]?.let { FallbackPreferences.setAggressiveRetryEnabled(context, it) }
            fallbackToggles["local_favorites"]?.let { FallbackPreferences.setLocalFavoritesCacheEnabled(context, it) }
            fallbackToggles["dvr_enabled"]?.let { FallbackPreferences.setDvrEnabled(context, it) }
            FallbackPreferences.setPlaybackBufferPreset(context, bufferPreset)

            true
        } catch (e: Exception) {
            e.printStackTrace()
            try {
                chanRepo.setSortMode(snapSort)
                chanRepo.getHiddenChannelIds().forEach { id ->
                    if (!snapHidden.contains(id)) chanRepo.setChannelHidden(id, false)
                }
                snapHidden.forEach { chanRepo.setChannelHidden(it, true) }
                snapFavs.forEach { rec ->
                    favRepo.addFavorite(
                        MediaItem(
                            code = rec.streamId,
                            rawId = rec.id,
                            title = rec.title,
                            cover = rec.posterUrl,
                            background = rec.backdropUrl,
                            streamUrl = rec.streamUrl,
                            explicitType = rec.type
                        )
                    )
                }
                snapReminders.forEach { remRepo.addReminder(it) }
                snapWatchLater.forEach { rec ->
                    wlRepo.add(
                        MediaItem(
                            code = rec.streamId,
                            rawId = rec.id,
                            title = rec.title,
                            cover = rec.posterUrl,
                            background = rec.backdropUrl,
                            streamUrl = rec.streamUrl,
                            explicitType = rec.type
                        ),
                        addedTimestamp = rec.addedTimestamp
                    )
                }
            } catch (_: Exception) {}
            false
        }
    }

    fun importFromUri(context: Context, uri: Uri): Boolean {
        return try {
            val json = context.contentResolver.openInputStream(uri)?.use { stream: InputStream ->
                stream.bufferedReader(Charsets.UTF_8).readText()
            } ?: return false
            importFromJson(context, json)
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
}
