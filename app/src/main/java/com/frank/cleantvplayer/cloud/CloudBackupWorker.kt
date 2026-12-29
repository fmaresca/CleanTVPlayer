package com.frank.cleantvplayer.cloud

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.frank.cleantvplayer.util.SettingsBackup
import com.frank.cleantvplayer.util.SettingsBackupHelper
import com.google.gson.Gson
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

data class BackupPreview(
    val file: CloudFile,
    val rawJson: String,
    val favoritesCount: Int,
    val continueWatchingCount: Int,
    val watchLaterCount: Int,
    val remindersCount: Int,
    val dvrRulesCount: Int,
    val exportTimestampMs: Long
)

/**
 * Periodic Google Drive auto-backup (1–7 day interval) keeping the last 5 backups.
 * Uses universal 401 refresh-retry, stale folder 404 self-heal, millisecond-unique
 * filenames, and surfaces prune failures in backup status/logs.
 */
class CloudBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // Cloud DVR / Google Drive backup disabled in v1.55.0+: always no-op cleanly
        return Result.success()
    }

    companion object {
        private const val TAG = "CloudBackupWorker"
        private const val UNIQUE_WORK_NAME = "daotv_cloud_auto_backup"
        private const val BACKUP_PREFIX = "daotv-backup-"
        private const val KEEP_COUNT = 5

        fun schedule(context: Context) {
            val appCtx = context.applicationContext
            val wm = WorkManager.getInstance(appCtx)
            if (!CloudPreferences.isAutoBackupEnabled(appCtx) ||
                !CloudTokenStore.isSignedIn(appCtx, GoogleDriveProvider.providerId)
            ) {
                wm.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }
            val days = CloudPreferences.getAutoBackupIntervalDays(appCtx).toLong().coerceIn(1L, 7L)
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(
                    if (CloudPreferences.isWifiOnly(appCtx)) NetworkType.UNMETERED else NetworkType.CONNECTED
                )
                .build()
            val req = PeriodicWorkRequestBuilder<CloudBackupWorker>(days, TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()
            wm.enqueueUniquePeriodicWork(UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, req)
        }

        private fun resolveBackupFolderId(appCtx: Context, forceRefresh: Boolean = false): CloudResult<String> {
            if (!forceRefresh) {
                CloudPreferences.getBackupFolderId(appCtx)?.let { return CloudResult.Ok(it) }
            }
            return when (val f = CloudAuthRetry.execute(appCtx, GoogleDriveProvider) { token ->
                GoogleDriveProvider.ensureFolder(token, GoogleDriveProvider.FOLDER_BACKUPS)
            }) {
                is CloudResult.Ok -> {
                    CloudPreferences.setBackupFolderId(appCtx, f.value)
                    f
                }
                is CloudResult.Err -> f
            }
        }

        fun runBackupNow(context: Context): CloudResult<CloudFile> {
            val appCtx = context.applicationContext
            val provider = GoogleDriveProvider

            var folderId = when (val f = resolveBackupFolderId(appCtx)) {
                is CloudResult.Ok -> f.value
                is CloudResult.Err -> {
                    CloudPreferences.setLastError(appCtx, f.message)
                    return f
                }
            }

            val json = SettingsBackupHelper.exportToJson(appCtx)
            val fmt = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val fileName = "$BACKUP_PREFIX${fmt.format(Date())}.json"

            var uploadRes = CloudAuthRetry.execute(appCtx, provider) { token ->
                provider.uploadJsonSmall(token, folderId, fileName, json)
            }
            if (uploadRes is CloudResult.Err && uploadRes.code == 404) {
                // Stale cached backup folder ID: clear, re-ensure, retry once
                CloudPreferences.setBackupFolderId(appCtx, null)
                when (val fresh = resolveBackupFolderId(appCtx, forceRefresh = true)) {
                    is CloudResult.Ok -> {
                        folderId = fresh.value
                        uploadRes = CloudAuthRetry.execute(appCtx, provider) { token ->
                            provider.uploadJsonSmall(token, folderId, fileName, json)
                        }
                    }
                    is CloudResult.Err -> {
                        CloudPreferences.setLastBackup(appCtx, System.currentTimeMillis(), "Failed: ${fresh.message}")
                        CloudPreferences.setLastError(appCtx, fresh.message)
                        return fresh
                    }
                }
            }

            val uploaded = when (uploadRes) {
                is CloudResult.Ok -> uploadRes.value
                is CloudResult.Err -> {
                    CloudPreferences.setLastBackup(appCtx, System.currentTimeMillis(), "Failed: ${uploadRes.message}")
                    CloudPreferences.setLastError(appCtx, uploadRes.message)
                    return uploadRes
                }
            }

            // Prune to keep the last 5 backups and surface any prune failure
            var pruneWarning: String? = null
            when (val listed = CloudAuthRetry.execute(appCtx, provider) { token ->
                provider.list(token, folderId, pageSize = 50)
            }) {
                is CloudResult.Ok -> {
                    val backups = listed.value
                        .filter { it.name.startsWith(BACKUP_PREFIX) && it.name.endsWith(".json") }
                        .sortedByDescending { it.modifiedTimeMs }
                    if (backups.size > KEEP_COUNT) {
                        var pruneFailures = 0
                        backups.drop(KEEP_COUNT).forEach { old ->
                            val del = CloudAuthRetry.execute(appCtx, provider) { token ->
                                provider.delete(token, old.id)
                            }
                            if (del is CloudResult.Err) {
                                pruneFailures++
                                Log.w(TAG, "Backup prune failed for ${old.name}: ${del.message}")
                            }
                        }
                        if (pruneFailures > 0) {
                            pruneWarning = "prune failed ($pruneFailures old)"
                        }
                    }
                }
                is CloudResult.Err -> {
                    pruneWarning = "prune list failed: ${listed.message}"
                    Log.w(TAG, pruneWarning)
                }
            }

            val status = if (pruneWarning == null) {
                "OK (${uploaded.name})"
            } else {
                "OK (${uploaded.name}; $pruneWarning)"
            }
            CloudPreferences.setLastBackup(appCtx, System.currentTimeMillis(), status)
            CloudPreferences.setLastError(appCtx, pruneWarning)
            return CloudResult.Ok(uploaded)
        }

        fun listBackups(context: Context): CloudResult<List<CloudFile>> {
            val appCtx = context.applicationContext
            val provider = GoogleDriveProvider
            var folderId = when (val f = resolveBackupFolderId(appCtx)) {
                is CloudResult.Ok -> f.value
                is CloudResult.Err -> return f
            }
            var r = CloudAuthRetry.execute(appCtx, provider) { token ->
                provider.list(token, folderId, pageSize = 20)
            }
            if (r is CloudResult.Err && r.code == 404) {
                CloudPreferences.setBackupFolderId(appCtx, null)
                val fresh = resolveBackupFolderId(appCtx, forceRefresh = true)
                if (fresh is CloudResult.Ok) {
                    folderId = fresh.value
                    r = CloudAuthRetry.execute(appCtx, provider) { token ->
                        provider.list(token, folderId, pageSize = 20)
                    }
                }
            }
            return when (r) {
                is CloudResult.Ok -> CloudResult.Ok(
                    r.value
                        .filter { it.name.startsWith(BACKUP_PREFIX) && it.name.endsWith(".json") }
                        .sortedByDescending { it.modifiedTimeMs }
                )
                is CloudResult.Err -> r
            }
        }

        fun loadBackupPreview(context: Context, file: CloudFile): CloudResult<BackupPreview> {
            val appCtx = context.applicationContext
            val provider = GoogleDriveProvider
            val raw = when (val d = CloudAuthRetry.execute(appCtx, provider) { token ->
                provider.downloadText(token, file.id)
            }) {
                is CloudResult.Ok -> d.value
                is CloudResult.Err -> return d
            }
            return try {
                val parsed = Gson().fromJson(raw, SettingsBackup::class.java)
                CloudResult.Ok(
                    BackupPreview(
                        file = file,
                        rawJson = raw,
                        favoritesCount = parsed.favorites.orEmpty().size,
                        continueWatchingCount = parsed.playbackPositions.orEmpty().size,
                        watchLaterCount = parsed.watchLater.orEmpty().size,
                        remindersCount = parsed.reminders.orEmpty().size,
                        dvrRulesCount = parsed.dvrSeriesRules.orEmpty().size,
                        exportTimestampMs = parsed.exportTimestamp
                    )
                )
            } catch (e: Exception) {
                CloudResult.Err(500, "Could not parse backup JSON: ${e.message}")
            }
        }

        fun applyBackup(context: Context, preview: BackupPreview): Boolean =
            SettingsBackupHelper.importFromJson(context, preview.rawJson)
    }
}
