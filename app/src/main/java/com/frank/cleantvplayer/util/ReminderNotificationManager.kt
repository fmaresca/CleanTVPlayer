package com.frank.cleantvplayer.util

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.ReminderItem
import com.frank.cleantvplayer.data.ReminderRepository
import com.frank.cleantvplayer.ui.PlaybackActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ReminderNotificationManager {

    private const val CHANNEL_ID = "epg_reminders"
    private const val CHANNEL_NAME = "EPG Reminders"

    private fun buildAlarmPendingIntent(context: Context, reminderId: String): PendingIntent {
        val intent = Intent(context, ReminderAlarmReceiver::class.java).apply {
            action = ReminderAlarmReceiver.ACTION_REMINDER_ALARM
            putExtra(ReminderAlarmReceiver.EXTRA_REMINDER_ID, reminderId)
        }
        return PendingIntent.getBroadcast(
            context,
            reminderId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun scheduleReminderAlarm(context: Context, reminder: ReminderItem) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = buildAlarmPendingIntent(context, reminder.id)
        val triggerAtMs = (reminder.startEpochMs - ReminderRepository.LEAD_TIME_MS)
            .coerceAtLeast(System.currentTimeMillis())

        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
        if (!canExact) {
            try {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            } catch (_: Exception) {
            }
            if (context is Activity && !context.isFinishing && !context.isDestroyed) {
                AlertDialog.Builder(context)
                    .setTitle("Exact Alarm Permission")
                    .setMessage("Exact alarms are disabled for DaoTV. Allow exact alarms in Settings for on-time EPG reminders.")
                    .setPositiveButton("Open Settings") { _, _ ->
                        try {
                            val settingsIntent = Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                data = android.net.Uri.parse("package:${context.packageName}")
                            }
                            context.startActivity(settingsIntent)
                        } catch (_: Exception) {}
                    }
                    .setNegativeButton("OK", null)
                    .show()
            }
            return
        }

        try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
        } catch (_: SecurityException) {
            try {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            } catch (_: Exception) {
            }
        }
    }

    fun cancelReminderAlarm(context: Context, reminderId: String) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pendingIntent = buildAlarmPendingIntent(context, reminderId)
        alarmManager.cancel(pendingIntent)
        pendingIntent.cancel()

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(reminderId.hashCode())
    }

    private const val PREFS_REMINDER_UI = "daotv_reminder_prefs"
    private const val KEY_PERMISSION_ASKED = "notification_permission_asked"

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun areNotificationsEnabled(context: Context): Boolean {
        return hasNotificationPermission(context) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun shouldRequestNotificationPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (hasNotificationPermission(context)) return false
        val prefs = context.getSharedPreferences(PREFS_REMINDER_UI, Context.MODE_PRIVATE)
        return !prefs.getBoolean(KEY_PERMISSION_ASKED, false)
    }

    fun markNotificationPermissionAsked(context: Context) {
        context.getSharedPreferences(PREFS_REMINDER_UI, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_PERMISSION_ASKED, true)
            .apply()
    }

    fun showSystemNotification(context: Context, reminder: ReminderItem): Boolean {
        if (!areNotificationsEnabled(context)) return false
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications for scheduled EPG programme reminders"
            }
            nm.createNotificationChannel(channel)
        }

        val launchIntent = Intent(context, PlaybackActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(PlaybackActivity.EXTRA_STREAM_ID, reminder.channelId.toIntOrNull() ?: -1)
            putExtra(PlaybackActivity.EXTRA_TITLE, reminder.channelName)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            reminder.id.hashCode(),
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(reminder.startEpochMs))
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(reminder.programTitle)
            .setContentText("${reminder.channelName} • Starts at $timeStr")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()

        return try {
            nm.notify(reminder.id.hashCode(), notification)
            true
        } catch (_: SecurityException) {
            false
        }
    }

    fun checkAndShowDueReminders(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val repo = ReminderRepository.getInstance(activity)
        val due = repo.getDueReminders()
        repo.cleanExpiredReminders()
        due.forEach { rem ->
            AlertDialog.Builder(activity)
                .setTitle("⏰ EPG Reminder")
                .setMessage("\"${rem.programTitle}\" is starting on ${rem.channelName}!")
                .setPositiveButton("Watch Now") { _, _ ->
                    val intent = Intent(activity, PlaybackActivity::class.java).apply {
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, rem.channelId.toIntOrNull() ?: -1)
                        putExtra(PlaybackActivity.EXTRA_TITLE, rem.channelName)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                    }
                    activity.startActivity(intent)
                }
                .setNegativeButton("Dismiss", null)
                .show()
        }
    }
}
