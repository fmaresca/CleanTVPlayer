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
        if (recordingKey.isNullOrBlank()) {
            android.util.Log.w("DaoTV_DvrAlarm", "Ignoring alarm without extra_recording_key")
            return
        }
        val storedJob = DvrScheduler.findJobByKey(context, recordingKey)
        if (storedJob == null || storedJob.status != DvrScheduler.JobStatus.SCHEDULED) {
            android.util.Log.w(
                "DaoTV_DvrAlarm",
                "Ignoring alarm for missing or non-SCHEDULED job: $recordingKey (status=${storedJob?.status})"
            )
            return
        }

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

        val title = storedJob.title
        val channelName = storedJob.channelName
        val streamUrl = storedJob.streamUrl
        val streamId = storedJob.streamId
        val isLive = storedJob.isLive
        val durationMs = storedJob.effectiveDurationMs
        val mediaType = storedJob.mediaType
        val seriesRuleId = storedJob.seriesRuleId
        val keepPolicy = storedJob.keepPolicy.name
        val keepCount = storedJob.keepCount

        val serviceIntent = Intent(context, DvrRecorderService::class.java).apply {
            action = DvrRecorderService.ACTION_START_RECORDING
            putExtra(DvrRecorderService.EXTRA_RECORDING_KEY, storedJob.recordingKey)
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
        val tapIntent = DvrFallbackWorker.resolveExactAlarmSettingsIntent(context)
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
