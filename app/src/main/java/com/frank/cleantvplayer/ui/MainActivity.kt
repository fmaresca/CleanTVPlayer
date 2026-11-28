package com.frank.cleantvplayer.ui

import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.dvr.RetentionCleaner
import com.frank.cleantvplayer.dvr.RetentionWorker

class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 7-day automatic retention policy check & periodic work scheduling
        RetentionCleaner.purgeExpiredFiles(this)
        RetentionWorker.schedule(this)

        // Prune resume positions older than 30 days
        PlaybackPositionRepository.getInstance(this).pruneOldEntries()

        val authRepository = AuthRepository(this)
        if (authRepository.isLoggedIn()) {
            startActivity(Intent(this, MainBrowseActivity::class.java))
        } else {
            startActivity(Intent(this, LoginActivity::class.java))
        }
        finish()
    }
}
