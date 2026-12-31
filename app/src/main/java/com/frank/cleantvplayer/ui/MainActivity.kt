package com.frank.cleantvplayer.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.dvr.RetentionCleaner
import com.frank.cleantvplayer.dvr.RetentionWorker
import com.frank.cleantvplayer.ui.phone.PhoneHomeActivity
import com.frank.cleantvplayer.util.DeviceModeManager
import kotlinx.coroutines.launch

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val isTv = DeviceModeManager.isTv(this)
        if (isTv) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        // 7-day automatic retention policy check & periodic work scheduling (dispatched to IO thread)
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
            // Belt-and-braces: ensure dormant Cloud DVR WorkManager jobs stay cancelled
            runCatching {
                val wm = androidx.work.WorkManager.getInstance(applicationContext)
                wm.cancelUniqueWork("daotv_cloud_upload_resume")
                wm.cancelUniqueWork("daotv_cloud_auto_backup")
            }
            RetentionCleaner.purgeExpiredFiles(applicationContext)
            RetentionWorker.schedule(applicationContext)
            com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.loadHealthCache(applicationContext)
            com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.loadLastGoodCache(applicationContext)
            com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.scheduleWeeklyRefresh(applicationContext)
        com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.enqueueMasterRefreshIfStale(applicationContext)
            PlaybackPositionRepository.getInstance(applicationContext).pruneOldEntries()
        }

        val authRepository = AuthRepository(this)
        if (authRepository.isLoggedIn()) {
            if (isTv) {
                com.frank.cleantvplayer.tv.HomeScreenSyncWorker.schedule(applicationContext)
                if (!com.frank.cleantvplayer.util.FallbackPreferences.isHomeScreenChannelsEnabled(applicationContext)) {
                    com.frank.cleantvplayer.tv.HomeScreenSyncManager.syncIfHmacUpgradeNeeded(applicationContext)
                } else if (com.frank.cleantvplayer.tv.HomeScreenSyncManager.isHmacUpgradePending(applicationContext)) {
                    com.frank.cleantvplayer.tv.HomeScreenSyncManager.syncIfHmacUpgradeNeeded(applicationContext)
                } else {
                    com.frank.cleantvplayer.tv.HomeScreenSyncManager.triggerSync(applicationContext, "startup")
                }
            }
            val targetClass = if (isTv) MainBrowseActivity::class.java else PhoneHomeActivity::class.java
            startActivity(Intent(this, targetClass))
        } else {
            startActivity(Intent(this, LoginActivity::class.java))
        }
        finish()
    }
}
