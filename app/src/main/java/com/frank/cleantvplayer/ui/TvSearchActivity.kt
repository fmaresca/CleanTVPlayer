package com.frank.cleantvplayer.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.frank.cleantvplayer.R

class TvSearchActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.search_fragment_container, TvSearchFragment())
                .commit()
        }
    }
}
