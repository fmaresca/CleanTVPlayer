package com.frank.cleantvplayer.dvr

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.util.FallbackPreferences
import java.util.concurrent.TimeUnit

class DvrSeriesSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (!FallbackPreferences.isDvrEnabled(applicationContext)) {
            return Result.success()
        }
        val token = AuthRepository(applicationContext).getToken()
        if (token.isBlank()) {
            return Result.success()
        }
        return try {
            val channels = MediaApiClient.getInstance(applicationContext).getLiveChannels(token)
            if (channels.isNotEmpty()) {
                DvrScheduler.syncSeriesRulesWithEpg(applicationContext, channels)
            }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val WORK_NAME = "dvr_series_epg_sync"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<DvrSeriesSyncWorker>(6, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }
}
