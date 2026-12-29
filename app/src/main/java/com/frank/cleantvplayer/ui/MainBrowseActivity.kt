package com.frank.cleantvplayer.ui

import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.databinding.ActivityBrowseBinding
import com.frank.cleantvplayer.util.DeviceModeManager

class MainBrowseActivity : FragmentActivity() {
    private lateinit var binding: ActivityBrowseBinding
    private var navRailAdapter: TvNavRailAdapter? = null
    private var lastFocusedRailPosition: Int = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        com.frank.cleantvplayer.util.LocalCrashCapture.install(this)
        com.frank.cleantvplayer.util.LocalCrashCapture.maybePromptCrashReport(this)

        val isTv = DeviceModeManager.isTv(this)
        if (isTv) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        // F4: TV parity with PhoneHomeActivity — refresh iptv-org metadata cache off UI thread.
        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                com.frank.cleantvplayer.data.IptvOrgMetadataEnricher.refreshIfStale(applicationContext)
            }
        }

        binding = ActivityBrowseBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.frank.cleantvplayer.util.PlayerUxPreferences.applyOverscanPadding(this, binding.root)

        supportFragmentManager.addFragmentOnAttachListener { _, fragment ->
            if (fragment is MainBrowseFragment) {
                wireFragmentCallbacks(fragment)
            }
        }

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.browse_fragment_container, MainBrowseFragment())
                .commit()
        } else {
            val existing = supportFragmentManager.findFragmentById(R.id.browse_fragment_container) as? MainBrowseFragment
            if (existing != null) {
                wireFragmentCallbacks(existing)
            }
        }

        if (isTv) {
            binding.phoneNavBar.visibility = View.GONE
            binding.tvNavRailContainer.visibility = View.VISIBLE
            setupTvNavRail()
            setupTvBackNavigation()
        } else {
            binding.tvNavRailContainer.visibility = View.GONE
            binding.phoneNavBar.visibility = View.VISIBLE
            setupPhoneNavPills()
        }
        com.frank.cleantvplayer.util.BugReportHelper.flushPendingReports(this)
        com.frank.cleantvplayer.util.BugReportHelper.registerAutoFlushOnReconnect(this)
    }

    private fun wireFragmentCallbacks(fragment: MainBrowseFragment) {
        fragment.onLeftEdgeDpadLeft = {
            focusNavRail()
        }
        fragment.shouldPreserveRailFocus = {
            isNavRailFocused()
        }
        fragment.onRestoreRailFocus = {
            focusNavRail()
        }
    }

    private fun setupTvNavRail() {
        val adapter = TvNavRailAdapter(
            onItemClicked = { item ->
                val frag = supportFragmentManager.findFragmentById(R.id.browse_fragment_container) as? MainBrowseFragment
                when (item.actionType) {
                    TvNavActionType.BROWSE_CATEGORY -> frag?.scrollToCategory(item.target)
                    TvNavActionType.MENU_ACTION -> frag?.performMenuAction(item.target)
                }
            },
            onItemFocused = { pos, _ ->
                lastFocusedRailPosition = pos
            },
            onMoveFocusRight = {
                val frag = supportFragmentManager.findFragmentById(R.id.browse_fragment_container) as? MainBrowseFragment
                frag?.focusContentPane()
            }
        )
        navRailAdapter = adapter
        lastFocusedRailPosition = adapter.findFirstFocusablePosition()

        binding.tvNavRecyclerView.apply {
            layoutManager = LinearLayoutManager(this@MainBrowseActivity, RecyclerView.VERTICAL, false)
            this.adapter = adapter
            itemAnimator = null
        }

        binding.tvNavVersionFooter.apply {
            text = com.frank.cleantvplayer.util.AppVersionHelper.formatVersionLabel(this@MainBrowseActivity)
            setOnFocusChangeListener { v, hasFocus ->
                setTextColor(
                    ContextCompat.getColor(
                        this@MainBrowseActivity,
                        if (hasFocus) R.color.accent_gold else R.color.text_muted
                    )
                )
                v.setBackgroundColor(if (hasFocus) 0x26FFD54F else 0x00000000)
            }
            setOnClickListener {
                com.frank.cleantvplayer.util.AppVersionHelper.showBuildDetailsDialog(
                    this@MainBrowseActivity,
                    isPhone = false
                )
            }
            setOnLongClickListener {
                com.frank.cleantvplayer.util.AppVersionHelper.showBuildDetailsDialog(
                    this@MainBrowseActivity,
                    isPhone = false
                )
                true
            }
            setOnKeyListener { _, keyCode, event ->
                if (event.action == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    val frag = supportFragmentManager.findFragmentById(R.id.browse_fragment_container) as? MainBrowseFragment
                    frag?.focusContentPane()
                    true
                } else {
                    false
                }
            }
        }
    }

    private fun setupTvBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (DeviceModeManager.isTv(this@MainBrowseActivity) && !isNavRailFocused()) {
                    val frag = supportFragmentManager.findFragmentById(R.id.browse_fragment_container) as? MainBrowseFragment
                    frag?.captureContentFocusState()
                    if (focusNavRail()) {
                        return
                    }
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::binding.isInitialized) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_SEARCH) {
            val frag = supportFragmentManager.findFragmentById(R.id.browse_fragment_container) as? MainBrowseFragment
            val cat = frag?.getCurrentSelectedSearchCategory()
                ?: com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_EVERYTHING
            startActivity(
                com.frank.cleantvplayer.ui.search.ScopedSearchActivity.createIntent(this, cat)
            )
            return true
        }
        if (DeviceModeManager.isTv(this) &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.repeatCount == 0 &&
            event.keyCode == KeyEvent.KEYCODE_BACK &&
            !isNavRailFocused()
        ) {
            val frag = supportFragmentManager.findFragmentById(R.id.browse_fragment_container) as? MainBrowseFragment
            frag?.captureContentFocusState()
            if (focusNavRail()) {
                return true
            }
        }
        if (DeviceModeManager.isTv(this) &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_GUIDE
        ) {
            val frag = supportFragmentManager.findFragmentById(R.id.browse_fragment_container) as? MainBrowseFragment
            LiveGuideNavigator.openCategories(this) { frag?.captureContentFocusState() }
            return true
        }
        if (DeviceModeManager.isTv(this) &&
            event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT &&
            !isNavRailFocused()
        ) {
            val focused = currentFocus
            if (focused != null && isDescendantOf(focused, binding.browseFragmentContainer)) {
                val frag = supportFragmentManager.findFragmentById(R.id.browse_fragment_container) as? MainBrowseFragment
                if (frag?.isAtLeftEdgeOrTitle() == true) {
                    frag.captureContentFocusState()
                    if (focusNavRail()) {
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isDescendantOf(child: View, ancestor: View): Boolean {
        var current: View? = child
        while (current != null) {
            if (current === ancestor) return true
            current = current.parent as? View
        }
        return false
    }

    private fun isNavRailFocused(): Boolean {
        return binding.tvNavRailContainer.visibility == View.VISIBLE &&
            (binding.tvNavRailContainer.hasFocus() || binding.tvNavRecyclerView.hasFocus())
    }

    private fun focusNavRail(): Boolean {
        if (binding.tvNavRailContainer.visibility != View.VISIBLE) return false
        val recycler = binding.tvNavRecyclerView
        val adapter = navRailAdapter ?: return recycler.requestFocus()
        val targetPos = lastFocusedRailPosition.coerceIn(
            adapter.findFirstFocusablePosition(),
            adapter.findLastFocusablePosition()
        )
        val vh = recycler.findViewHolderForAdapterPosition(targetPos)
        if (vh != null && vh.itemView.requestFocus()) {
            return true
        }
        recycler.scrollToPosition(targetPos)
        recycler.post {
            recycler.findViewHolderForAdapterPosition(targetPos)?.itemView?.requestFocus()
        }
        return true
    }

    override fun onResume() {
        super.onResume()
        com.frank.cleantvplayer.update.AppUpdateChecker.resumePendingInstallIfPermitted(this, lifecycleScope)
        com.frank.cleantvplayer.update.AppUpdateChecker.showPendingUpdateIfReady(this, lifecycleScope)
        com.frank.cleantvplayer.update.AppUpdateChecker.checkForUpdates(this, lifecycleScope, manual = false)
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
