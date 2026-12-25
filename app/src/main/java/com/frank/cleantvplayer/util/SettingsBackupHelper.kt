package com.frank.cleantvplayer.util

import android.content.Context
import android.net.Uri
import androidx.annotation.Keep
import com.frank.cleantvplayer.data.*
import com.frank.cleantvplayer.dvr.DvrScheduler
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.annotations.SerializedName
import com.google.gson.reflect.TypeToken
import java.io.InputStream
import java.io.OutputStream

@Keep
data class DvrBackupSettings(
    @SerializedName("maxConcurrentTuners") val maxConcurrentTuners: Int? = null,
    @SerializedName("compressionProfile") val compressionProfile: String? = null,
    @SerializedName("defaultPrePaddingMs") val defaultPrePaddingMs: Long? = null,
    @SerializedName("defaultPostPaddingMs") val defaultPostPaddingMs: Long? = null,
    @SerializedName("minFreeSpaceBytes") val minFreeSpaceBytes: Long? = null,
    @SerializedName("compressOnlyWhenIdle") val compressOnlyWhenIdle: Boolean? = null
)

@Keep
data class DvrBackupJob(
    @SerializedName(value = "recordingKey", alternate = ["a"]) val recordingKey: String? = null,
    @SerializedName(value = "title", alternate = ["b"]) val title: String? = null,
    @SerializedName(value = "streamUrl", alternate = ["c"]) val streamUrl: String? = null,
    @SerializedName(value = "streamId", alternate = ["d"]) val streamId: Int? = null,
    @SerializedName(value = "isLive", alternate = ["e"]) val isLive: Boolean? = null,
    @SerializedName(value = "startEpochMs", alternate = ["f"]) val startEpochMs: Long? = null,
    @SerializedName(value = "durationMs", alternate = ["g"]) val durationMs: Long? = null,
    @SerializedName(value = "id", alternate = ["h"]) val id: String? = null,
    @SerializedName(value = "channelId", alternate = ["i"]) val channelId: String? = null,
    @SerializedName(value = "channelName", alternate = ["j"]) val channelName: String? = null,
    @SerializedName(value = "mediaType", alternate = ["k"]) val mediaType: String? = null,
    @SerializedName(value = "prePaddingMs", alternate = ["l"]) val prePaddingMs: Long? = null,
    @SerializedName(value = "postPaddingMs", alternate = ["m"]) val postPaddingMs: Long? = null,
    @SerializedName(value = "recurrence", alternate = ["n"]) val recurrence: String? = null,
    @SerializedName(value = "daysOfWeek", alternate = ["o"]) val daysOfWeek: Set<Int>? = null,
    @SerializedName(value = "seriesRuleId", alternate = ["p"]) val seriesRuleId: String? = null,
    @SerializedName(value = "priority", alternate = ["q"]) val priority: Int? = null,
    @SerializedName(value = "keepPolicy", alternate = ["r"]) val keepPolicy: String? = null,
    @SerializedName(value = "keepCount", alternate = ["s"]) val keepCount: Int? = null,
    @SerializedName(value = "status", alternate = ["t"]) val status: String? = null,
    @SerializedName(value = "isExactAlarm", alternate = ["u"]) val isExactAlarm: Boolean? = null
)

@Keep
data class DvrBackupSeriesRule(
    @SerializedName(value = "ruleId", alternate = ["a"]) val ruleId: String? = null,
    @SerializedName(value = "queryTitle", alternate = ["b"]) val queryTitle: String? = null,
    @SerializedName(value = "channelId", alternate = ["c"]) val channelId: String? = null,
    @SerializedName(value = "channelName", alternate = ["d"]) val channelName: String? = null,
    @SerializedName(value = "streamId", alternate = ["e"]) val streamId: Int? = null,
    @SerializedName(value = "streamUrl", alternate = ["f"]) val streamUrl: String? = null,
    @SerializedName(value = "prePaddingMs", alternate = ["g"]) val prePaddingMs: Long? = null,
    @SerializedName(value = "postPaddingMs", alternate = ["h"]) val postPaddingMs: Long? = null,
    @SerializedName(value = "priority", alternate = ["i"]) val priority: Int? = null,
    @SerializedName(value = "keepPolicy", alternate = ["j"]) val keepPolicy: String? = null,
    @SerializedName(value = "keepCount", alternate = ["k"]) val keepCount: Int? = null,
    @SerializedName(value = "enabled", alternate = ["l"]) val enabled: Boolean? = null
)

@Keep
data class SettingsBackup(
    @SerializedName("formatVersion") val formatVersion: Int = 2,
    @SerializedName("version") val version: Int = 2,
    @SerializedName("app") val app: String? = "DaoTV",
    @SerializedName("exportTimestamp") val exportTimestamp: Long = System.currentTimeMillis(),
    @SerializedName("favorites") val favorites: List<FavoriteRecord>? = emptyList(),
    @SerializedName("hiddenChannels") val hiddenChannels: List<String>? = emptyList(),
    @SerializedName("sortMode") val sortMode: String? = null,
    @SerializedName("reminders") val reminders: List<ReminderItem>? = emptyList(),
    @SerializedName("searchHistory") val searchHistory: List<String>? = emptyList(),
    @SerializedName("subtitleStyles") val subtitleStyles: Map<String, String>? = emptyMap(),
    @SerializedName("bufferPreset") val bufferPreset: String? = null,
    @SerializedName("fallbackToggles") val fallbackToggles: Map<String, Boolean>? = emptyMap(),
    @SerializedName("watchLater") val watchLater: List<WatchLaterRecord>? = emptyList(),
    @SerializedName("dismissedPortalWatchlist") val dismissedPortalWatchlist: List<String>? = null,
    @SerializedName("playbackPositions") val playbackPositions: List<PlaybackPosition>? = emptyList(),
    @SerializedName("importedChannels") val importedChannels: List<ImportedChannel>? = emptyList(),
    @SerializedName("dvrSettings") val dvrSettings: DvrBackupSettings? = null,
    @SerializedName("autoplayPrefs") val autoplayPrefs: Map<String, Boolean>? = null,
    @SerializedName("playerAspectMode") val playerAspectMode: Int? = null,
    @SerializedName("liveTimeshiftBuffer") val liveTimeshiftBuffer: Boolean? = null,
    @SerializedName("phoneLeavePlayerAction") val phoneLeavePlayerAction: String? = null,
    @SerializedName("dvrScheduledJobs") val dvrScheduledJobs: List<DvrBackupJob>? = null,
    @SerializedName("dvrSeriesRules") val dvrSeriesRules: List<DvrBackupSeriesRule>? = null,
    @SerializedName("skippedUpdateVersionCode") val skippedUpdateVersionCode: Int? = null,
    @SerializedName("lastUpdateCheckMs") val lastUpdateCheckMs: Long? = null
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
            "dvr_enabled" to FallbackPreferences.isDvrEnabled(context),
            "auto_update_check" to FallbackPreferences.isAutoUpdateCheckEnabled(context)
        )

        val dvrSettings = DvrBackupSettings(
            maxConcurrentTuners = DvrScheduler.getMaxConcurrentTuners(context),
            compressionProfile = DvrScheduler.getCompressionProfile(context).name,
            defaultPrePaddingMs = DvrScheduler.getDefaultPrePaddingMs(context),
            defaultPostPaddingMs = DvrScheduler.getDefaultPostPaddingMs(context),
            minFreeSpaceBytes = DvrScheduler.getMinFreeSpaceBytes(context),
            compressOnlyWhenIdle = DvrScheduler.isCompressOnlyWhenIdle(context)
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
            dismissedPortalWatchlist = wlRepo.getDismissedPortalWatchlistIds().toList(),
            playbackPositions = posRepo.getAllContinueWatching(),
            importedChannels = impRepo.getChannels(),
            dvrSettings = dvrSettings,
            autoplayPrefs = AutoplayPreferences.getAllSeriesPreferences(context),
            playerAspectMode = FallbackPreferences.getPlayerAspectMode(context),
            liveTimeshiftBuffer = FallbackPreferences.isLiveTimeshiftBufferEnabled(context),
            phoneLeavePlayerAction = FallbackPreferences.getPhoneLeavePlayerAction(context),
            dvrScheduledJobs = DvrScheduler.getScheduledJobs(context)
                .filter { it.status == DvrScheduler.JobStatus.SCHEDULED }
                .map { it.toBackupDto() },
            dvrSeriesRules = DvrScheduler.getSeriesRules(context)
                .map { it.toBackupDto() },
            skippedUpdateVersionCode = FallbackPreferences.getSkippedUpdateVersionCode(context),
            lastUpdateCheckMs = FallbackPreferences.getLastUpdateCheckMs(context)
        )

        val json = gson.toJson(backup)
        check(json.contains("\"formatVersion\"") && json.contains("\"watchLater\"")) {
            "Backup JSON missing required literal keys"
        }
        return json
    }

    private fun parseBackup(json: String): SettingsBackup? {
        val obj = JsonParser.parseString(json).asJsonObject
        val hasCanonicalKeys = obj.has("formatVersion") ||
            obj.has("favorites") ||
            obj.has("app") ||
            obj.has("watchLater") ||
            obj.has("reminders") ||
            obj.has("sortMode") ||
            obj.has("bufferPreset") ||
            obj.has("dvrSettings") ||
            obj.has("dvrScheduledJobs") ||
            obj.has("dvrSeriesRules")
        if (hasCanonicalKeys) {
            return gson.fromJson(obj, SettingsBackup::class.java)
        }
        // Legacy reader for v40 obfuscated-key backups (a=formatVersion, b=version, c="DaoTV", ...)
        if (obj.has("c") && obj.get("c").isJsonPrimitive && obj.get("c").asString == "DaoTV") {
            return SettingsBackup(
                formatVersion = obj.get("a")?.asInt ?: 2,
                version = obj.get("b")?.asInt ?: 2,
                app = obj.get("c")?.asString,
                exportTimestamp = obj.get("d")?.asLong ?: System.currentTimeMillis(),
                favorites = obj.get("e")?.let { gson.fromJson(it, object : TypeToken<List<FavoriteRecord>>() {}.type) } ?: emptyList(),
                hiddenChannels = obj.get("f")?.let { gson.fromJson(it, object : TypeToken<List<String>>() {}.type) } ?: emptyList(),
                sortMode = obj.get("g")?.asString ?: "DEFAULT",
                reminders = obj.get("h")?.let { gson.fromJson(it, object : TypeToken<List<ReminderItem>>() {}.type) } ?: emptyList(),
                searchHistory = obj.get("i")?.let { gson.fromJson(it, object : TypeToken<List<String>>() {}.type) } ?: emptyList(),
                subtitleStyles = obj.get("j")?.let { gson.fromJson(it, object : TypeToken<Map<String, String>>() {}.type) } ?: emptyMap(),
                bufferPreset = obj.get("k")?.asString ?: FallbackPreferences.BUFFER_PRESET_STANDARD,
                fallbackToggles = obj.get("l")?.let { gson.fromJson(it, object : TypeToken<Map<String, Boolean>>() {}.type) } ?: emptyMap(),
                watchLater = obj.get("m")?.let { gson.fromJson(it, object : TypeToken<List<WatchLaterRecord>>() {}.type) } ?: emptyList(),
                dismissedPortalWatchlist = obj.get("n")?.let { gson.fromJson(it, object : TypeToken<List<String>>() {}.type) },
                playbackPositions = obj.get("o")?.let { gson.fromJson(it, object : TypeToken<List<PlaybackPosition>>() {}.type) } ?: emptyList(),
                importedChannels = obj.get("p")?.let { gson.fromJson(it, object : TypeToken<List<ImportedChannel>>() {}.type) } ?: emptyList()
            )
        }
        // Legacy reader for v38/v39 obfuscated-key backups (a=version, b="DaoTV", c=timestamp, ...)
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
                dismissedPortalWatchlist = null,
                playbackPositions = obj.get("m")?.let { gson.fromJson(it, object : TypeToken<List<PlaybackPosition>>() {}.type) } ?: emptyList(),
                importedChannels = obj.get("n")?.let { gson.fromJson(it, object : TypeToken<List<ImportedChannel>>() {}.type) } ?: emptyList()
            )
        }
        runCatching {
            android.util.Log.w("DaoTV_Backup", "Unrecognized backup format (missing canonical and legacy DaoTV keys)")
        }
        return null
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

    fun importFromJson(context: Context, json: String): Boolean =
        importFromJson(context, json, onBeforeCommitHook = null)

    internal fun importFromJson(
        context: Context,
        json: String,
        onBeforeCommitHook: (() -> Unit)?
    ): Boolean {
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
        val hasAnyData = !backup.favorites.isNullOrEmpty() ||
            !backup.hiddenChannels.isNullOrEmpty() ||
            !backup.reminders.isNullOrEmpty() ||
            !backup.watchLater.isNullOrEmpty() ||
            !backup.dismissedPortalWatchlist.isNullOrEmpty() ||
            !backup.playbackPositions.isNullOrEmpty() ||
            !backup.importedChannels.isNullOrEmpty() ||
            !backup.searchHistory.isNullOrEmpty() ||
            !backup.subtitleStyles.isNullOrEmpty() ||
            !backup.fallbackToggles.isNullOrEmpty() ||
            backup.sortMode != null ||
            backup.bufferPreset != null ||
            backup.dvrSettings != null ||
            !backup.autoplayPrefs.isNullOrEmpty() ||
            backup.playerAspectMode != null ||
            backup.liveTimeshiftBuffer != null ||
            backup.phoneLeavePlayerAction != null ||
            !backup.dvrScheduledJobs.isNullOrEmpty() ||
            !backup.dvrSeriesRules.isNullOrEmpty()
        if (!hasAnyData) {
            runCatching { android.util.Log.w("DaoTV_Backup", "Rejecting empty/all-default backup payload") }
            return false
        }

        val favorites = backup.favorites.orEmpty()
        val hiddenChannels = backup.hiddenChannels.orEmpty().filter { !it.isNullOrBlank() }
        val sortMode = backup.sortMode ?: "DEFAULT"
        val reminders = backup.reminders.orEmpty()
        val watchLater = backup.watchLater.orEmpty()
        val playbackPositions = backup.playbackPositions.orEmpty()
        val importedChannels = backup.importedChannels.orEmpty().filter { it != null && !it.id.isNullOrBlank() }
        val searchHistory = backup.searchHistory.orEmpty().filter { !it.isNullOrBlank() }
        val subtitleStyles = backup.subtitleStyles.orEmpty()
        val fallbackToggles = backup.fallbackToggles.orEmpty()
        val bufferPreset = backup.bufferPreset ?: FallbackPreferences.BUFFER_PRESET_STANDARD

        if (favorites.any { it == null || it.id.isNullOrBlank() || it.title.isNullOrBlank() }) return false
        if (reminders.any { it == null || it.id.isNullOrBlank() || it.channelId.isNullOrBlank() }) return false
        if (watchLater.any { it == null || it.id.isNullOrBlank() || it.title.isNullOrBlank() }) return false
        if (playbackPositions.any { it == null || it.id.isNullOrBlank() }) return false

        // Snapshot current state for transactional rollback
        val snapFavs = favRepo.getAllFavoriteRecords()
        val snapHidden = chanRepo.getHiddenChannelIds().toSet()
        val snapSort = chanRepo.getSortMode()
        val snapReminders = remRepo.getAllReminders()
        val snapWatchLater = wlRepo.getAllRecords()
        val snapDismissedPortal = wlRepo.getDismissedPortalWatchlistIds()
        val snapSubSize = SubtitleStylePreferences.getSize(context)
        val snapSubColor = SubtitleStylePreferences.getColor(context)
        val snapSubBg = SubtitleStylePreferences.getBackground(context)
        val snapThaiSub = FallbackPreferences.isThaiSubtitlesEnabled(context)
        val snapThaiVoice = FallbackPreferences.isThaiVoiceSearchEnabled(context)
        val snapAggressiveRetry = FallbackPreferences.isAggressiveRetryEnabled(context)
        val snapLocalFavs = FallbackPreferences.isLocalFavoritesCacheEnabled(context)
        val snapDvrEnabled = FallbackPreferences.isDvrEnabled(context)
        val snapAutoUpdateCheck = FallbackPreferences.isAutoUpdateCheckEnabled(context)
        val snapSkippedUpdateVc = FallbackPreferences.getSkippedUpdateVersionCode(context)
        val snapLastUpdateCheckMs = FallbackPreferences.getLastUpdateCheckMs(context)
        val snapBufferPreset = FallbackPreferences.getPlaybackBufferPreset(context)
        val snapAspectMode = FallbackPreferences.getPlayerAspectMode(context)
        val snapTimeshift = FallbackPreferences.isLiveTimeshiftBufferEnabled(context)
        val snapLeaveAction = FallbackPreferences.getPhoneLeavePlayerAction(context)
        val snapDvrTuners = DvrScheduler.getMaxConcurrentTuners(context)
        val snapDvrProfile = DvrScheduler.getCompressionProfile(context)
        val snapDvrPrePad = DvrScheduler.getDefaultPrePaddingMs(context)
        val snapDvrPostPad = DvrScheduler.getDefaultPostPaddingMs(context)
        val snapDvrMinFree = DvrScheduler.getMinFreeSpaceBytes(context)
        val snapDvrIdleOnly = DvrScheduler.isCompressOnlyWhenIdle(context)
        val snapAutoplayPrefs = AutoplayPreferences.getAllSeriesPreferences(context)
        val snapDvrJobs = DvrScheduler.getScheduledJobs(context)
        val snapDvrSeriesRules = DvrScheduler.getSeriesRules(context)
        val snapPositions = posRepo.getAllPositionsSnapshot()
        val snapImportedChannels = impRepo.getChannels()
        val snapImportedSourceUrl = impRepo.getSourceUrl()
        val snapSearchHistory = searchRepo.getRecentSearches()
        val applyScheduledKeys = linkedSetOf<String>()
        val applyReminderIds = linkedSetOf<String>()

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
                    applyReminderIds.add(rem.id)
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
            backup.dismissedPortalWatchlist?.let { rawList ->
                val cleaned = rawList.filter { it.isNotBlank() }
                wlRepo.clearDismissedPortalWatchlist()
                if (cleaned.isNotEmpty()) {
                    wlRepo.dismissPortalWatchlistItems(cleaned)
                }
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
            fallbackToggles["auto_update_check"]?.let { FallbackPreferences.setAutoUpdateCheckEnabled(context, it) }
            FallbackPreferences.setPlaybackBufferPreset(context, bufferPreset)

            // Restore playback & autoplay preferences (optional for backward compatibility)
            backup.playerAspectMode?.let { FallbackPreferences.setPlayerAspectMode(context, it) }
            backup.liveTimeshiftBuffer?.let { FallbackPreferences.setLiveTimeshiftBufferEnabled(context, it) }
            FallbackPreferences.setPhoneLeavePlayerAction(
                context,
                FallbackPreferences.normalizeLeavePlayerAction(backup.phoneLeavePlayerAction)
            )
            backup.skippedUpdateVersionCode?.let { FallbackPreferences.setSkippedUpdateVersionCode(context, it) }
            backup.lastUpdateCheckMs?.let { FallbackPreferences.setLastUpdateCheckMs(context, it) }
            backup.autoplayPrefs?.let { AutoplayPreferences.restoreAllSeriesPreferences(context, it) }

            // Restore DVR settings (optional for backward compatibility)
            backup.dvrSettings?.let { dvr ->
                dvr.maxConcurrentTuners?.let { DvrScheduler.setMaxConcurrentTuners(context, it) }
                dvr.compressionProfile?.let { rawProfile ->
                    runCatching { DvrScheduler.CompressionProfile.valueOf(rawProfile) }
                        .getOrNull()
                        ?.let { DvrScheduler.setCompressionProfile(context, it) }
                }
                dvr.defaultPrePaddingMs?.let { DvrScheduler.setDefaultPrePaddingMs(context, it) }
                dvr.defaultPostPaddingMs?.let { DvrScheduler.setDefaultPostPaddingMs(context, it) }
                dvr.minFreeSpaceBytes?.let { DvrScheduler.setMinFreeSpaceBytes(context, it) }
                dvr.compressOnlyWhenIdle?.let { DvrScheduler.setCompressOnlyWhenIdle(context, it) }
            }

            // Restore active DVR timers & series passes without duplicating existing schedules
            val rawRules = backup.dvrSeriesRules.orEmpty()
            var restoredRulesCount = 0
            rawRules.forEach { dto ->
                dto.toDomainRule()?.let { rule ->
                    DvrScheduler.saveSeriesRule(context, rule)
                    restoredRulesCount++
                }
            }
            if (rawRules.isNotEmpty() && restoredRulesCount == 0) {
                runCatching {
                    android.util.Log.w("DaoTV_Backup", "Backup contained ${rawRules.size} DVR series rules but none were valid")
                }
            }

            val rawJobs = backup.dvrScheduledJobs.orEmpty()
            var restoredJobsCount = 0
            rawJobs.forEach { dto ->
                dto.toDomainJob()?.let { job ->
                    applyScheduledKeys.add(job.recordingKey)
                    DvrScheduler.restoreScheduledJobFromBackup(context, job)
                    restoredJobsCount++
                }
            }
            if (rawJobs.isNotEmpty() && restoredJobsCount == 0) {
                runCatching {
                    android.util.Log.w("DaoTV_Backup", "Backup contained ${rawJobs.size} DVR scheduled jobs but none were valid")
                }
            }

            onBeforeCommitHook?.invoke()

            true
        } catch (e: Exception) {
            e.printStackTrace()
            try {
                chanRepo.setSortMode(snapSort)
                chanRepo.getHiddenChannelIds().forEach { id ->
                    if (!snapHidden.contains(id)) chanRepo.setChannelHidden(id, false)
                }
                snapHidden.forEach { chanRepo.setChannelHidden(it, true) }
                runCatching { favRepo.replaceAllFavorites(snapFavs) }
                runCatching {
                    applyReminderIds.forEach { id ->
                        runCatching { ReminderNotificationManager.cancelReminderAlarm(context, id) }
                    }
                    remRepo.replaceAllReminders(snapReminders)
                    val nowRollback = System.currentTimeMillis()
                    snapReminders.forEach { rem ->
                        if (!rem.notified && rem.startEpochMs > nowRollback) {
                            runCatching { ReminderNotificationManager.scheduleReminderAlarm(context, rem) }
                        }
                    }
                }
                runCatching { wlRepo.replaceAllRecords(snapWatchLater) }
                runCatching {
                    wlRepo.clearDismissedPortalWatchlist()
                    if (snapDismissedPortal.isNotEmpty()) {
                        wlRepo.dismissPortalWatchlistItems(snapDismissedPortal)
                    }
                }
                runCatching { posRepo.replaceAllPositions(snapPositions) }
                runCatching { impRepo.saveChannels(snapImportedChannels, snapImportedSourceUrl) }
                runCatching { searchRepo.replaceAllSearches(snapSearchHistory) }
                SubtitleStylePreferences.setSize(context, snapSubSize)
                SubtitleStylePreferences.setColor(context, snapSubColor)
                SubtitleStylePreferences.setBackground(context, snapSubBg)
                FallbackPreferences.setThaiSubtitlesEnabled(context, snapThaiSub)
                FallbackPreferences.setThaiVoiceSearchEnabled(context, snapThaiVoice)
                FallbackPreferences.setAggressiveRetryEnabled(context, snapAggressiveRetry)
                FallbackPreferences.setLocalFavoritesCacheEnabled(context, snapLocalFavs)
                FallbackPreferences.setDvrEnabled(context, snapDvrEnabled)
                FallbackPreferences.setAutoUpdateCheckEnabled(context, snapAutoUpdateCheck)
                FallbackPreferences.setSkippedUpdateVersionCode(context, snapSkippedUpdateVc)
                FallbackPreferences.setLastUpdateCheckMs(context, snapLastUpdateCheckMs)
                FallbackPreferences.setPlaybackBufferPreset(context, snapBufferPreset)
                FallbackPreferences.setPlayerAspectMode(context, snapAspectMode)
                FallbackPreferences.setLiveTimeshiftBufferEnabled(context, snapTimeshift)
                FallbackPreferences.setPhoneLeavePlayerAction(context, snapLeaveAction)
                DvrScheduler.setMaxConcurrentTuners(context, snapDvrTuners)
                DvrScheduler.setCompressionProfile(context, snapDvrProfile)
                DvrScheduler.setDefaultPrePaddingMs(context, snapDvrPrePad)
                DvrScheduler.setDefaultPostPaddingMs(context, snapDvrPostPad)
                DvrScheduler.setMinFreeSpaceBytes(context, snapDvrMinFree)
                DvrScheduler.setCompressOnlyWhenIdle(context, snapDvrIdleOnly)
                AutoplayPreferences.restoreAllSeriesPreferences(context, snapAutoplayPrefs)
                applyScheduledKeys.forEach { key ->
                    runCatching { DvrScheduler.cancelAlarmOnly(context, key) }
                        .onFailure { err ->
                            runCatching { android.util.Log.w("DaoTV_Backup", "Rollback cancelAlarmOnly failed for $key", err) }
                        }
                }
                runCatching { DvrScheduler.replaceAllScheduledJobs(context, snapDvrJobs) }
                    .onFailure { err ->
                        runCatching { android.util.Log.w("DaoTV_Backup", "Rollback replaceAllScheduledJobs failed", err) }
                    }
                runCatching { DvrScheduler.replaceAllSeriesRules(context, snapDvrSeriesRules) }
                    .onFailure { err ->
                        runCatching { android.util.Log.w("DaoTV_Backup", "Rollback replaceAllSeriesRules failed", err) }
                    }
                runCatching { DvrScheduler.rescheduleFutureScheduledJobs(context, snapDvrJobs) }
                    .onFailure { err ->
                        runCatching { android.util.Log.w("DaoTV_Backup", "Rollback rescheduleFutureScheduledJobs failed", err) }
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

    internal fun DvrScheduler.ScheduledDvrJob.toBackupDto(): DvrBackupJob = DvrBackupJob(
        recordingKey = recordingKey,
        id = id,
        title = title,
        streamUrl = streamUrl,
        streamId = streamId,
        isLive = isLive,
        startEpochMs = startEpochMs,
        durationMs = durationMs,
        channelId = channelId,
        channelName = channelName,
        mediaType = mediaType,
        prePaddingMs = prePaddingMs,
        postPaddingMs = postPaddingMs,
        recurrence = recurrence.name,
        daysOfWeek = daysOfWeek,
        seriesRuleId = seriesRuleId,
        priority = priority,
        keepPolicy = keepPolicy.name,
        keepCount = keepCount,
        status = status.name,
        isExactAlarm = isExactAlarm
    )

    internal fun DvrBackupJob.toDomainJob(): DvrScheduler.ScheduledDvrJob? {
        val key = recordingKey?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val jobTitle = title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val live = isLive ?: false
        val resolvedRecurrence = recurrence?.let {
            runCatching { DvrScheduler.Recurrence.valueOf(it) }.getOrNull()
        } ?: DvrScheduler.Recurrence.ONCE
        val resolvedKeepPolicy = keepPolicy?.let {
            runCatching { DvrScheduler.KeepPolicy.valueOf(it) }.getOrNull()
        } ?: DvrScheduler.KeepPolicy.UNTIL_DELETED
        val resolvedStatus = status?.let {
            runCatching { DvrScheduler.JobStatus.valueOf(it) }.getOrNull()
        } ?: DvrScheduler.JobStatus.SCHEDULED
        return DvrScheduler.ScheduledDvrJob(
            recordingKey = key,
            title = jobTitle,
            streamUrl = streamUrl,
            streamId = streamId ?: -1,
            isLive = live,
            startEpochMs = (startEpochMs ?: 0L).coerceAtLeast(0L),
            durationMs = (durationMs ?: 3_600_000L).coerceAtLeast(60_000L),
            id = id?.takeIf { it.isNotBlank() } ?: key,
            channelId = channelId,
            channelName = channelName,
            mediaType = mediaType?.takeIf { it.isNotBlank() } ?: if (live) "LIVE" else "MOVIE",
            prePaddingMs = (prePaddingMs ?: 0L).coerceAtLeast(0L),
            postPaddingMs = (postPaddingMs ?: 0L).coerceAtLeast(0L),
            recurrence = resolvedRecurrence,
            daysOfWeek = daysOfWeek ?: emptySet(),
            seriesRuleId = seriesRuleId,
            priority = (priority ?: 5).coerceIn(1, 10),
            keepPolicy = resolvedKeepPolicy,
            keepCount = (keepCount ?: 5).coerceIn(1, 100),
            status = resolvedStatus,
            isExactAlarm = isExactAlarm ?: true
        )
    }

    internal fun DvrScheduler.SeriesPassRule.toBackupDto(): DvrBackupSeriesRule = DvrBackupSeriesRule(
        ruleId = ruleId,
        queryTitle = queryTitle,
        channelId = channelId,
        channelName = channelName,
        streamId = streamId,
        streamUrl = streamUrl,
        prePaddingMs = prePaddingMs,
        postPaddingMs = postPaddingMs,
        priority = priority,
        keepPolicy = keepPolicy.name,
        keepCount = keepCount,
        enabled = enabled
    )

    internal fun DvrBackupSeriesRule.toDomainRule(): DvrScheduler.SeriesPassRule? {
        val id = ruleId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val qTitle = queryTitle?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val resolvedKeepPolicy = keepPolicy?.let {
            runCatching { DvrScheduler.KeepPolicy.valueOf(it) }.getOrNull()
        } ?: DvrScheduler.KeepPolicy.KEEP_LAST_N
        return DvrScheduler.SeriesPassRule(
            ruleId = id,
            queryTitle = qTitle,
            channelId = channelId,
            channelName = channelName,
            streamId = streamId,
            streamUrl = streamUrl,
            prePaddingMs = (prePaddingMs ?: DvrScheduler.PRE_PADDING_MS).coerceAtLeast(0L),
            postPaddingMs = (postPaddingMs ?: DvrScheduler.POST_PADDING_MS).coerceAtLeast(0L),
            priority = (priority ?: 5).coerceIn(1, 10),
            keepPolicy = resolvedKeepPolicy,
            keepCount = (keepCount ?: 5).coerceIn(1, 100),
            enabled = enabled ?: true
        )
    }
}
