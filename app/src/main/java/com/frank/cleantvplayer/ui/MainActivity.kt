package com.frank.cleantvplayer.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.dvr.RetentionCleaner
import com.frank.cleantvplayer.dvr.RetentionWorker

class MainActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 7-day automatic retention policy check & periodic work scheduling
        RetentionCleaner.purgeExpiredFiles(this)
        RetentionWorker.schedule(this)

        val authRepository = AuthRepository(this)
        if (authRepository.isLoggedIn()) {
            startActivity(Intent(this, MainBrowseActivity::class.java))
        } else {
            startActivity(Intent(this, LoginActivity::class.java))
        }
        finish()
    }
}
