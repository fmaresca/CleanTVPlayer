package com.frank.cleantvplayer.dvr

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.google.gson.Gson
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
        const val WATCHED_RETENTION_MS = 604800000L // 7 days (7 * 24 * 60 * 60 * 1000)
        const val UNWATCHED_RETENTION_MS = 2592000000L // 30 days (30 * 24 * 60 * 60 * 1000)
        const val SUBTITLES_RETENTION_MS = 604800000L // 7 days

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
            val positionRepo = PlaybackPositionRepository.getInstance(context)
            val gson = Gson()

            // 1. DVR Folder: Watched recordings purged after 7 days; unwatched after 30 days
            val dvrDir = context.getExternalFilesDir("DVR")
            if (dvrDir != null && dvrDir.exists()) {
                val files = dvrDir.listFiles() ?: emptyArray()

                // Map media files to their metadata record if available
                val metaMap = mutableMapOf<String, DvrRecording>()
                files.filter { it.extension.equals("json", ignoreCase = true) }.forEach { jsonFile ->
                    try {
                        val record = gson.fromJson(jsonFile.readText(), DvrRecording::class.java)
                        metaMap[record.filePath] = record
                    } catch (e: Exception) {
                        // ignore malformed JSON
                    }
                }

                val mediaFiles = files.filter {
                    it.extension.equals("mp4", ignoreCase = true) || it.extension.equals("ts", ignoreCase = true)
                }

                for (mediaFile in mediaFiles) {
                    val record = metaMap[mediaFile.absolutePath]
                    val recordId = record?.id ?: mediaFile.nameWithoutExtension
                    val isWatched = positionRepo.isWatched(recordId)
                    val maxAge = if (isWatched) WATCHED_RETENTION_MS else UNWATCHED_RETENTION_MS
                    val age = now - mediaFile.lastModified()

                    if (age > maxAge) {
                        mediaFile.delete()
                        record?.metaFilePath?.let { File(it).delete() }
                        positionRepo.clearPosition(recordId)
                    }
                }

                // Cleanup orphaned JSON files whose media no longer exists
                val activeMediaNames = dvrDir.listFiles()
                    ?.filter { it.extension.equals("mp4", ignoreCase = true) || it.extension.equals("ts", ignoreCase = true) }
                    ?.map { it.nameWithoutExtension }
                    ?.toSet() ?: emptySet()

                files.filter { it.extension.equals("json", ignoreCase = true) }.forEach { jsonFile ->
                    if (!activeMediaNames.contains(jsonFile.nameWithoutExtension)) {
                        jsonFile.delete()
                    }
                }
            }

            // 2. Subtitles folder: Purge after 7 days
            val subDir = context.getExternalFilesDir("Subtitles")
            if (subDir != null && subDir.exists()) {
                val files = subDir.listFiles() ?: emptyArray()
                for (file in files) {
                    val age = now - file.lastModified()
                    if (age > SUBTITLES_RETENTION_MS) {
                        file.delete()
                    }
                }
            }
        }
    }
}
