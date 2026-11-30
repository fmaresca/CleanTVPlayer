package com.frank.cleantvplayer.util

import android.content.Context
import android.net.Uri
import com.frank.cleantvplayer.data.*
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.InputStream
import java.io.OutputStream

data class SettingsBackup(
    val version: Int = 1,
    val app: String = "DaoTV",
    val exportTimestamp: Long = System.currentTimeMillis(),
    val favorites: List<FavoriteRecord> = emptyList(),
    val hiddenChannels: List<String> = emptyList(),
    val sortMode: String = "DEFAULT",
    val reminders: List<ReminderItem> = emptyList(),
    val searchHistory: List<String> = emptyList(),
    val subtitleStyles: Map<String, String> = emptyMap(),
    val bufferPreset: String = "Standard",
    val fallbackToggles: Map<String, Boolean> = emptyMap()
)

object SettingsBackupHelper {
    private val gson = Gson()

    fun exportToJson(context: Context): String {
        val favRepo = FavoritesRepository.getInstance(context)
        val chanRepo = ChannelPreferencesRepository.getInstance(context)
        val remRepo = ReminderRepository.getInstance(context)
        val searchRepo = SearchHistoryRepository.getInstance(context)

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
            fallbackToggles = toggles
        )

        return gson.toJson(backup)
    }

    fun exportToUri(context: Context, uri: Uri): Boolean {
        return try {
            val json = exportToJson(context)
            context.contentResolver.openOutputStream(uri)?.use { os: OutputStream ->
                os.write(json.toByteArray(Charsets.UTF_8))
                os.flush()
            }
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    fun importFromJson(context: Context, json: String): Boolean {
        return try {
            val backup = gson.fromJson(json, SettingsBackup::class.java) ?: return false
            val favRepo = FavoritesRepository.getInstance(context)
            val chanRepo = ChannelPreferencesRepository.getInstance(context)
            val remRepo = ReminderRepository.getInstance(context)
            val searchRepo = SearchHistoryRepository.getInstance(context)

            // Restore favorites
            backup.favorites.forEach { rec ->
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
            backup.hiddenChannels.forEach { id ->
                chanRepo.setChannelHidden(id, true)
            }
            try {
                chanRepo.setSortMode(ChannelSortMode.valueOf(backup.sortMode))
            } catch (_: Exception) {}

            // Restore reminders
            backup.reminders.forEach { rem ->
                remRepo.addReminder(rem)
            }

            // Restore search history
            backup.searchHistory.reversed().forEach { q ->
                searchRepo.addSearch(q)
            }

            // Restore subtitle styles
            backup.subtitleStyles["size"]?.let { SubtitleStylePreferences.setSize(context, it) }
            backup.subtitleStyles["color"]?.let { SubtitleStylePreferences.setColor(context, it) }
            backup.subtitleStyles["background"]?.let { SubtitleStylePreferences.setBackground(context, it) }

            // Restore toggles
            backup.fallbackToggles["thai_subtitles"]?.let { FallbackPreferences.setThaiSubtitlesEnabled(context, it) }
            backup.fallbackToggles["thai_voice"]?.let { FallbackPreferences.setThaiVoiceSearchEnabled(context, it) }
            backup.fallbackToggles["aggressive_retry"]?.let { FallbackPreferences.setAggressiveRetryEnabled(context, it) }
            backup.fallbackToggles["local_favorites"]?.let { FallbackPreferences.setLocalFavoritesCacheEnabled(context, it) }
            backup.fallbackToggles["dvr_enabled"]?.let { FallbackPreferences.setDvrEnabled(context, it) }
            FallbackPreferences.setPlaybackBufferPreset(context, backup.bufferPreset)

            true
        } catch (e: Exception) {
            e.printStackTrace()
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
