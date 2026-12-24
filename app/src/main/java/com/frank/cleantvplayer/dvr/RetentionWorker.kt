package com.frank.cleantvplayer.dvr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.ui.DvrSchedulerActivity
import com.frank.cleantvplayer.util.ReminderNotificationManager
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

    data class RetentionCandidate(
        val recordId: String,
        val title: String,
        val lastModifiedMs: Long
    )

    data class AlertEvaluationResult(
        val threeDayAlerts: List<RetentionCandidate>,
        val oneDayAlerts: List<RetentionCandidate>,
        val prunedKeys: Set<String>
    )

    companion object {
        const val WORK_NAME = "retention_cleanup_worker"
        const val RETENTION_MS = 604_800_000L // 7 days (7 * 24 * 60 * 60 * 1000), no exceptions
        const val THREE_DAYS_MS = 3L * 24L * 60L * 60L * 1000L
        const val ONE_DAY_MS = 24L * 60L * 60L * 1000L
        const val ORPHAN_TEMP_MAX_AGE_MS = 2L * 60L * 60L * 1000L // 2 hours

        private const val PREFS_RETENTION_ALERTS = "dvr_retention_alerts"
        private const val ALERTS_CHANNEL_ID = "dvr_alerts_channel"
        private const val NOTIFY_ID_3D = 2300
        private const val NOTIFY_ID_1D = 2301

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

        fun formatExpirationBadge(lastModifiedMs: Long, nowMs: Long = System.currentTimeMillis()): Pair<String, Boolean>? {
            if (lastModifiedMs <= 0L) return null
            val remainingMs = RETENTION_MS - (nowMs - lastModifiedMs)
            return when {
                remainingMs <= 0L -> "Expiring soon" to true
                remainingMs <= ONE_DAY_MS -> "Expires in <24h" to true
                remainingMs <= THREE_DAYS_MS -> {
                    val days = ((remainingMs + ONE_DAY_MS - 1L) / ONE_DAY_MS).toInt().coerceIn(2, 3)
                    "Expires in ${days}d" to false
                }
                else -> null
            }
        }

        fun classifyExpiringRecordings(
            items: List<RetentionCandidate>,
            sentMilestones: MutableMap<String, String>,
            nowMs: Long
        ): AlertEvaluationResult {
            val activeIds = items.map { it.recordId }.toHashSet()
            val prunedKeys = sentMilestones.keys.filter { it !in activeIds }.toSet()
            prunedKeys.forEach { sentMilestones.remove(it) }

            val threeDayAlerts = mutableListOf<RetentionCandidate>()
            val oneDayAlerts = mutableListOf<RetentionCandidate>()

            for (item in items) {
                val remainingMs = RETENTION_MS - (nowMs - item.lastModifiedMs)
                if (remainingMs <= 0L || remainingMs > THREE_DAYS_MS) continue

                val prev = sentMilestones[item.recordId].orEmpty()
                if (remainingMs <= ONE_DAY_MS) {
                    if (!prev.contains("1d")) {
                        oneDayAlerts.add(item)
                        sentMilestones[item.recordId] = if (prev.contains("3d")) "3d,1d" else "1d"
                    }
                } else {
                    if (!prev.contains("3d")) {
                        threeDayAlerts.add(item)
                        sentMilestones[item.recordId] = "3d"
                    }
                }
            }

            return AlertEvaluationResult(threeDayAlerts, oneDayAlerts, prunedKeys)
        }

        fun isStaleOrphanTempFile(
            file: File,
            nowMs: Long = System.currentTimeMillis(),
            activePaths: Set<String> = activeFilePaths
        ): Boolean {
            if (!file.isFile) return false
            val lower = file.name.lowercase()
            if (!lower.endsWith(".mp4.tmp") && !lower.endsWith(".bak")) return false
            if (activePaths.contains(file.absolutePath)) return false
            val ageMs = nowMs - file.lastModified()
            return ageMs > ORPHAN_TEMP_MAX_AGE_MS
        }

        fun isOrphanJsonSafeToDelete(
            jsonFile: File,
            activeMediaNames: Set<String>,
            nowMs: Long = System.currentTimeMillis(),
            activePaths: Set<String> = activeFilePaths
        ): Boolean {
            if (!jsonFile.extension.equals("json", ignoreCase = true)) return false
            val baseName = jsonFile.nameWithoutExtension
            if (activeMediaNames.contains(baseName)) return false
            if (activePaths.any { path ->
                    val f = File(path)
                    f.nameWithoutExtension == baseName || f.name.startsWith("$baseName.")
                }
            ) {
                return false
            }
            if ((nowMs - jsonFile.lastModified()) <= ORPHAN_TEMP_MAX_AGE_MS) return false
            return true
        }

        fun purgeExpiredFiles(context: Context, nowMs: Long = System.currentTimeMillis()) {
            val positionRepo = PlaybackPositionRepository.getInstance(context)
            val gson = Gson()
            val remainingCandidates = mutableListOf<RetentionCandidate>()

            // 1. DVR Folder: 7-day retention for ALL files (watched, unwatched, recorded, downloaded)
            val dvrDir = context.getExternalFilesDir("DVR")
            if (dvrDir != null && dvrDir.exists()) {
                val files = dvrDir.listFiles() ?: emptyArray()

                // 0. Reclaim orphaned .mp4.tmp and .bak files older than 2 hours
                files.filter { isStaleOrphanTempFile(it, nowMs) }.forEach { orphan ->
                    orphan.delete()
                }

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
                    val lastMod = mediaFile.lastModified()
                    val age = nowMs - lastMod

                    if (age > RETENTION_MS) {
                        mediaFile.delete()
                        record?.metaFilePath?.let { File(it).delete() }
                        record?.subtitlePath?.let { File(it).delete() }
                        positionRepo.clearPosition(recordId)
                    } else if (mediaFile.exists()) {
                        remainingCandidates.add(
                            RetentionCandidate(
                                recordId = recordId,
                                title = record?.title ?: mediaFile.nameWithoutExtension,
                                lastModifiedMs = lastMod
                            )
                        )
                    }
                }

                // Cleanup orphaned JSON files ONLY when their media file does NOT exist
                val freshFiles = dvrDir.listFiles() ?: emptyArray()
                val activeMediaNames = freshFiles
                    .filter { it.extension.equals("mp4", ignoreCase = true) || it.extension.equals("ts", ignoreCase = true) }
                    .map { it.nameWithoutExtension }
                    .toSet()

                freshFiles.filter { isOrphanJsonSafeToDelete(it, activeMediaNames, nowMs) }.forEach { jsonFile ->
                    jsonFile.delete()
                }
            }

            // Evaluate 3-day and 1-day expiration milestones
            evaluateAndNotifyExpirations(context, remainingCandidates, nowMs)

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

        private fun evaluateAndNotifyExpirations(
            context: Context,
            candidates: List<RetentionCandidate>,
            nowMs: Long
        ) {
            if (!ReminderNotificationManager.areNotificationsEnabled(context)) return

            val prefs = context.getSharedPreferences(PREFS_RETENTION_ALERTS, Context.MODE_PRIVATE)
            val sentMap = mutableMapOf<String, String>()
            prefs.all.forEach { (k, v) ->
                if (v is String) sentMap[k] = v
            }

            val result = classifyExpiringRecordings(candidates, sentMap, nowMs)

            val editor = prefs.edit()
            result.prunedKeys.forEach { editor.remove(it) }
            sentMap.forEach { (k, v) -> editor.putString(k, v) }
            editor.apply()

            if (result.threeDayAlerts.isEmpty() && result.oneDayAlerts.isEmpty()) return

            ensureAlertsChannel(context)
            val manager = context.getSystemService(NotificationManager::class.java)
            val tapPi = buildRecordedTabPendingIntent(context)

            if (result.threeDayAlerts.isNotEmpty()) {
                postExpirationNotification(
                    context = context,
                    manager = manager,
                    notifId = NOTIFY_ID_3D,
                    items = result.threeDayAlerts,
                    singleTitle = "Download expiring in 3 days",
                    pluralTitle = "${result.threeDayAlerts.size} downloads expiring in 3 days",
                    tapPi = tapPi
                )
            }
            if (result.oneDayAlerts.isNotEmpty()) {
                postExpirationNotification(
                    context = context,
                    manager = manager,
                    notifId = NOTIFY_ID_1D,
                    items = result.oneDayAlerts,
                    singleTitle = "Download expiring tomorrow",
                    pluralTitle = "${result.oneDayAlerts.size} downloads expiring tomorrow",
                    tapPi = tapPi
                )
            }
        }

        private fun ensureAlertsChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(NotificationManager::class.java)
                val channel = NotificationChannel(
                    ALERTS_CHANNEL_ID,
                    "DVR Alerts",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "High-priority alerts for blocked timers and expiring DVR downloads"
                }
                manager.createNotificationChannel(channel)
            }
        }

        private fun buildRecordedTabPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, DvrSchedulerActivity::class.java).apply {
                putExtra(DvrSchedulerActivity.EXTRA_INITIAL_TAB, "RECORDED")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            return PendingIntent.getActivity(
                context,
                NOTIFY_ID_3D,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun postExpirationNotification(
            context: Context,
            manager: NotificationManager,
            notifId: Int,
            items: List<RetentionCandidate>,
            singleTitle: String,
            pluralTitle: String,
            tapPi: PendingIntent
        ) {
            val builder = NotificationCompat.Builder(context, ALERTS_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setContentIntent(tapPi)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)

            if (items.size == 1) {
                builder.setContentTitle(singleTitle)
                    .setContentText(items[0].title)
            } else {
                val style = NotificationCompat.InboxStyle().setBigContentTitle(pluralTitle)
                items.take(5).forEach { style.addLine(it.title) }
                if (items.size > 5) {
                    style.setSummaryText("+${items.size - 5} more")
                }
                builder.setContentTitle(pluralTitle)
                    .setContentText(items.joinToString(", ") { it.title })
                    .setStyle(style)
            }
            manager.notify(notifId, builder.build())
        }
    }
}
