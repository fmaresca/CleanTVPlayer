package com.frank.cleantvplayer.dvr

import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import com.frank.cleantvplayer.ui.DvrSchedulerActivity
import com.frank.cleantvplayer.util.FallbackPreferences
import com.frank.cleantvplayer.util.ReminderNotificationManager

class DvrAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!FallbackPreferences.isDvrEnabled(context)) return

        val recordingKey = intent.getStringExtra(DvrScheduler.EXTRA_RECORDING_KEY)
        val storedJob = recordingKey?.let { DvrScheduler.findJobByKey(context, it) }

        if (storedJob != null) {
            if (storedJob.recurrence != DvrScheduler.Recurrence.ONCE) {
                val nextStart = DvrScheduler.computeNextOccurrenceMs(
                    storedJob.startEpochMs,
                    storedJob.recurrence,
                    storedJob.daysOfWeek,
                    System.currentTimeMillis()
                )
                if (nextStart != null) {
                    val nextKey = "${storedJob.title}|${storedJob.streamId}|$nextStart"
                    DvrScheduler.scheduleJob(
                        context,
                        storedJob.copy(
                            recordingKey = nextKey,
                            id = nextKey,
                            startEpochMs = nextStart,
                            status = DvrScheduler.JobStatus.SCHEDULED
                        ),
                        allowInexact = true
                    )
                }
            }
            DvrScheduler.removeScheduledJob(context, storedJob.recordingKey)
        } else if (recordingKey != null) {
            DvrScheduler.removeScheduledJob(context, recordingKey)
        }

        val title = intent.getStringExtra(DvrRecorderService.EXTRA_TITLE) ?: storedJob?.title ?: "Untitled"
        val channelName = intent.getStringExtra(DvrRecorderService.EXTRA_CHANNEL_NAME) ?: storedJob?.channelName
        val streamUrl = intent.getStringExtra(DvrRecorderService.EXTRA_STREAM_URL) ?: storedJob?.streamUrl
        val streamId = intent.getIntExtra(DvrRecorderService.EXTRA_STREAM_ID, storedJob?.streamId ?: -1)
        val isLive = intent.getBooleanExtra(DvrRecorderService.EXTRA_IS_LIVE, storedJob?.isLive ?: false)
        val durationMs = intent.getLongExtra(DvrRecorderService.EXTRA_DURATION_MS, storedJob?.effectiveDurationMs ?: 3600000L)
        val mediaType = intent.getStringExtra(DvrRecorderService.EXTRA_MEDIA_TYPE) ?: storedJob?.mediaType
        val seriesRuleId = intent.getStringExtra(DvrRecorderService.EXTRA_SERIES_RULE_ID) ?: storedJob?.seriesRuleId
        val keepPolicy = intent.getStringExtra(DvrRecorderService.EXTRA_KEEP_POLICY) ?: storedJob?.keepPolicy?.name
        val keepCount = intent.getIntExtra(DvrRecorderService.EXTRA_KEEP_COUNT, storedJob?.keepCount ?: 5)
        val token = intent.getStringExtra(DvrRecorderService.EXTRA_TOKEN)

        val serviceIntent = Intent(context, DvrRecorderService::class.java).apply {
            action = DvrRecorderService.ACTION_START_RECORDING
            putExtra(DvrRecorderService.EXTRA_RECORDING_KEY, recordingKey ?: "$title|$streamId|${System.currentTimeMillis()}")
            putExtra(DvrRecorderService.EXTRA_TITLE, title)
            putExtra(DvrRecorderService.EXTRA_CHANNEL_NAME, channelName)
            putExtra(DvrRecorderService.EXTRA_STREAM_URL, streamUrl)
            putExtra(DvrRecorderService.EXTRA_STREAM_ID, streamId)
            putExtra(DvrRecorderService.EXTRA_IS_LIVE, isLive)
            putExtra(DvrRecorderService.EXTRA_DURATION_MS, durationMs)
            putExtra(DvrRecorderService.EXTRA_MEDIA_TYPE, mediaType)
            putExtra(DvrRecorderService.EXTRA_SERIES_RULE_ID, seriesRuleId)
            putExtra(DvrRecorderService.EXTRA_KEEP_POLICY, keepPolicy)
            putExtra(DvrRecorderService.EXTRA_KEEP_COUNT, keepCount)
            putExtra(DvrRecorderService.EXTRA_TOKEN, token)
        }

        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (e: Exception) {
            val isFgsBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                e is ForegroundServiceStartNotAllowedException
            try {
                val inputData = Data.Builder()
                    .putString(DvrRecorderService.EXTRA_RECORDING_KEY, recordingKey)
                    .putString(DvrRecorderService.EXTRA_TITLE, title)
                    .putString(DvrRecorderService.EXTRA_CHANNEL_NAME, channelName)
                    .putString(DvrRecorderService.EXTRA_STREAM_URL, streamUrl)
                    .putInt(DvrRecorderService.EXTRA_STREAM_ID, streamId)
                    .putBoolean(DvrRecorderService.EXTRA_IS_LIVE, isLive)
                    .putLong(DvrRecorderService.EXTRA_DURATION_MS, durationMs)
                    .putString(DvrRecorderService.EXTRA_MEDIA_TYPE, mediaType)
                    .putString(DvrRecorderService.EXTRA_SERIES_RULE_ID, seriesRuleId)
                    .putString(DvrRecorderService.EXTRA_KEEP_POLICY, keepPolicy)
                    .putInt(DvrRecorderService.EXTRA_KEEP_COUNT, keepCount)
                    .putString(DvrRecorderService.EXTRA_TOKEN, token)
                    .build()
                val workRequest = OneTimeWorkRequestBuilder<DvrFallbackWorker>()
                    .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                    .setInputData(inputData)
                    .build()
                WorkManager.getInstance(context).enqueue(workRequest)
            } catch (_: Exception) {
                if (isFgsBlocked) {
                    notifyExactAlarmNeeded(context, title)
                }
            }
        }
    }

    private fun notifyExactAlarmNeeded(context: Context, title: String) {
        if (!ReminderNotificationManager.areNotificationsEnabled(context)) return
        val channelId = "dvr_alerts_channel"
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "DVR Alerts",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "High-priority alerts for blocked or skipped DVR timers"
            }
            manager.createNotificationChannel(channel)
        }
        val tapIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(context, DvrSchedulerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        val tapPi = PendingIntent.getActivity(
            context,
            2003,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle("Scheduled DVR blocked: $title")
            .setContentText("Tap to enable Exact Alarms for DaoTV so scheduled recordings can start.")
            .setContentIntent(tapPi)
            .setAutoCancel(true)
            .build()
        manager.notify(2003, notif)
    }
}
