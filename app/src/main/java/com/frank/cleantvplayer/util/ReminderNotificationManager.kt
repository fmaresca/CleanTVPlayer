package com.frank.cleantvplayer.util

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import com.frank.cleantvplayer.data.ReminderRepository
import com.frank.cleantvplayer.ui.PlaybackActivity

object ReminderNotificationManager {
    fun checkAndShowDueReminders(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val repo = ReminderRepository.getInstance(activity)
        val due = repo.getDueReminders()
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
