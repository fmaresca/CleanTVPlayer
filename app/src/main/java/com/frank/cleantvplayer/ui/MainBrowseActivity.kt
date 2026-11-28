package com.frank.cleantvplayer.ui

import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import com.frank.cleantvplayer.R

class MainBrowseActivity : FragmentActivity() {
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
