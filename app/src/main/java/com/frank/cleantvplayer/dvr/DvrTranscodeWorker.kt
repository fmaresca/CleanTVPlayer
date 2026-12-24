package com.frank.cleantvplayer.dvr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.util.DeviceModeManager
import com.frank.cleantvplayer.util.ReminderNotificationManager
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class DvrTranscodeWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val gson = Gson()

    companion object {
        private const val WORK_QUEUE_NAME = "dvr_transcode_queue"
        private const val EXTRA_META_FILE_PATH = "extra_meta_file_path"
        private const val EXTRA_TITLE = "extra_title"
        private const val CHANNEL_ID = "dvr_recording_channel"
        private const val BASE_NOTIFICATION_ID = 2200

        fun enqueue(context: Context, metaFilePath: String, title: String) {
            if (DvrScheduler.getCompressionProfile(context) == DvrScheduler.CompressionProfile.OFF) {
                return
            }
            val data = Data.Builder()
                .putString(EXTRA_META_FILE_PATH, metaFilePath)
                .putString(EXTRA_TITLE, title)
                .build()
            val constraintsBuilder = Constraints.Builder()
                .setRequiresStorageNotLow(true)
            if (!DeviceModeManager.isTv(context)) {
                constraintsBuilder.setRequiresBatteryNotLow(true)
            }
            val request = OneTimeWorkRequestBuilder<DvrTranscodeWorker>()
                .setConstraints(constraintsBuilder.build())
                .setInputData(data)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                WORK_QUEUE_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request
            )
        }
    }

    private fun computeNotificationId(): Int {
        val key = inputData.getString(EXTRA_META_FILE_PATH)
            ?: inputData.getString(EXTRA_TITLE)
            ?: "transcode"
        return BASE_NOTIFICATION_ID + (key.hashCode() and 0x7F)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureNotificationChannel()
        val title = inputData.getString(EXTRA_TITLE) ?: "Recording"
        val notifId = computeNotificationId()
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("DaoTV")
            .setContentText("Optimizing: $title")
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(
                notifId,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(notifId, notif)
        }
    }

    override suspend fun doWork(): Result {
        val profile = DvrScheduler.getCompressionProfile(applicationContext)
        if (profile == DvrScheduler.CompressionProfile.OFF) {
            return Result.success()
        }

        if (DvrScheduler.isCompressOnlyWhenIdle(applicationContext) &&
            DvrServiceState.getSnapshot().any { !it.isDownload }
        ) {
            return Result.retry()
        }

        val metaPath = inputData.getString(EXTRA_META_FILE_PATH) ?: return Result.success()
        val metaFile = File(metaPath)
        if (!metaFile.exists()) return Result.success()

        val recording = try {
            gson.fromJson(metaFile.readText(), DvrRecording::class.java)
        } catch (_: Exception) {
            return Result.success()
        } ?: return Result.success()
        if (DvrServiceState.getSnapshot().any { it.filePath == recording.filePath }) {
            return Result.retry()
        }

        val sourceFile = File(recording.filePath)
        if (!sourceFile.exists() || sourceFile.length() <= 0L) {
            return Result.success()
        }

        val sourceInfo = DvrTranscodePlanner.inspectSource(sourceFile) ?: return Result.success()
        val hasHevc = DvrTranscodePlanner.hasHardwareHevcEncoder()
        val plan = DvrTranscodePlanner.plan(profile, sourceInfo, hasHevc)
        if (!plan.shouldTranscode) {
            return Result.success()
        }

        val parentDir = sourceFile.parentFile ?: return Result.success()
        val notifId = computeNotificationId()
        val availableBytes = try {
            StatFs(parentDir.absolutePath).availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
        val minFreeBytes = DvrScheduler.getMinFreeSpaceBytes(applicationContext)
        if (!DvrTranscodePlanner.hasEnoughSpaceForTranscode(availableBytes, sourceFile.length(), minFreeBytes)) {
            Log.w(
                "DvrTranscodeWorker",
                "Skipping transcode for ${recording.title}: insufficient disk space (available=$availableBytes, required=${sourceFile.length() + minFreeBytes})"
            )
            cancelProgressNotification(notifId)
            return Result.success()
        }

        val tempOutFile = File(parentDir, "${sourceFile.nameWithoutExtension}.mp4.tmp")
        if (tempOutFile.exists()) tempOutFile.delete()
        val originalLastModified = sourceFile.lastModified()

        try {
            setForeground(getForegroundInfo())
        } catch (_: Exception) {
            showProgressNotification(notifId, recording.title)
        }

        RetentionWorker.markTransferActive(sourceFile.absolutePath)
        RetentionWorker.markTransferActive(tempOutFile.absolutePath)
        return try {
            runTransformer(sourceFile, tempOutFile, sourceInfo, plan)

            if (DvrTranscodePlanner.shouldKeepTranscodedOutput(sourceFile, tempOutFile)) {
                val finalMp4File = File(parentDir, "${sourceFile.nameWithoutExtension}.mp4")
                val samePath = sourceFile.absolutePath == finalMp4File.absolutePath
                if (DvrTranscodePlanner.atomicSwapOutput(sourceFile, tempOutFile, finalMp4File, originalLastModified)) {
                    updateMetadata(metaFile, recording, finalMp4File, plan)
                    if (!samePath && sourceFile.exists()) {
                        sourceFile.delete()
                    }
                } else {
                    tempOutFile.delete()
                }
            } else {
                tempOutFile.delete()
            }
            Result.success()
        } catch (e: CancellationException) {
            tempOutFile.delete()
            throw e
        } catch (_: ExportException) {
            tempOutFile.delete()
            Result.success()
        } catch (_: Exception) {
            tempOutFile.delete()
            Result.success()
        } finally {
            RetentionWorker.markTransferInactive(sourceFile.absolutePath)
            RetentionWorker.markTransferInactive(tempOutFile.absolutePath)
            cancelProgressNotification(notifId)
        }
    }

    private suspend fun runTransformer(
        sourceFile: File,
        tempOutFile: File,
        sourceInfo: DvrTranscodePlanner.SourceVideoInfo,
        plan: DvrTranscodePlanner.TranscodePlan
    ) = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine<Unit> { continuation ->
            val videoSettings = VideoEncoderSettings.Builder()
                .setBitrate(plan.targetVideoBitrateBps)
                .build()
            val encoderFactory = DefaultEncoderFactory.Builder(applicationContext)
                .setRequestedVideoEncoderSettings(videoSettings)
                .build()

            val transformer = Transformer.Builder(applicationContext)
                .setVideoMimeType(plan.videoMimeType)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoderFactory)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        if (continuation.isActive) {
                            continuation.resume(Unit)
                        }
                    }

                    override fun onError(
                        composition: Composition,
                        exportResult: ExportResult,
                        exportException: ExportException
                    ) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(exportException)
                        }
                    }
                })
                .build()

            val editedBuilder = EditedMediaItem.Builder(MediaItem.fromUri(sourceFile.toURI().toString()))
            if (plan.targetHeight > 0 && sourceInfo.height > plan.targetHeight) {
                editedBuilder.setEffects(
                    Effects(emptyList(), listOf(Presentation.createForHeight(plan.targetHeight)))
                )
            }
            val editedMediaItem = editedBuilder.build()

            continuation.invokeOnCancellation {
                Handler(Looper.getMainLooper()).post {
                    try {
                        transformer.cancel()
                    } catch (_: Exception) {}
                }
            }

            transformer.start(editedMediaItem, tempOutFile.absolutePath)
        }
    }

    private fun updateMetadata(
        metaFile: File,
        recording: DvrRecording,
        finalFile: File,
        plan: DvrTranscodePlanner.TranscodePlan
    ) {
        val tag = if (plan.videoMimeType.equals(MimeTypes.VIDEO_H265, ignoreCase = true)) {
            "HEVC"
        } else {
            "Compressed"
        }
        val newQuality = DvrTranscodePlanner.appendQualityTag(recording.quality, tag)
        val updated = recording.copy(
            filePath = finalFile.absolutePath,
            sizeBytes = finalFile.length(),
            quality = newQuality
        )
        try {
            com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(metaFile, gson.toJson(updated))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (t: Throwable) {
            t.printStackTrace()
        }
        DvrScheduler.notifyDataChanged()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DVR & Downloads",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
    }

    private fun showProgressNotification(notifId: Int, title: String) {
        if (!ReminderNotificationManager.areNotificationsEnabled(applicationContext)) return
        ensureNotificationChannel()
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        val notif = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("DaoTV")
            .setContentText("Optimizing: $title")
            .setProgress(0, 0, true)
            .setOngoing(true)
            .build()
        manager.notify(notifId, notif)
    }

    private fun cancelProgressNotification(notifId: Int) {
        applicationContext.getSystemService(NotificationManager::class.java).cancel(notifId)
    }
}
