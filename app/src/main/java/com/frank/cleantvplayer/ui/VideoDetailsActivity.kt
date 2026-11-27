package com.frank.cleantvplayer.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.MediaItem

class VideoDetailsActivity : AppCompatActivity() {
    companion object {
        const val EXTRA_MEDIA_ITEM = "extra_media_item"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_details)

        if (savedInstanceState == null) {
            val mediaItem = intent.getSerializableExtra(EXTRA_MEDIA_ITEM) as? MediaItem
            val fragment = VideoDetailsFragment.newInstance(mediaItem)
            supportFragmentManager.beginTransaction()
                .replace(R.id.details_fragment_container, fragment)
                .commit()
        }
    }
}
