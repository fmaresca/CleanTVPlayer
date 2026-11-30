package com.frank.cleantvplayer.tv

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.frank.cleantvplayer.util.DeviceModeManager

class HomeScreenBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            if (DeviceModeManager.isTv(context)) {
                HomeScreenSyncWorker.schedule(context)
                HomeScreenSyncManager.triggerSync(context.applicationContext, "boot_completed")
            }
        }
    }
}
