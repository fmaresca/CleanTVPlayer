package com.frank.cleantvplayer.util

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.frank.cleantvplayer.data.ReminderRepository

class ReminderAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val repo = ReminderRepository.getInstance(context)
        val reminderId = intent?.getStringExtra(EXTRA_REMINDER_ID)

        if (!reminderId.isNullOrBlank()) {
            val target = repo.getReminder(reminderId)
            if (target != null && !target.notified) {
                if (ReminderNotificationManager.showSystemNotification(context, target)) {
                    repo.markNotified(reminderId)
                }
            }
        }

        val due = repo.getDueReminders(markNotified = false)
        due.forEach { rem ->
            if (ReminderNotificationManager.showSystemNotification(context, rem)) {
                repo.markNotified(rem.id)
            }
        }
        repo.cleanExpiredReminders()
    }

    companion object {
        const val ACTION_REMINDER_ALARM = "com.frank.cleantvplayer.action.REMINDER_ALARM"
        const val EXTRA_REMINDER_ID = "extra_reminder_id"
    }
}
