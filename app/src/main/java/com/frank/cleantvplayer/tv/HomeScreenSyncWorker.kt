package com.frank.cleantvplayer.tv

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class HomeScreenSyncWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        HomeScreenSyncManager.triggerSync(applicationContext, "periodic_6h")
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "DaoTV_HomeScreenSync_Periodic"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<HomeScreenSyncWorker>(6, TimeUnit.HOURS)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
