package com.frank.cleantvplayer.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.MediaItem

class VideoDetailsActivity : FragmentActivity() {
    companion object {
        const val EXTRA_MEDIA_ITEM = "extra_media_item"
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val isTv = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        if (isTv) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        setContentView(R.layout.activity_details)

        if (savedInstanceState == null) {
            val mediaItem = androidx.core.content.IntentCompat.getSerializableExtra(
                intent,
                EXTRA_MEDIA_ITEM,
                MediaItem::class.java
            )
            val fragment = VideoDetailsFragment.newInstance(mediaItem)
            supportFragmentManager.beginTransaction()
                .replace(R.id.details_fragment_container, fragment)
                .commit()
        }
    }
}
