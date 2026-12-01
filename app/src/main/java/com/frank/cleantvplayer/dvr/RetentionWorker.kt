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
import java.util.concurrent.ConcurrentHashMap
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
        const val RETENTION_MS = 604800000L // 7 days (7 * 24 * 60 * 60 * 1000), no exceptions

        private val activeFilePaths = ConcurrentHashMap.newKeySet<String>()

        fun markTransferActive(filePath: String) {
            activeFilePaths.add(filePath)
        }

        fun markTransferInactive(filePath: String) {
            activeFilePaths.remove(filePath)
        }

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

        fun purgeExpiredFiles(context: Context, nowMs: Long = System.currentTimeMillis()) {
            val positionRepo = PlaybackPositionRepository.getInstance(context)
            val gson = Gson()

            // 1. DVR Folder: 7-day retention for ALL files (watched, unwatched, recorded, downloaded)
            val dvrDir = context.getExternalFilesDir("DVR")
            if (dvrDir != null && dvrDir.exists()) {
                val files = dvrDir.listFiles() ?: emptyArray()

                val metaMap = mutableMapOf<String, DvrRecording>()
                files.filter { it.extension.equals("json", ignoreCase = true) }.forEach { jsonFile ->
                    try {
                        val record = gson.fromJson(jsonFile.readText(), DvrRecording::class.java)
                        if (record != null) {
                            metaMap[record.filePath] = record
                        }
                    } catch (_: Exception) {
                        // ignore malformed JSON
                    }
                }

                val mediaFiles = files.filter {
                    it.extension.equals("mp4", ignoreCase = true) || it.extension.equals("ts", ignoreCase = true)
                }

                for (mediaFile in mediaFiles) {
                    if (activeFilePaths.contains(mediaFile.absolutePath)) continue

                    val record = metaMap[mediaFile.absolutePath]
                    val recordId = record?.id ?: mediaFile.nameWithoutExtension
                    val age = nowMs - mediaFile.lastModified()

                    if (age > RETENTION_MS) {
                        mediaFile.delete()
                        record?.metaFilePath?.let { File(it).delete() }
                        record?.subtitlePath?.let { File(it).delete() }
                        positionRepo.clearPosition(recordId)
                    }
                }

                // Cleanup orphaned JSON files ONLY when their media file does NOT exist
                val freshFiles = dvrDir.listFiles() ?: emptyArray()
                val activeMediaNames = freshFiles
                    .filter { it.extension.equals("mp4", ignoreCase = true) || it.extension.equals("ts", ignoreCase = true) }
                    .map { it.nameWithoutExtension }
                    .toSet()

                freshFiles.filter { it.extension.equals("json", ignoreCase = true) }.forEach { jsonFile ->
                    if (!activeMediaNames.contains(jsonFile.nameWithoutExtension)) {
                        jsonFile.delete()
                    }
                }
            }

            // 2. Subtitles folder: 7-day retention for every file
            val subDir = context.getExternalFilesDir("Subtitles")
            if (subDir != null && subDir.exists()) {
                val files = subDir.listFiles() ?: emptyArray()
                for (file in files) {
                    if (activeFilePaths.contains(file.absolutePath)) continue
                    val age = nowMs - file.lastModified()
                    if (age > RETENTION_MS) {
                        file.delete()
                    }
                }
            }
        }
    }
}
