package com.frank.cleantvplayer.tv

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class HomeScreenSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val reason = inputData.getString(KEY_REASON) ?: "periodic_6h"
        return when (HomeScreenSyncManager.syncNow(applicationContext, reason)) {
            HomeScreenSyncManager.SyncResult.SUCCESS -> Result.success()
            HomeScreenSyncManager.SyncResult.TRANSIENT_FAILURE -> Result.retry()
            HomeScreenSyncManager.SyncResult.PERMANENT_FAILURE -> Result.success()
        }
    }

    companion object {
        private const val WORK_NAME = "DaoTV_HomeScreenSync_Periodic"
        private const val BOOT_WORK_NAME = "DaoTV_HomeScreenSync_Boot"
        private const val KEY_REASON = "sync_reason"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<HomeScreenSyncWorker>(6, TimeUnit.HOURS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueOneTimeBootSync(context: Context, reason: String) {
            val request = OneTimeWorkRequestBuilder<HomeScreenSyncWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .build()
                )
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .setInputData(Data.Builder().putString(KEY_REASON, reason).build())
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                BOOT_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
