package com.frank.cleantvplayer.dvr

import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.frank.cleantvplayer.data.AuthRepository
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object DvrScheduler {
    private const val PREFS_DVR = "viutv_dvr_schedules"

    // F13: Configurable recording padding (default: 2 min pre-padding, 5 min post-padding)
    const val PRE_PADDING_MS = 2 * 60 * 1000L // 2 minutes
    const val POST_PADDING_MS = 5 * 60 * 1000L // 5 minutes

    fun showScheduleDialog(
        activity: Activity,
        title: String,
        streamUrl: String?,
        streamId: Int,
        isLive: Boolean,
        defaultStartEpochMs: Long = System.currentTimeMillis(),
        defaultDurationMs: Long = 3600000L // 1 hour default
    ) {
        val options = arrayOf(
            "Record Now (30 Minutes)",
            "Record Now (1 Hour)",
            "Record Now (2 Hours)",
            "Schedule with Padding (+2m pre, +5m post)",
            "Schedule Exact Time (${defaultDurationMs / 60000} Min)",
            "Cancel"
        )

        AlertDialog.Builder(activity)
            .setTitle("DVR: $title")
            .setItems(options) { dialog, which ->
                when (which) {
                    0 -> startImmediateRecording(activity, title, streamUrl, streamId, isLive, 30 * 60 * 1000L)
                    1 -> startImmediateRecording(activity, title, streamUrl, streamId, isLive, 60 * 60 * 1000L)
                    2 -> startImmediateRecording(activity, title, streamUrl, streamId, isLive, 120 * 60 * 1000L)
                    3 -> scheduleFutureRecording(
                        activity,
                        title,
                        streamUrl,
                        streamId,
                        isLive,
                        defaultStartEpochMs - PRE_PADDING_MS,
                        defaultDurationMs + PRE_PADDING_MS + POST_PADDING_MS
                    )
                    4 -> scheduleFutureRecording(
                        activity,
                        title,
                        streamUrl,
                        streamId,
                        isLive,
                        defaultStartEpochMs,
                        defaultDurationMs
                    )
                    else -> dialog.dismiss()
                }
            }
            .show()
    }

    fun scheduleSeries(
        context: Context,
        seriesTitle: String,
        streamUrl: String?,
        streamId: Int,
        matchingStartTimes: List<Pair<Long, Long>> // List of Pair(startEpochMs, durationMs)
    ): Int {
        var count = 0
        matchingStartTimes.forEach { (startEpochMs, durationMs) ->
            if (startEpochMs > System.currentTimeMillis()) {
                scheduleFutureRecording(
                    context,
                    seriesTitle,
                    streamUrl,
                    streamId,
                    true,
                    startEpochMs - PRE_PADDING_MS,
                    durationMs + PRE_PADDING_MS + POST_PADDING_MS
                )
                count++
            }
        }
        return count
    }

    private fun startImmediateRecording(
        context: Context,
        title: String,
        streamUrl: String?,
        streamId: Int,
        isLive: Boolean,
        durationMs: Long
    ) {
        val intent = Intent(context, DvrRecorderService::class.java).apply {
            action = DvrRecorderService.ACTION_START_RECORDING
            putExtra(DvrRecorderService.EXTRA_TITLE, title)
            putExtra(DvrRecorderService.EXTRA_STREAM_URL, streamUrl)
            putExtra(DvrRecorderService.EXTRA_STREAM_ID, streamId)
            putExtra(DvrRecorderService.EXTRA_IS_LIVE, isLive)
            putExtra(DvrRecorderService.EXTRA_DURATION_MS, durationMs)
            putExtra(DvrRecorderService.EXTRA_TOKEN, AuthRepository(context).token)
        }
        androidx.core.content.ContextCompat.startForegroundService(context, intent)
        Toast.makeText(context, "Started recording: $title", Toast.LENGTH_SHORT).show()
    }

    private fun scheduleFutureRecording(
        context: Context,
        title: String,
        streamUrl: String?,
        streamId: Int,
        isLive: Boolean,
        startEpochMs: Long,
        durationMs: Long
    ) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val requestCode = (System.currentTimeMillis() % 100000).toInt()

        val intent = Intent(context, DvrAlarmReceiver::class.java).apply {
            putExtra(DvrRecorderService.EXTRA_TITLE, title)
            putExtra(DvrRecorderService.EXTRA_STREAM_URL, streamUrl)
            putExtra(DvrRecorderService.EXTRA_STREAM_ID, streamId)
            putExtra(DvrRecorderService.EXTRA_IS_LIVE, isLive)
            putExtra(DvrRecorderService.EXTRA_DURATION_MS, durationMs)
            putExtra(DvrRecorderService.EXTRA_TOKEN, AuthRepository(context).token)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val triggerAtMs = if (startEpochMs > System.currentTimeMillis()) startEpochMs else System.currentTimeMillis()

        try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(triggerAtMs))
            Toast.makeText(context, "DVR Scheduled for $timeStr: $title", Toast.LENGTH_LONG).show()
        } catch (e: SecurityException) {
            Toast.makeText(context, "Permission error scheduling exact alarm: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }
}
