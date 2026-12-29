package com.frank.cleantvplayer.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.frank.cleantvplayer.data.ReminderRepository
import com.frank.cleantvplayer.util.DeviceModeManager
import com.frank.cleantvplayer.util.ReminderNotificationManager

class HomeScreenBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val isBootOrUpdate = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        val isRescheduleTrigger = isBootOrUpdate ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"

        if (!isRescheduleTrigger) return

        if (isBootOrUpdate && DeviceModeManager.isTv(context)) {
            HomeScreenSyncWorker.schedule(context)
            val reason = if (HomeScreenSyncManager.isHmacUpgradePending(context)) {
                "HMAC v${HomeScreenSyncManager.CURRENT_HMAC_VERSION} upgrade"
            } else {
                action
            }
            HomeScreenSyncWorker.enqueueOneTimeBootSync(context.applicationContext, reason)
        }

        val now = System.currentTimeMillis()
        ReminderRepository.getInstance(context).getAllReminders()
            .filter { !it.notified && it.startEpochMs > now }
            .forEach { rem ->
                ReminderNotificationManager.scheduleReminderAlarm(context, rem)
            }

        com.frank.cleantvplayer.dvr.DvrScheduler.reschedulePendingAlarms(context)
        if (isBootOrUpdate) {
            com.frank.cleantvplayer.dvr.DvrSeriesSyncWorker.schedule(context)
            // Cloud DVR disabled in v1.55.0: cancel any lingering cloud WorkManager jobs on boot/upgrade
            val wm = androidx.work.WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork(com.frank.cleantvplayer.cloud.CloudUploadResumeWorker.UNIQUE_WORK_NAME)
            wm.cancelUniqueWork("daotv_cloud_auto_backup")
        }
    }
}
