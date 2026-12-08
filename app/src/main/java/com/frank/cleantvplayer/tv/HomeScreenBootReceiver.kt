package com.frank.cleantvplayer.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.frank.cleantvplayer.data.ReminderRepository
import com.frank.cleantvplayer.util.DeviceModeManager
import com.frank.cleantvplayer.util.ReminderNotificationManager

class HomeScreenBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            if (DeviceModeManager.isTv(context)) {
                HomeScreenSyncWorker.schedule(context)
                HomeScreenSyncManager.triggerSync(context.applicationContext, "boot_completed")
            }
            val now = System.currentTimeMillis()
            ReminderRepository.getInstance(context).getAllReminders()
                .filter { !it.notified && it.startEpochMs > now }
                .forEach { rem ->
                    ReminderNotificationManager.scheduleReminderAlarm(context, rem)
                }
            com.frank.cleantvplayer.dvr.DvrScheduler.reschedulePendingAlarms(context)
            com.frank.cleantvplayer.dvr.DvrSeriesSyncWorker.schedule(context)
        }
    }
}
