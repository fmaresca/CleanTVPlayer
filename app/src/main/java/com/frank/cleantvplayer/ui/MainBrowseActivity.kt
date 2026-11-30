package com.frank.cleantvplayer.ui

import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.databinding.ActivityBrowseBinding

class MainBrowseActivity : FragmentActivity() {
    private lateinit var binding: ActivityBrowseBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val isTv = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        if (isTv) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        binding = ActivityBrowseBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.browse_fragment_container, MainBrowseFragment())
                .commit()
        }

        if (!isTv) {
            binding.phoneNavBar.visibility = View.VISIBLE
            setupPhoneNavPills()
        }
    }

    private fun setupPhoneNavPills() {
        val pills = listOf(
            binding.navPillHome to "home",
            binding.navPillMovies to "movies",
            binding.navPillSeries to "series",
            binding.navPillLive to "live",
            binding.navPillDvr to "dvr",
            binding.navPillSettings to "settings"
        )

        pills.forEach { (button, tag) ->
            button.setOnClickListener {
                pills.forEach { (btn, _) ->
                    btn.backgroundTintList = ContextCompat.getColorStateList(this, R.color.card_background)
                    btn.setTextColor(ContextCompat.getColor(this, R.color.text_white))
                }
                button.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_gold)
                button.setTextColor(ContextCompat.getColor(this, R.color.primary_dark))

                val frag = supportFragmentManager.findFragmentById(R.id.browse_fragment_container) as? MainBrowseFragment
                frag?.scrollToCategory(tag)
            }
        }
    }
}
