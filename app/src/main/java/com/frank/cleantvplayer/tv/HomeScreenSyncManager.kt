package com.frank.cleantvplayer.tv

import android.content.Context
import android.os.Build
import android.util.Log
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.util.DeviceModeManager
import com.frank.cleantvplayer.util.FallbackPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object HomeScreenSyncManager {
    private const val TAG = "DaoTV_HomeSyncManager"
    private const val PREFS_NAME = "daotv_home_sync_diagnostics"

    private val scope = CoroutineScope(Dispatchers.IO)
    private val mutex = Mutex()

    fun getDiagnostics(context: Context): HomeScreenDiagnostics {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return HomeScreenDiagnostics(
            enabled = FallbackPreferences.isHomeScreenChannelsEnabled(context),
            publishedChannels = prefs.getInt("published_channels", 0),
            publishedPrograms = prefs.getInt("published_programs", 0),
            lastSyncTimestamp = prefs.getLong("last_sync_timestamp", 0L),
            lastSyncResult = prefs.getString("last_sync_result", "Never synced") ?: "Never synced"
        )
    }

    private fun saveDiagnostics(context: Context, channels: Int, programs: Int, result: String) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putInt("published_channels", channels)
            .putInt("published_programs", programs)
            .putLong("last_sync_timestamp", System.currentTimeMillis())
            .putString("last_sync_result", result)
            .apply()
    }

    fun triggerSync(context: Context, reason: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!DeviceModeManager.isTv(context)) return
        if (!FallbackPreferences.isHomeScreenChannelsEnabled(context)) {
            HomeScreenChannelPublisher.deleteAllPublishedChannels(context)
            saveDiagnostics(context, 0, 0, "Disabled in Fallbacks")
            return
        }

        scope.launch {
            mutex.withLock {
                try {
                    val authRepo = AuthRepository(context)
                    val token = authRepo.token
                    if (token.isBlank()) {
                        saveDiagnostics(context, 0, 0, "Failed: Not logged in")
                        return@withLock
                    }

                    val client = MediaApiClient.getInstance(context)
                    val liveChannels = client.getLiveChannels(token)
                    if (liveChannels.isEmpty()) {
                        saveDiagnostics(context, 0, 0, "Failed: No live channels returned from provider")
                        return@withLock
                    }

                    // 1. Publish Channels
                    val (channelCount, streamToRowMap) = HomeScreenChannelPublisher.publishChannels(context, liveChannels)

                    // 2. Fetch EPG v3 and Sync Programs
                    var totalPrograms = 0
                    if (streamToRowMap.isNotEmpty()) {
                        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                        val todayStr = sdf.format(Date())
                        val tomorrowStr = sdf.format(Date(System.currentTimeMillis() + 86400000L))

                        val epgToday = client.getEpgV3(token, todayStr)
                        val epgTomorrow = client.getEpgV3(token, tomorrowStr)

                        // Index programs by streamId
                        val schedulesByStream = mutableMapOf<Int, MutableList<com.frank.cleantvplayer.data.Schedule>>()
                        for (ch in (epgToday + epgTomorrow)) {
                            if (ch.schedules.isNotEmpty()) {
                                schedulesByStream.getOrPut(ch.streamId) { mutableListOf() }.addAll(ch.schedules)
                            }
                        }

                        // Also check channels' own schedules
                        for (ch in liveChannels) {
                            if (ch.schedules.isNotEmpty()) {
                                schedulesByStream.getOrPut(ch.streamId) { mutableListOf() }.addAll(ch.schedules)
                            }
                        }

                        for ((streamId, rowId) in streamToRowMap) {
                            val channelName = liveChannels.find { it.streamId == streamId }?.name ?: "Channel"
                            val schedules = schedulesByStream[streamId] ?: emptyList()
                            if (schedules.isNotEmpty()) {
                                val progs = HomeScreenProgramSync.syncProgramsForChannel(
                                    context,
                                    rowId,
                                    streamId,
                                    channelName,
                                    schedules
                                )
                                totalPrograms += progs
                            }
                        }
                    }

                    saveDiagnostics(context, channelCount, totalPrograms, "OK ($reason)")
                    Log.i(TAG, "Home-screen sync completed: $channelCount channels, $totalPrograms programs ($reason)")
                } catch (e: Exception) {
                    Log.e(TAG, "Home-screen sync error ($reason): ${e.message}", e)
                    saveDiagnostics(context, 0, 0, "Failed: ${e.message}")
                }
            }
        }
    }
}

data class HomeScreenDiagnostics(
    val enabled: Boolean,
    val publishedChannels: Int,
    val publishedPrograms: Int,
    val lastSyncTimestamp: Long,
    val lastSyncResult: String
)
