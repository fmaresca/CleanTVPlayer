package com.frank.cleantvplayer.dvr

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

class RetentionWorker(
    private val appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            purgeExpiredFiles(appContext)
            Result.success()
        } catch (e: Exception) {
            Result.retry()
        }
    }

    companion object {
        const val WORK_NAME = "retention_cleanup_worker"
        const val MAX_RETENTION_MS = 604800000L // 7 days (7 * 24 * 60 * 60 * 1000)

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiresBatteryNotLow(true)
                .build()

            val workRequest = PeriodicWorkRequestBuilder<RetentionWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                workRequest
            )
        }

        fun purgeExpiredFiles(context: Context) {
            val now = System.currentTimeMillis()
            val targets = listOfNotNull(
                context.getExternalFilesDir("DVR"),
                context.getExternalFilesDir("Subtitles")
            )

            for (dir in targets) {
                if (!dir.exists()) continue
                val files = dir.listFiles() ?: continue
                for (file in files) {
                    val age = now - file.lastModified()
                    if (age > MAX_RETENTION_MS) {
                        file.delete()
                    }
                }
            }

            // Cleanup orphaned JSON metadata in DVR folder
            val dvrDir = context.getExternalFilesDir("DVR")
            if (dvrDir != null && dvrDir.exists()) {
                val files = dvrDir.listFiles() ?: return
                val mediaNames = files
                    .filter { it.extension.equals("mp4", ignoreCase = true) || it.extension.equals("ts", ignoreCase = true) }
                    .map { it.nameWithoutExtension }
                    .toSet()

                files.filter { it.extension.equals("json", ignoreCase = true) }.forEach { jsonFile ->
                    if (!mediaNames.contains(jsonFile.nameWithoutExtension)) {
                        jsonFile.delete()
                    }
                }
            }
        }
    }
}
