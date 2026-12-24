package com.frank.cleantvplayer.tv

import android.content.Context
import android.os.Build
import android.util.Log
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.util.DeviceModeManager
import com.frank.cleantvplayer.util.FallbackPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

object HomeScreenSyncManager {
    private const val TAG = "DaoTV_HomeSyncManager"
    private const val PREFS_NAME = "daotv_home_sync_diagnostics"
    private const val KEY_HMAC_VERSION = "pref_homescreen_hmac_version"
    const val CURRENT_HMAC_VERSION = 2

    enum class SyncResult {
        SUCCESS,
        TRANSIENT_FAILURE,
        PERMANENT_FAILURE
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val isSyncRunning = AtomicBoolean(false)
    private val dirtyResyncRequested = AtomicBoolean(false)
    @Volatile
    private var latestReason: String = "manual"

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

    fun isSyncApplicable(context: Context): Boolean {
        return isHomeScreenSyncApplicable(
            isTv = DeviceModeManager.isTv(context),
            sdkInt = Build.VERSION.SDK_INT,
            publishingEnabled = FallbackPreferences.isHomeScreenChannelsEnabled(context),
            isLoggedIn = AuthRepository(context).isLoggedIn()
        )
    }

    internal fun isHomeScreenSyncApplicable(
        isTv: Boolean,
        sdkInt: Int,
        publishingEnabled: Boolean,
        isLoggedIn: Boolean
    ): Boolean {
        return isTv && sdkInt >= Build.VERSION_CODES.O && publishingEnabled && isLoggedIn
    }

    fun isHmacUpgradePending(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt(KEY_HMAC_VERSION, 0) < CURRENT_HMAC_VERSION
    }

    fun syncIfHmacUpgradeNeeded(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!DeviceModeManager.isTv(context)) return
        if (!FallbackPreferences.isHomeScreenChannelsEnabled(context)) {
            HomeScreenChannelPublisher.deleteAllPublishedChannels(context)
            saveDiagnostics(context, 0, 0, "Disabled in Fallbacks")
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putInt(KEY_HMAC_VERSION, CURRENT_HMAC_VERSION)
                .apply()
            return
        }
        if (isHmacUpgradePending(context)) {
            triggerSync(context.applicationContext, "HMAC v$CURRENT_HMAC_VERSION upgrade")
        }
    }

    fun triggerSync(context: Context, reason: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!DeviceModeManager.isTv(context)) return
        val appContext = context.applicationContext
        latestReason = reason
        launchSyncLoop(appContext)
    }

    private fun launchSyncLoop(appContext: Context) {
        if (!isSyncRunning.compareAndSet(false, true)) {
            dirtyResyncRequested.set(true)
            return
        }

        scope.launch {
            try {
                while (true) {
                    dirtyResyncRequested.set(false)
                    syncNow(appContext, latestReason)
                    if (!dirtyResyncRequested.get()) break
                }
            } finally {
                isSyncRunning.set(false)
                if (dirtyResyncRequested.get()) {
                    launchSyncLoop(appContext)
                }
            }
        }
    }

    suspend fun syncNow(context: Context, reason: String): SyncResult {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return SyncResult.PERMANENT_FAILURE
        if (!DeviceModeManager.isTv(context)) return SyncResult.PERMANENT_FAILURE

        return mutex.withLock {
            if (!FallbackPreferences.isHomeScreenChannelsEnabled(context)) {
                HomeScreenChannelPublisher.deleteAllPublishedChannels(context)
                saveDiagnostics(context, 0, 0, "Disabled in Fallbacks")
                return@withLock SyncResult.PERMANENT_FAILURE
            }

            try {
                val authRepo = AuthRepository(context)
                val token = authRepo.token
                if (token.isBlank()) {
                    saveDiagnostics(context, 0, 0, "Failed: Not logged in")
                    return@withLock SyncResult.PERMANENT_FAILURE
                }

                val client = MediaApiClient.getInstance(context)
                val liveChannels = client.getLiveChannels(token)
                if (liveChannels.isEmpty()) {
                    val diag = client.diagnosticsMap["getLiveChannels"]
                    val isTransient = diag != null && (diag.lastStatusCode < 0 || diag.lastStatusCode >= 500 || diag.lastStatusCode == 429)
                    saveDiagnostics(context, 0, 0, "Failed: No live channels returned from provider")
                    return@withLock if (isTransient) SyncResult.TRANSIENT_FAILURE else SyncResult.PERMANENT_FAILURE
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
                context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putInt(KEY_HMAC_VERSION, CURRENT_HMAC_VERSION)
                    .apply()
                Log.i(TAG, "Home-screen sync completed: $channelCount channels, $totalPrograms programs ($reason)")
                SyncResult.SUCCESS
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                Log.e(TAG, "Home-screen sync network error ($reason): ${e.message}", e)
                saveDiagnostics(context, 0, 0, "Failed: ${e.message}")
                SyncResult.TRANSIENT_FAILURE
            } catch (e: Exception) {
                Log.e(TAG, "Home-screen sync error ($reason): ${e.message}", e)
                saveDiagnostics(context, 0, 0, "Failed: ${e.message}")
                SyncResult.TRANSIENT_FAILURE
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
