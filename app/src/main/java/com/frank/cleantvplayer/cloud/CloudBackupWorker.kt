package com.frank.cleantvplayer.cloud

import android.content.Context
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
 * Reuses existing SettingsBackupHelper JSON export/import with transactional rollback.
 */
class CloudBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!CloudPreferences.isAutoBackupEnabled(applicationContext)) return Result.success()
        if (!CloudTokenStore.isSignedIn(applicationContext, GoogleDriveProvider.providerId)) return Result.success()
        return when (val r = runBackupNow(applicationContext)) {
            is CloudResult.Ok -> Result.success()
            is CloudResult.Err -> if (r.retryable) Result.retry() else Result.failure()
        }
    }

    companion object {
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

        fun runBackupNow(context: Context): CloudResult<CloudFile> {
            val appCtx = context.applicationContext
            val provider = GoogleDriveProvider
            val token = when (val t = CloudTokenStore.getValidAccessToken(appCtx, provider)) {
                is CloudResult.Ok -> t.value
                is CloudResult.Err -> {
                    CloudPreferences.setLastError(appCtx, t.message)
                    return t
                }
            }
            val folderId = CloudPreferences.getBackupFolderId(appCtx) ?: when (
                val f = provider.ensureFolder(token, GoogleDriveProvider.FOLDER_BACKUPS)
            ) {
                is CloudResult.Ok -> {
                    CloudPreferences.setBackupFolderId(appCtx, f.value)
                    f.value
                }
                is CloudResult.Err -> {
                    CloudPreferences.setLastError(appCtx, f.message)
                    return f
                }
            }

            val json = SettingsBackupHelper.exportToJson(appCtx)
            val fmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val fileName = "$BACKUP_PREFIX${fmt.format(Date())}.json"
            val uploaded = when (val u = provider.uploadJsonSmall(token, folderId, fileName, json)) {
                is CloudResult.Ok -> u.value
                is CloudResult.Err -> {
                    CloudPreferences.setLastBackup(appCtx, System.currentTimeMillis(), "Failed: ${u.message}")
                    CloudPreferences.setLastError(appCtx, u.message)
                    return u
                }
            }

            // Prune to keep the last 5 backups
            when (val listed = provider.list(token, folderId, pageSize = 50)) {
                is CloudResult.Ok -> {
                    val backups = listed.value
                        .filter { it.name.startsWith(BACKUP_PREFIX) && it.name.endsWith(".json") }
                        .sortedByDescending { it.modifiedTimeMs }
                    if (backups.size > KEEP_COUNT) {
                        backups.drop(KEEP_COUNT).forEach { old ->
                            provider.delete(token, old.id)
                        }
                    }
                }
                is CloudResult.Err -> Unit
            }

            CloudPreferences.setLastBackup(appCtx, System.currentTimeMillis(), "OK (${uploaded.name})")
            CloudPreferences.setLastError(appCtx, null)
            return CloudResult.Ok(uploaded)
        }

        fun listBackups(context: Context): CloudResult<List<CloudFile>> {
            val appCtx = context.applicationContext
            val provider = GoogleDriveProvider
            val token = when (val t = CloudTokenStore.getValidAccessToken(appCtx, provider)) {
                is CloudResult.Ok -> t.value
                is CloudResult.Err -> return t
            }
            val folderId = CloudPreferences.getBackupFolderId(appCtx) ?: when (
                val f = provider.ensureFolder(token, GoogleDriveProvider.FOLDER_BACKUPS)
            ) {
                is CloudResult.Ok -> {
                    CloudPreferences.setBackupFolderId(appCtx, f.value)
                    f.value
                }
                is CloudResult.Err -> return f
            }
            return when (val r = provider.list(token, folderId, pageSize = 20)) {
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
            val token = when (val t = CloudTokenStore.getValidAccessToken(appCtx, provider)) {
                is CloudResult.Ok -> t.value
                is CloudResult.Err -> return t
            }
            val raw = when (val d = provider.downloadText(token, file.id)) {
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
