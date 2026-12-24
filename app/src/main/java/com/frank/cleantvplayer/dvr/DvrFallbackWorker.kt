package com.frank.cleantvplayer.dvr

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import com.frank.cleantvplayer.ui.DvrSchedulerActivity
import com.frank.cleantvplayer.util.ReminderNotificationManager

class DvrFallbackWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val PROGRESS_CHANNEL_ID = "dvr_recording_channel"
        private const val ALERTS_CHANNEL_ID = "dvr_alerts_channel"
        private const val FOREGROUND_NOTIFICATION_ID = 2004
        private const val EXACT_ALARM_WARNING_NOTIFICATION_ID = 2003

        fun computeForegroundServiceType(sdkInt: Int): Int {
            return if (sdkInt >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
        }

        fun resolveExactAlarmSettingsIntent(context: Context): Intent {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val exactIntent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (exactIntent.resolveActivity(context.packageManager) != null) {
                    return exactIntent
                }
                val detailsIntent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (detailsIntent.resolveActivity(context.packageManager) != null) {
                    return detailsIntent
                }
            }
            return Intent(context, DvrSchedulerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        ensureProgressChannel()
        val title = inputData.getString(DvrRecorderService.EXTRA_TITLE) ?: "Scheduled Recording"
        val notif = NotificationCompat.Builder(applicationContext, PROGRESS_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("DaoTV DVR")
            .setContentText("Starting scheduled recording: $title")
            .setOngoing(true)
            .build()
        val fgsType = computeForegroundServiceType(Build.VERSION.SDK_INT)
        return if (fgsType != 0) {
            ForegroundInfo(FOREGROUND_NOTIFICATION_ID, notif, fgsType)
        } else {
            ForegroundInfo(FOREGROUND_NOTIFICATION_ID, notif)
        }
    }

    override suspend fun doWork(): Result {
        val title = inputData.getString(DvrRecorderService.EXTRA_TITLE) ?: "Scheduled Recording"
        val serviceIntent = Intent(applicationContext, DvrRecorderService::class.java).apply {
            action = DvrRecorderService.ACTION_START_RECORDING
            putExtra(DvrRecorderService.EXTRA_RECORDING_KEY, inputData.getString(DvrRecorderService.EXTRA_RECORDING_KEY))
            putExtra(DvrRecorderService.EXTRA_TITLE, title)
            putExtra(DvrRecorderService.EXTRA_CHANNEL_NAME, inputData.getString(DvrRecorderService.EXTRA_CHANNEL_NAME))
            putExtra(DvrRecorderService.EXTRA_STREAM_URL, inputData.getString(DvrRecorderService.EXTRA_STREAM_URL))
            putExtra(DvrRecorderService.EXTRA_STREAM_ID, inputData.getInt(DvrRecorderService.EXTRA_STREAM_ID, -1))
            putExtra(DvrRecorderService.EXTRA_IS_LIVE, inputData.getBoolean(DvrRecorderService.EXTRA_IS_LIVE, false))
            putExtra(DvrRecorderService.EXTRA_DURATION_MS, inputData.getLong(DvrRecorderService.EXTRA_DURATION_MS, 3600000L))
            putExtra(DvrRecorderService.EXTRA_MEDIA_TYPE, inputData.getString(DvrRecorderService.EXTRA_MEDIA_TYPE))
            putExtra(DvrRecorderService.EXTRA_SERIES_RULE_ID, inputData.getString(DvrRecorderService.EXTRA_SERIES_RULE_ID))
            putExtra(DvrRecorderService.EXTRA_KEEP_POLICY, inputData.getString(DvrRecorderService.EXTRA_KEEP_POLICY))
            putExtra(DvrRecorderService.EXTRA_KEEP_COUNT, inputData.getInt(DvrRecorderService.EXTRA_KEEP_COUNT, 5))
            putExtra(DvrRecorderService.EXTRA_TOKEN, com.frank.cleantvplayer.data.AuthRepository(applicationContext).token)
        }
        return try {
            ContextCompat.startForegroundService(applicationContext, serviceIntent)
            Result.success()
        } catch (_: Exception) {
            postExactAlarmNotification(title)
            Result.failure()
        }
    }

    private fun ensureProgressChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                PROGRESS_CHANNEL_ID,
                "DVR & Downloads",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }
    }

    private fun ensureAlertsChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = applicationContext.getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                ALERTS_CHANNEL_ID,
                "DVR Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "High-priority alerts for blocked or skipped DVR timers"
            }
            manager.createNotificationChannel(channel)
        }
    }

    private fun postExactAlarmNotification(title: String) {
        if (!ReminderNotificationManager.areNotificationsEnabled(applicationContext)) return
        ensureAlertsChannel()
        val manager = applicationContext.getSystemService(NotificationManager::class.java)

        val tapIntent = resolveExactAlarmSettingsIntent(applicationContext)
        val tapPi = PendingIntent.getActivity(
            applicationContext,
            EXACT_ALARM_WARNING_NOTIFICATION_ID,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notif = NotificationCompat.Builder(applicationContext, ALERTS_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Scheduled DVR skipped: $title")
            .setContentText("Tap to enable Exact Alarms for DaoTV so background DVR recordings can start.")
            .setContentIntent(tapPi)
            .setAutoCancel(true)
            .build()
        manager.notify(EXACT_ALARM_WARNING_NOTIFICATION_ID, notif)
    }
}
