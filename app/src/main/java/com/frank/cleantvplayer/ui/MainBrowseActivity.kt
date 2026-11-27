package com.frank.cleantvplayer.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.frank.cleantvplayer.R

class MainBrowseActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browse)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.browse_fragment_container, MainBrowseFragment())
                .commit()
        }
    }
}
