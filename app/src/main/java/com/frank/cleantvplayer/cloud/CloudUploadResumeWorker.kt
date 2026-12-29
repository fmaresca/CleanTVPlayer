package com.frank.cleantvplayer.cloud

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Android 12–15+ (API 31–35) safe background wakeup worker.
 * Runs CloudUploadQueueRunner directly inside CoroutineWorker instead of calling
 * startForegroundService(CloudUploadService), avoiding ForegroundServiceStartNotAllowedException loops.
 */
class CloudUploadResumeWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        // Cloud DVR disabled in v1.55.0+: always no-op cleanly
        return Result.success()
    }

    companion object {
        const val UNIQUE_WORK_NAME = "daotv_cloud_upload_resume"

        private fun buildConstraints(context: Context): Constraints {
            val networkType = if (CloudPreferences.isWifiOnly(context)) {
                NetworkType.UNMETERED
            } else {
                NetworkType.CONNECTED
            }
            return Constraints.Builder()
                .setRequiredNetworkType(networkType)
                .build()
        }

        /** Called from HomeScreenBootReceiver (never calls startForegroundService directly). */
        fun enqueueBootResume(context: Context) {
            val appCtx = context.applicationContext
            if (!CloudTokenStore.isSignedIn(appCtx, GoogleDriveProvider.providerId)) return
            val db = CloudUploadDb.getInstance(appCtx)
            if (!db.hasQueuedOrUploadingJobs()) return

            val req = OneTimeWorkRequestBuilder<CloudUploadResumeWorker>()
                .setConstraints(buildConstraints(appCtx))
                .build()
            WorkManager.getInstance(appCtx).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                req
            )
        }

        /** Called when CloudUploadService/worker exits with remaining QUEUED jobs (backoff / Wi-Fi wait). */
        fun scheduleAfterExit(context: Context, delayMs: Long) {
            val appCtx = context.applicationContext
            if (!CloudTokenStore.isSignedIn(appCtx, GoogleDriveProvider.providerId)) return
            val safeDelay = delayMs.coerceAtLeast(0L)
            val req = OneTimeWorkRequestBuilder<CloudUploadResumeWorker>()
                .setConstraints(buildConstraints(appCtx))
                .setInitialDelay(safeDelay, TimeUnit.MILLISECONDS)
                .build()
            WorkManager.getInstance(appCtx).enqueueUniqueWork(
                UNIQUE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                req
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK_NAME)
        }
    }
}
