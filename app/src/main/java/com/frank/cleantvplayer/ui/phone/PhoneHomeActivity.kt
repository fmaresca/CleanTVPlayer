package com.frank.cleantvplayer.ui.phone

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.MediaCategory
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.data.Tag
import com.frank.cleantvplayer.databinding.ActivityPhoneHomeBinding
import com.frank.cleantvplayer.databinding.ItemPhoneSectionBinding
import com.frank.cleantvplayer.dvr.DvrManager
import com.frank.cleantvplayer.ui.LoginActivity
import com.frank.cleantvplayer.ui.MainBrowseActivity
import com.frank.cleantvplayer.ui.PlaybackActivity
import com.frank.cleantvplayer.ui.VideoDetailsActivity
import com.frank.cleantvplayer.util.DeviceModeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhoneHomeActivity : FragmentActivity() {
    private lateinit var binding: ActivityPhoneHomeBinding
    private lateinit var apiClient: MediaApiClient
    private lateinit var authRepository: AuthRepository
    private lateinit var positionRepo: PlaybackPositionRepository

    // Section view holders
    private var favoriteLiveSectionBinding: ItemPhoneSectionBinding? = null
    private var liveSectionBinding: ItemPhoneSectionBinding? = null
    private var importedSectionBinding: ItemPhoneSectionBinding? = null
    private var favoritesSectionBinding: ItemPhoneSectionBinding? = null
    private var watchLaterSectionBinding: ItemPhoneSectionBinding? = null
    private var moviesSectionBinding: ItemPhoneSectionBinding? = null
    private var seriesSectionBinding: ItemPhoneSectionBinding? = null
    private var dvrSectionBinding: ItemPhoneSectionBinding? = null
    private var continueWatchingSectionBinding: ItemPhoneSectionBinding? = null
    private var portalCategoriesLoaded: List<MediaCategory> = emptyList()
    private var activePillTag: String = "all"
    private var pendingRestoreScrollY: Int = 0
    private var loadedLiveChannels: List<Channel> = emptyList()

    // Adapters
    private lateinit var favoriteLiveAdapter: PhoneChannelAdapter
    private lateinit var liveAdapter: PhoneChannelAdapter
    private lateinit var importedAdapter: PhoneImportedChannelAdapter
    private lateinit var favoritesAdapter: PhoneMediaAdapter
    private lateinit var watchLaterAdapter: PhoneMediaAdapter
    private lateinit var moviesAdapter: PhoneMediaAdapter
    private lateinit var seriesAdapter: PhoneMediaAdapter
    private lateinit var dvrAdapter: PhoneMediaAdapter
    private lateinit var continueWatchingAdapter: PhoneMediaAdapter

    private val exportSettingsLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val success = com.frank.cleantvplayer.util.SettingsBackupHelper.exportToUri(this, uri)
            Toast.makeText(this, if (success) "Backup exported successfully" else "Backup export failed", Toast.LENGTH_SHORT).show()
        }
    }

    private val importSettingsLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val success = com.frank.cleantvplayer.util.SettingsBackupHelper.importFromUri(this, uri)
            if (success) {
                Toast.makeText(this, "Backup restored successfully! Refreshing...", Toast.LENGTH_SHORT).show()
                loadAllData()
            } else {
                Toast.makeText(this, "Failed to restore backup (invalid file)", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedLowVisionMode = com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.isLowVisionModeEnabled(this)
        com.frank.cleantvplayer.util.LocalCrashCapture.install(this)
        com.frank.cleantvplayer.util.LocalCrashCapture.maybePromptCrashReport(this)
        lifecycleScope.launch(Dispatchers.IO) {
            com.frank.cleantvplayer.data.IptvOrgMetadataEnricher.refreshIfStale(this@PhoneHomeActivity)
        }
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        binding = ActivityPhoneHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.frank.cleantvplayer.util.WindowInsetsHelper.applyEdgeToEdge(
            this,
            binding.root,
            binding.phoneHeaderBar,
            binding.phoneScrollView
        )

        apiClient = MediaApiClient.getInstance(this)
        authRepository = AuthRepository(this)
        positionRepo = PlaybackPositionRepository.getInstance(this)

        if (savedInstanceState != null) {
            activePillTag = savedInstanceState.getString("state_active_pill", "all")
            pendingRestoreScrollY = savedInstanceState.getInt("state_scroll_y", 0)
        }

        setupTopBar()
        setupPills()
        initSections()
        binding.swipeRefreshPhoneHome.setColorSchemeColors(
            ContextCompat.getColor(this, R.color.accent_gold)
        )
        binding.swipeRefreshPhoneHome.setOnRefreshListener {
            loadAllData()
        }
        loadAllData()
        if (pendingRestoreScrollY > 0) {
            binding.phoneScrollView.post {
                binding.phoneScrollView.scrollTo(0, pendingRestoreScrollY)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("state_active_pill", activePillTag)
        outState.putInt("state_scroll_y", binding.phoneScrollView.scrollY)
    }

    private val favoritesChangeListener: () -> Unit = {
        if (!isFinishing && !isDestroyed && ::binding.isInitialized) {
            refreshFavoriteLive()
            refreshFavorites()
        }
    }

    private val bugReportVoiceLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        com.frank.cleantvplayer.util.BugReportHelper.handleVoiceResult(result)
    }

    private var appliedLowVisionMode: Boolean = false

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.wrapContext(newBase))
    }

    override fun onResume() {
        super.onResume()
        if (com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.isLowVisionModeEnabled(this) != appliedLowVisionMode) {
            recreate()
            return
        }
        refreshPhoneJumpBackIn()
        com.frank.cleantvplayer.util.BugReportHelper.flushPendingReports(this)
        com.frank.cleantvplayer.util.BugReportHelper.registerAutoFlushOnReconnect(this)
        com.frank.cleantvplayer.update.AppUpdateChecker.resumePendingInstallIfPermitted(this, lifecycleScope)
        com.frank.cleantvplayer.update.AppUpdateChecker.showPendingUpdateIfReady(this, lifecycleScope)
        com.frank.cleantvplayer.update.AppUpdateChecker.checkForUpdates(this, lifecycleScope, manual = false)
        if (authRepository.token.isNotBlank() && com.frank.cleantvplayer.data.EpgCategoryHelper.needsLaunchRefresh()) {
            lifecycleScope.launch(Dispatchers.IO) {
                com.frank.cleantvplayer.data.EpgCategoryHelper.preloadSnapshotIfEmpty(this@PhoneHomeActivity)
            }
            loadLiveChannels()
        }
        refreshContinueWatching()
        refreshFavoriteLive()
        refreshFavorites()
        refreshWatchLater()
        refreshDvr()
        refreshImportedChannels()
        com.frank.cleantvplayer.util.ReminderNotificationManager.checkAndShowDueReminders(this)
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        favRepo.addChangeListener(favoritesChangeListener)
        if (favRepo.hasPendingSync()) {
            lifecycleScope.launch(Dispatchers.IO) {
                favRepo.flushPendingSync(authRepository.token)
            }
        }
    }

    override fun onPause() {
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
            .removeChangeListener(favoritesChangeListener)
        super.onPause()
    }

    private fun setupTopBar() {
        try {
            com.frank.cleantvplayer.cast.CastManager.init(applicationContext)
            com.google.android.gms.cast.framework.CastButtonFactory.setUpMediaRouteButton(
                applicationContext,
                binding.mediaRouteButton
            )
        } catch (_: Exception) {
            binding.mediaRouteButton.visibility = View.GONE
        }

        binding.btnHamburger.setOnClickListener {
            showHamburgerMenuDialog()
        }

        binding.btnSearch.setOnClickListener {
            val cat = when (activePillTag) {
                "live" -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_LIVE
                "movies" -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_MOVIES
                "series" -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_SERIES
                "dvr" -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_DVR
                else -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_EVERYTHING
            }
            startActivity(
                com.frank.cleantvplayer.ui.search.ScopedSearchActivity.createIntent(this, cat)
            )
        }

        binding.btnEpg.setOnClickListener {
            com.frank.cleantvplayer.ui.LiveGuideNavigator.openCategories(this)
        }

        binding.btnSettings.setOnClickListener {
            showOptionsDialog()
        }
    }

    private fun setupPills() {
        val pills = listOf(
            binding.chipAll to "all",
            binding.chipLive to "live",
            binding.chipMovies to "movies",
            binding.chipSeries to "series",
            binding.chipDvr to "dvr",
            binding.chipOptions to "options"
        )

        pills.forEach { (button, tag) ->
            val isSelected = tag == activePillTag
            button.backgroundTintList = ContextCompat.getColorStateList(
                this,
                if (isSelected) R.color.accent_gold else R.color.card_background
            )
            button.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (isSelected) R.color.primary_dark else R.color.text_white
                )
            )
            button.setOnClickListener {
                activePillTag = tag
                pills.forEach { (btn, _) ->
                    btn.backgroundTintList = ContextCompat.getColorStateList(this, R.color.card_background)
                    btn.setTextColor(ContextCompat.getColor(this, R.color.text_white))
                }
                button.backgroundTintList = ContextCompat.getColorStateList(this, R.color.accent_gold)
                button.setTextColor(ContextCompat.getColor(this, R.color.primary_dark))

                scrollToTag(tag)
            }
        }
    }

    private fun scrollToTag(tag: String) {
        val targetView = when (tag) {
            "live" -> liveSectionBinding?.root
            "movies" -> if (moviesSectionBinding?.root?.visibility == View.VISIBLE) moviesSectionBinding?.root else binding.portalRowsContainer
            "series" -> if (seriesSectionBinding?.root?.visibility == View.VISIBLE) seriesSectionBinding?.root else binding.portalRowsContainer
            "dvr" -> dvrSectionBinding?.root
            "options" -> {
                showOptionsDialog()
                null
            }
            else -> binding.portalRowsContainer
        }

        targetView?.let { view ->
            binding.phoneScrollView.post {
                binding.phoneScrollView.smoothScrollTo(0, view.top)
            }
        }
    }

    private var phoneJumpBackInView: android.widget.TextView? = null

    private fun refreshPhoneJumpBackIn() {
        lifecycleScope.launch {
            val info = withContext(Dispatchers.IO) {
                val last = com.frank.cleantvplayer.data.JumpBackInStore.load(applicationContext) ?: return@withContext null
                val epgCh = com.frank.cleantvplayer.data.EpgCategoryHelper.getCachedGroups()
                    .asSequence()
                    .flatMap { it.channels.asSequence() }
                    .firstOrNull { (last.streamId > 0 && it.streamId == last.streamId) || (last.streamUrl != null && it.streamUrl == last.streamUrl) }
                val nowProg = epgCh?.let { com.frank.cleantvplayer.data.EpgSanitizer.currentProgram(it, System.currentTimeMillis()) }
                val subtitle = if (nowProg != null) {
                    val rem = com.frank.cleantvplayer.data.JumpBackInStore.formatRemaining(nowProg.endEpochMs, System.currentTimeMillis())
                    val pct = com.frank.cleantvplayer.data.JumpBackInStore.computeProgressPercent(nowProg.startEpochMs, nowProg.endEpochMs, System.currentTimeMillis())
                    "\n${nowProg.title} • $rem ($pct%)"
                } else ""
                last to subtitle
            }
            if (isFinishing || isDestroyed) return@launch
            val existing = phoneJumpBackInView
            if (info == null) {
                existing?.visibility = View.GONE
                return@launch
            }
            val (last, subtitle) = info
            val tv = existing ?: android.widget.TextView(this@PhoneHomeActivity).apply {
                setPadding(32, 22, 32, 22)
                setTextColor(ContextCompat.getColor(this@PhoneHomeActivity, R.color.accent_gold))
                setBackgroundColor(android.graphics.Color.parseColor("#182030"))
                textSize = 14f
                val lp = android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(24, 16, 24, 8) }
                binding.sectionsContainer.addView(this, 0, lp)
                phoneJumpBackInView = this
            }
            tv.text = "▶ Jump Back In: ${last.title}$subtitle"
            tv.visibility = View.VISIBLE
            tv.setOnClickListener {
                startActivity(Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                    putExtra(PlaybackActivity.EXTRA_TITLE, last.title)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, last.streamId)
                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, last.streamUrl)
                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                    if (!last.userAgent.isNullOrBlank()) putExtra(PlaybackActivity.EXTRA_USER_AGENT, last.userAgent)
                    if (!last.httpReferrer.isNullOrBlank()) putExtra(PlaybackActivity.EXTRA_REFERRER, last.httpReferrer)
                })
            }
        }
    }

    private fun initSections() {
        val inflater = LayoutInflater.from(this)

        // 0. Continue Watching Section (FIRST on home)
        continueWatchingSectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.sectionsContainer, true).apply {
            tvSectionTitle.text = "▶ Continue Watching"
            tvSectionTitle.setOnClickListener { openContinueWatchingScreen() }
            tvSectionAction.text = "View All"
            tvSectionAction.visibility = View.VISIBLE
            tvSectionAction.setOnClickListener { openContinueWatchingScreen() }
            continueWatchingAdapter = PhoneMediaAdapter(
                onItemClick = { item ->
                    val isSeries = item.type.equals("SERIES", ignoreCase = true)
                    val sId = item.streamId ?: -1
                    val rawPos = positionRepo.getPosition(item.id)
                    val healedPos = rawPos?.let { positionRepo.healPoisonedEntryIfNeeded(it) }
                    val effectiveSeason = item.seasonNumber ?: healedPos?.season
                    val effectiveEpisode = item.episodeNumber ?: healedPos?.episode
                    val targetMediaId = if (isSeries && sId > 0 && effectiveSeason != null && effectiveEpisode != null &&
                        effectiveSeason >= 0 && effectiveEpisode >= 0 &&
                        !com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.isSuspectDefaultS1E1(
                            item.title, effectiveSeason, effectiveEpisode
                        )
                    ) {
                        com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                            sId, effectiveSeason, effectiveEpisode
                        )
                    } else {
                        healedPos?.id ?: item.id
                    }
                    val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                        if (!isSeries) {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        }
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, sId)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, targetMediaId)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl)
                        putExtra(PlaybackActivity.EXTRA_RESTART, false)
                        com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                            this, item.type, item.title, effectiveSeason, effectiveEpisode
                        )
                    }
                    startActivity(intent)
                },
                onItemLongClick = { item ->
                    AlertDialog.Builder(this@PhoneHomeActivity)
                        .setTitle(item.title.ifBlank { "Continue Watching" })
                        .setItems(arrayOf("Resume", "Remove from Continue Watching")) { _, which ->
                            when (which) {
                                0 -> {
                                    val isSeries = item.type.equals("SERIES", ignoreCase = true)
                                    val sId = item.streamId ?: -1
                                    val rawPos = positionRepo.getPosition(item.id)
                                    val healedPos = rawPos?.let { positionRepo.healPoisonedEntryIfNeeded(it) }
                                    val effectiveSeason = item.seasonNumber ?: healedPos?.season
                                    val effectiveEpisode = item.episodeNumber ?: healedPos?.episode
                                    val targetMediaId = if (isSeries && sId > 0 && effectiveSeason != null && effectiveEpisode != null &&
                                        effectiveSeason >= 0 && effectiveEpisode >= 0 &&
                                        !com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.isSuspectDefaultS1E1(
                                            item.title, effectiveSeason, effectiveEpisode
                                        )
                                    ) {
                                        com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                                            sId, effectiveSeason, effectiveEpisode
                                        )
                                    } else {
                                        healedPos?.id ?: item.id
                                    }
                                    val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                                        if (!isSeries) {
                                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                                        }
                                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, sId)
                                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, targetMediaId)
                                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl)
                                        putExtra(PlaybackActivity.EXTRA_RESTART, false)
                                        com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                                            this, item.type, item.title, effectiveSeason, effectiveEpisode
                                        )
                                    }
                                    startActivity(intent)
                                }
                                1 -> {
                                    positionRepo.clearCanonicalAndLegacy(item.streamId ?: -1, item.id)
                                    refreshContinueWatching()
                                }
                            }
                        }
                        .show()
                    true
                }
            )
            rvSectionItems.layoutManager = LinearLayoutManager(this@PhoneHomeActivity, LinearLayoutManager.HORIZONTAL, false)
            rvSectionItems.adapter = continueWatchingAdapter
            root.visibility = View.GONE
        }

        // 0.4 Favorite Live TV Channels Section
        favoriteLiveSectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.sectionsContainer, true).apply {
            tvSectionTitle.text = "Favorite Live TV (0)"
            tvSectionAction.text = "PiP Guide"
            tvSectionAction.visibility = View.VISIBLE
            tvSectionAction.setOnClickListener {
                startActivity(Intent(this@PhoneHomeActivity, com.frank.cleantvplayer.ui.FavoritesLiveEpgActivity::class.java))
            }
            tvSectionTitle.setOnClickListener { showManageFavoriteLiveChannelsDialog() }
            favoriteLiveAdapter = PhoneChannelAdapter(
                onItemLongClick = { channel ->
                    com.frank.cleantvplayer.dvr.DvrUiDialogs.showChannelContextDialog(
                        activity = this@PhoneHomeActivity,
                        channel = channel,
                        onPlay = {
                            val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                                putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                            }
                            startActivity(intent)
                        },
                        onDvrChanged = {
                            refreshDvr()
                            refreshFavoriteLive()
                            refreshFavorites()
                        }
                    )
                    true
                }
            ) { channel ->
                val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                    putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                }
                startActivity(intent)
            }
            rvSectionItems.layoutManager = LinearLayoutManager(this@PhoneHomeActivity, LinearLayoutManager.HORIZONTAL, false)
            rvSectionItems.adapter = favoriteLiveAdapter
            root.visibility = View.GONE
        }

        // 0.5 Favorites Section
        favoritesSectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.sectionsContainer, true).apply {
            tvSectionTitle.text = "★ Favorites"
            tvSectionAction.visibility = View.GONE
            favoritesAdapter = PhoneMediaAdapter(onItemLongClick = onMediaLongClick) { item ->
                openDetails(item)
            }
            rvSectionItems.layoutManager = LinearLayoutManager(this@PhoneHomeActivity, LinearLayoutManager.HORIZONTAL, false)
            rvSectionItems.adapter = favoritesAdapter
            root.visibility = View.GONE
        }

        // Watch List row removed on Phone (matching TV); stored WatchLaterRepository data preserved.

        // 1. Live Channels Section
        liveSectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.sectionsContainer, true).apply {
            tvSectionTitle.text = "📡 Live Channels"
            tvSectionAction.text = "Categories"
            tvSectionAction.visibility = View.VISIBLE
            tvSectionAction.setOnClickListener {
                com.frank.cleantvplayer.ui.LiveGuideNavigator.openCategories(this@PhoneHomeActivity)
            }

            liveAdapter = PhoneChannelAdapter(
                onItemLongClick = { channel ->
                    com.frank.cleantvplayer.dvr.DvrUiDialogs.showChannelContextDialog(
                        activity = this@PhoneHomeActivity,
                        channel = channel,
                        onPlay = {
                            val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                                putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                            }
                            startActivity(intent)
                        },
                        onDvrChanged = {
                            refreshDvr()
                            refreshFavoriteLive()
                            refreshFavorites()
                        }
                    )
                    true
                }
            ) { channel ->
                val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                    putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                }
                startActivity(intent)
            }
            rvSectionItems.layoutManager = LinearLayoutManager(this@PhoneHomeActivity, LinearLayoutManager.HORIZONTAL, false)
            rvSectionItems.adapter = liveAdapter

            btnSectionRetry.setOnClickListener { loadLiveChannels() }
        }

        // 1.1 Imported Channels Section (M3U)
        importedSectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.sectionsContainer, true).apply {
            tvSectionTitle.text = "🌐 Imported Channels (M3U)"
            tvSectionAction.text = "Manage"
            tvSectionAction.visibility = View.VISIBLE
            tvSectionAction.setOnClickListener {
                startActivity(Intent(this@PhoneHomeActivity, com.frank.cleantvplayer.ui.ImportM3uActivity::class.java))
            }

            importedAdapter = PhoneImportedChannelAdapter(
                onItemLongClick = { channel ->
                    com.frank.cleantvplayer.dvr.DvrUiDialogs.showImportedChannelContextDialog(
                        activity = this@PhoneHomeActivity,
                        channel = channel,
                        onPlay = {
                            val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                                putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_ID, channel.id)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                                putExtra(PlaybackActivity.EXTRA_POSTER_URL, channel.logoUrl)
                                putExtra(PlaybackActivity.EXTRA_IS_IMPORTED, true)
                                putExtra(PlaybackActivity.EXTRA_USER_AGENT, channel.userAgent)
                                putExtra(PlaybackActivity.EXTRA_REFERRER, channel.httpReferrer)
                            }
                            startActivity(intent)
                        },
                        onDvrChanged = { refreshDvr() }
                    )
                    true
                }
            ) { channel ->
                val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                    putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_ID, channel.id)
                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                    putExtra(PlaybackActivity.EXTRA_POSTER_URL, channel.logoUrl)
                    putExtra(PlaybackActivity.EXTRA_IS_IMPORTED, true)
                    putExtra(PlaybackActivity.EXTRA_USER_AGENT, channel.userAgent)
                    putExtra(PlaybackActivity.EXTRA_REFERRER, channel.httpReferrer)
                }
                startActivity(intent)
            }
            rvSectionItems.layoutManager = LinearLayoutManager(this@PhoneHomeActivity, LinearLayoutManager.HORIZONTAL, false)
            rvSectionItems.adapter = importedAdapter
            root.visibility = View.GONE
        }

        // 2. Movies Section
        moviesSectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.sectionsContainer, true).apply {
            tvSectionTitle.text = "🎬 Movies & Cinema"
            moviesAdapter = PhoneMediaAdapter(onItemLongClick = onMediaLongClick) { item ->
                openDetails(item)
            }
            rvSectionItems.layoutManager = LinearLayoutManager(this@PhoneHomeActivity, LinearLayoutManager.HORIZONTAL, false)
            rvSectionItems.adapter = moviesAdapter

            btnSectionRetry.setOnClickListener { loadMovies() }
        }

        // 4. Series Section
        seriesSectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.sectionsContainer, true).apply {
            tvSectionTitle.text = "📺 TV Series & Shows"
            seriesAdapter = PhoneMediaAdapter(onItemLongClick = onMediaLongClick) { item ->
                openDetails(item)
            }
            rvSectionItems.layoutManager = LinearLayoutManager(this@PhoneHomeActivity, LinearLayoutManager.HORIZONTAL, false)
            rvSectionItems.adapter = seriesAdapter

            btnSectionRetry.setOnClickListener { loadSeries() }
        }

        // 5. DVR Section
        dvrSectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.sectionsContainer, true).apply {
            tvSectionTitle.text = "📼 DVR Recordings"
            tvSectionAction.text = "Scheduler"
            tvSectionAction.visibility = View.VISIBLE
            tvSectionAction.setOnClickListener {
                startActivity(Intent(this@PhoneHomeActivity, com.frank.cleantvplayer.ui.DvrSchedulerActivity::class.java))
            }
            tvSectionTitle.setOnClickListener {
                startActivity(Intent(this@PhoneHomeActivity, com.frank.cleantvplayer.ui.DvrSchedulerActivity::class.java))
            }
            dvrAdapter = PhoneMediaAdapter(
                onItemLongClick = { item ->
                    val rec = DvrManager.getRecordings(this@PhoneHomeActivity).firstOrNull {
                        it.filePath == item.streamUrl || it.title == item.title
                    }
                    if (rec != null) {
                        com.frank.cleantvplayer.dvr.DvrUiDialogs.confirmDeleteRecording(this@PhoneHomeActivity, rec) {
                            refreshDvr()
                            refreshContinueWatching()
                        }
                        true
                    } else if (item.streamUrl == "__dvr_scheduler_cta__") {
                        startActivity(Intent(this@PhoneHomeActivity, com.frank.cleantvplayer.ui.DvrSchedulerActivity::class.java))
                        true
                    } else {
                        false
                    }
                }
            ) { item ->
                if (item.streamUrl == "__dvr_scheduler_cta__") {
                    startActivity(Intent(this@PhoneHomeActivity, com.frank.cleantvplayer.ui.DvrSchedulerActivity::class.java))
                } else {
                    val rec = DvrManager.getRecordings(this@PhoneHomeActivity).firstOrNull {
                        it.filePath == item.streamUrl || it.title == item.title
                    }
                    val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                        putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, rec?.id ?: item.title)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "DVR")
                    }
                    startActivity(intent)
                }
            }
            rvSectionItems.layoutManager = LinearLayoutManager(this@PhoneHomeActivity, LinearLayoutManager.HORIZONTAL, false)
            rvSectionItems.adapter = dvrAdapter
            root.visibility = View.VISIBLE
        }
    }

    private val onMediaLongClick: (MediaItem) -> Boolean = createMediaLongClickHandler()

    private fun createMediaLongClickHandler(): (MediaItem) -> Boolean = { item ->
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        val extras = mutableListOf<Pair<String, () -> Unit>>()
        val isFav = favRepo.isFavorite(item.type, item.id)
        extras.add(
            (if (isFav) "★ Remove from Favorites" else "★ Add to Favorites") to {
                com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleMedia(this, item) {
                    refreshFavorites()
                }
                Unit
            }
        )
        if (favRepo.isFavorite(item.type, item.id)) {
            extras.add("Remove from Favorites" to {
                favRepo.removeFavorite(item.id, authRepository.token)
                refreshFavorites()
                refreshFavoriteLive()
                Toast.makeText(this, "Removed ${item.title} from Favorites", Toast.LENGTH_SHORT).show()
            })
        }
        com.frank.cleantvplayer.dvr.DvrUiDialogs.showMediaItemContextDialog(this, item, extras) {
            refreshDvr()
            refreshContinueWatching()
        }
        true
    }

    private fun openDetails(item: MediaItem) {
        if (com.frank.cleantvplayer.ui.LiveGuideNavigator.isTvGuideItem(item)) {
            com.frank.cleantvplayer.ui.LiveGuideNavigator.openCategories(this)
            return
        }
        val intent = Intent(this, PhoneDetailsActivity::class.java).apply {
            putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
            putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
            putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId ?: -1)
            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
            putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl)
            putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, item.isLive)
        }
        startActivity(intent)
    }

    private fun loadAllData() {
        binding.homeLoading.visibility = View.VISIBLE
        com.frank.cleantvplayer.update.AppUpdateChecker.cleanupOldCachedApks(applicationContext)
        // Redundant cold-start auto-check removed (vc107): runs in onResume().
        loadPortalRows()
        refreshFavoriteLive()
        refreshFavorites()
        refreshWatchLater()
        loadLiveChannels()
        loadMovies()
        loadSeries()
        refreshContinueWatching()
        refreshDvr()
        refreshImportedChannels()
        binding.phoneScrollView.postDelayed({
            binding.swipeRefreshPhoneHome.isRefreshing = false
        }, 1200L)
    }

    private fun loadPortalRows() {
        lifecycleScope.launch(Dispatchers.IO) {
            val homeCats = try {
                apiClient.getHome(authRepository.token)
            } catch (e: Exception) {
                emptyList()
            }

            withContext(Dispatchers.Main) {
                binding.homeLoading.visibility = View.GONE
                // Render dynamic portal rows (D6)
                renderPortalRows(homeCats)
            }
        }
    }

    private fun renderPortalRows(categories: List<MediaCategory>) {
        portalCategoriesLoaded = categories
        val cwRoot = continueWatchingSectionBinding?.root
        if (cwRoot != null && cwRoot.parent == binding.portalRowsContainer) {
            binding.portalRowsContainer.removeView(cwRoot)
            binding.sectionsContainer.addView(cwRoot, 1.coerceAtMost(binding.sectionsContainer.childCount))
        }
        binding.portalRowsContainer.removeAllViews()
        if (categories.isEmpty()) {
            moviesSectionBinding?.root?.visibility = View.VISIBLE
            seriesSectionBinding?.root?.visibility = View.VISIBLE
            return
        }

        // Hide fallback static movies & series sections when portal rows are loaded
        moviesSectionBinding?.root?.visibility = View.GONE
        seriesSectionBinding?.root?.visibility = View.GONE

        val inflater = LayoutInflater.from(this)
        val wlRepo = com.frank.cleantvplayer.data.WatchLaterRepository.getInstance(this)
        val ordered = com.frank.cleantvplayer.data.PortalMirrorHelper.orderPortalCategories(categories)
        var noteworthyChildIndex = -1
        var hasRecentEpisodesRow = false
        ordered.forEach { category ->
            if (com.frank.cleantvplayer.data.WatchLaterRepository.isWatchListHeader(category.header)) {
                return@forEach
            }
            val displayItems = category.items
            if (displayItems.isEmpty()) return@forEach

            val isWide = false
            val isRecentEpisodes = com.frank.cleantvplayer.util.NewEpisodesDialogHelper.isRecentEpisodesHeader(category.header)
            val showViewAll = isRecentEpisodes || com.frank.cleantvplayer.data.PortalMirrorHelper.shouldShowViewAll(category.header)

            val sectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.portalRowsContainer, true)
            if (category.header.trim().equals("Noteworthy", ignoreCase = true) && noteworthyChildIndex < 0) {
                noteworthyChildIndex = binding.portalRowsContainer.childCount - 1
            }
            sectionBinding.tvSectionTitle.text = category.header
            sectionBinding.tvSectionAction.text = "View All"
            sectionBinding.tvSectionAction.visibility = if (showViewAll) View.VISIBLE else View.GONE
            if (isRecentEpisodes) {
                hasRecentEpisodesRow = true
                val openFeed = {
                    com.frank.cleantvplayer.util.NewEpisodesDialogHelper.show(
                        context = this,
                        items = displayItems,
                        onOpenSeries = { item -> openDetails(item) }
                    )
                }
                sectionBinding.tvSectionTitle.setOnClickListener { openFeed() }
                sectionBinding.tvSectionAction.setOnClickListener { openFeed() }
            } else if (showViewAll) {
                sectionBinding.tvSectionAction.setOnClickListener {
                    showCategoryGrid(category.header, displayItems, isWide)
                }
            }

            lateinit var adapter: PhoneMediaAdapter
            adapter = PhoneMediaAdapter(displayItems.toMutableList(), isWide = isWide, onItemLongClick = onMediaLongClick) { item ->
                openDetails(item)
            }
            sectionBinding.rvSectionItems.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
            sectionBinding.rvSectionItems.adapter = adapter
        }

        if (cwRoot != null && noteworthyChildIndex >= 0) {
            (cwRoot.parent as? android.view.ViewGroup)?.removeView(cwRoot)
            binding.portalRowsContainer.addView(cwRoot, (noteworthyChildIndex + 1).coerceAtMost(binding.portalRowsContainer.childCount))
        }

        if (!hasRecentEpisodesRow) {
            val token = authRepository.token
            if (token.isNotBlank()) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val fallback = try {
                        apiClient.getSeries("ALL", token).take(30)
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (fallback.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            if (isFinishing || isDestroyed) return@withContext
                            val sectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.portalRowsContainer, true)
                            sectionBinding.tvSectionTitle.text = "Recent Episodes"
                            sectionBinding.tvSectionAction.text = "View All"
                            sectionBinding.tvSectionAction.visibility = View.VISIBLE
                            val openFeed = {
                                com.frank.cleantvplayer.util.NewEpisodesDialogHelper.show(
                                    context = this@PhoneHomeActivity,
                                    items = fallback,
                                    onOpenSeries = { item -> openDetails(item) }
                                )
                            }
                            sectionBinding.tvSectionTitle.setOnClickListener { openFeed() }
                            sectionBinding.tvSectionAction.setOnClickListener { openFeed() }
                            val adapter = PhoneMediaAdapter(fallback.toMutableList(), isWide = false, onItemLongClick = onMediaLongClick) { item ->
                                openDetails(item)
                            }
                            sectionBinding.rvSectionItems.layoutManager = LinearLayoutManager(this@PhoneHomeActivity, LinearLayoutManager.HORIZONTAL, false)
                            sectionBinding.rvSectionItems.adapter = adapter
                        }
                    }
                }
            }
        }
    }

    private fun showCategoryGrid(title: String, items: List<MediaItem>, isWide: Boolean = false) {
        val spanCount = if (isWide) 2 else 3
        val recyclerView = RecyclerView(this).apply {
            layoutManager = androidx.recyclerview.widget.GridLayoutManager(this@PhoneHomeActivity, spanCount)
            adapter = PhoneMediaAdapter(items.toMutableList(), isWide = isWide, onItemLongClick = onMediaLongClick) { item ->
                openDetails(item)
            }
            val pad = (resources.displayMetrics.density * 12).toInt()
            setPadding(pad, pad, pad, pad)
            clipToPadding = false
            setBackgroundColor(ContextCompat.getColor(this@PhoneHomeActivity, R.color.background_dark))
        }

        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(recyclerView)
            .setPositiveButton("Close", null)
            .show()
    }

    private fun loadLiveChannels() {
        liveSectionBinding?.layoutSectionError?.visibility = View.GONE
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                // Step 4 (vc102): Use shared dated EPG merge path (schedules + schedule + getEpgV3 today/tomorrow)
                val groups = com.frank.cleantvplayer.data.EpgCategoryHelper.loadGroupedChannels(
                    this@PhoneHomeActivity,
                    apiClient,
                    authRepository.token
                )
                val rawChannels = groups.flatMap { it.channels }.distinctBy { it.id.ifBlank { it.streamId.toString() } }
                if (rawChannels.isEmpty() && loadedLiveChannels.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@PhoneHomeActivity,
                            "Showing cached guide — refresh failed",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    return@launch
                }
                loadedLiveChannels = rawChannels
                com.frank.cleantvplayer.data.GlobalSearchHelper.updateCachedProviderChannels(rawChannels)
                com.frank.cleantvplayer.dvr.DvrScheduler.syncSeriesRulesWithEpg(this@PhoneHomeActivity, rawChannels)
                com.frank.cleantvplayer.dvr.DvrSeriesSyncWorker.schedule(this@PhoneHomeActivity)
                val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(this@PhoneHomeActivity)
                val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this@PhoneHomeActivity)
                val syncSummary = if (rawChannels.isNotEmpty()) {
                    favRepo.syncWithServer(authRepository.token, rawChannels, portalCategoriesLoaded)
                } else null
                val channels = chanPrefs.filterAndSort(rawChannels, favRepo)
                withContext(Dispatchers.Main) {
                    liveAdapter.updateChannels(channels)
                    liveSectionBinding?.rvSectionItems?.visibility = View.VISIBLE
                    refreshFavoriteLive()
                    if (syncSummary?.changed == true) {
                        refreshFavorites()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    if (loadedLiveChannels.isNotEmpty()) {
                        Toast.makeText(
                            this@PhoneHomeActivity,
                            "Showing cached guide — refresh failed",
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        liveSectionBinding?.tvSectionErrorMessage?.text = "Failed to load live channels: ${e.message}"
                        liveSectionBinding?.layoutSectionError?.visibility = View.VISIBLE
                        liveSectionBinding?.rvSectionItems?.visibility = View.GONE
                    }
                }
            }
        }
    }

    private fun loadMovies() {
        moviesSectionBinding?.layoutSectionError?.visibility = View.GONE
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val allMovies = apiClient.getMovies("", authRepository.token)
                withContext(Dispatchers.Main) {
                    moviesAdapter.updateItems(allMovies)
                    moviesSectionBinding?.rvSectionItems?.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    moviesSectionBinding?.tvSectionErrorMessage?.text = "Failed to load movies: ${e.message}"
                    moviesSectionBinding?.layoutSectionError?.visibility = View.VISIBLE
                    moviesSectionBinding?.rvSectionItems?.visibility = View.GONE
                }
            }
        }
    }

    private fun loadSeries() {
        seriesSectionBinding?.layoutSectionError?.visibility = View.GONE
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val allSeries = apiClient.getSeries("", authRepository.token)
                withContext(Dispatchers.Main) {
                    seriesAdapter.updateItems(allSeries)
                    seriesSectionBinding?.rvSectionItems?.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    seriesSectionBinding?.tvSectionErrorMessage?.text = "Failed to load shows: ${e.message}"
                    seriesSectionBinding?.layoutSectionError?.visibility = View.VISIBLE
                    seriesSectionBinding?.rvSectionItems?.visibility = View.GONE
                }
            }
        }
    }

    private fun openContinueWatchingScreen() {
        com.frank.cleantvplayer.util.ContinueWatchingDialogHelper.show(
            context = this,
            onResume = { pos ->
                val healed = positionRepo.healPoisonedEntryIfNeeded(pos)
                val isSeries = healed.type.equals("SERIES", ignoreCase = true)
                val targetMediaId = if (isSeries && healed.streamId > 0 && healed.season != null && healed.episode != null &&
                    healed.season >= 0 && healed.episode >= 0
                ) {
                    com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                        healed.streamId, healed.season, healed.episode
                    )
                } else {
                    healed.id
                }
                val intent = Intent(this, PlaybackActivity::class.java).apply {
                    if (!isSeries) {
                        putExtra(PlaybackActivity.EXTRA_STREAM_URL, healed.streamUrl)
                    }
                    putExtra(PlaybackActivity.EXTRA_TITLE, healed.title)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, healed.streamId)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_ID, targetMediaId)
                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, healed.type)
                    putExtra(PlaybackActivity.EXTRA_POSTER_URL, healed.posterUrl)
                    putExtra(PlaybackActivity.EXTRA_RESTART, false)
                    putExtra(PlaybackActivity.EXTRA_TMDB_ID, healed.tmdbId)
                    putExtra(PlaybackActivity.EXTRA_IMDB_ID, healed.imdbId)
                    com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                        this, healed.type, healed.title, healed.season, healed.episode
                    )
                }
                startActivity(intent)
            },
            onChanged = { refreshContinueWatching() }
        )
    }

    private fun refreshContinueWatching() {
        val positions = positionRepo.getAllContinueWatching()
        if (positions.isNotEmpty()) {
            val items = positions.map { pos ->
                MediaItem(
                    code = if (pos.streamId > 0) pos.streamId else pos.id.toIntOrNull(),
                    rawId = pos.id,
                    title = pos.title.ifBlank { "Resume" },
                    cover = pos.posterUrl,
                    streamUrl = pos.streamUrl,
                    durationMs = pos.durationMs,
                    resumePositionMs = pos.positionMs,
                    explicitType = pos.type,
                    episodeNumber = pos.episode,
                    seasonNumber = pos.season
                )
            }
            continueWatchingAdapter.updateItems(items)
            continueWatchingSectionBinding?.root?.visibility = View.VISIBLE
        } else {
            continueWatchingSectionBinding?.root?.visibility = View.GONE
        }
    }

    private fun refreshDvr() {
        val recordings = DvrManager.getRecordings(this)
        val scheduledCount = com.frank.cleantvplayer.dvr.DvrScheduler.getScheduledJobs(this).size
        val activeSnapshot = com.frank.cleantvplayer.dvr.DvrServiceState.getSnapshot()
        val activeCount = activeSnapshot.size
        dvrSectionBinding?.tvSectionTitle?.text = "📼 DVR Recordings (${recordings.size})"
        dvrSectionBinding?.tvSectionAction?.text = "Scheduler"
        dvrSectionBinding?.tvSectionAction?.visibility = View.VISIBLE
        val activeItems = activeSnapshot
            .filter { !it.isDownload && !it.filePath.isNullOrBlank() }
            .filter { act -> recordings.none { it.filePath == act.filePath } }
            .map { act ->
                MediaItem(
                    rawId = act.recordingKey,
                    title = "● RECORDING • ${act.title}",
                    streamUrl = act.filePath,
                    durationMs = act.durationMs,
                    isLiveRaw = 0,
                    explicitType = "● RECORDING"
                )
            }
        val recordedItems = recordings.map { rec ->
            MediaItem(
                rawId = rec.id,
                title = rec.title,
                streamUrl = rec.filePath,
                durationMs = rec.durationMs,
                isLiveRaw = if (rec.isLive) 1 else 0,
                explicitType = if (rec.source == "DOWNLOADED") "DOWNLOADED${rec.quality?.let { " • $it" } ?: ""}" else "RECORDING"
            )
        }
        val allItems = activeItems + recordedItems
        if (allItems.isNotEmpty()) {
            dvrAdapter.updateItems(allItems)
        } else {
            val ctaItem = MediaItem(
                title = "Open DVR Scheduler",
                streamUrl = "__dvr_scheduler_cta__",
                explicitType = "$activeCount active • $scheduledCount scheduled"
            )
            dvrAdapter.updateItems(listOf(ctaItem))
        }
        dvrSectionBinding?.root?.visibility = View.VISIBLE
    }

    private fun refreshFavoriteLive() {
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        val favChannels = com.frank.cleantvplayer.data.EpgCategoryHelper.enrichChannelsWithCachedEpg(
            favRepo.getFavoriteLiveChannels(),
            loadedLiveChannels.ifEmpty { com.frank.cleantvplayer.data.EpgCategoryHelper.getCachedFlatChannels() }
        )
        favoriteLiveSectionBinding?.tvSectionTitle?.text = "Favorite Live TV (${favChannels.size})"
        favoriteLiveSectionBinding?.tvSectionAction?.text = "Manage"
        favoriteLiveSectionBinding?.tvSectionAction?.visibility = View.VISIBLE
        favoriteLiveAdapter.updateChannels(favChannels)
        favoriteLiveSectionBinding?.root?.visibility =
            if (favChannels.isNotEmpty() || loadedLiveChannels.isNotEmpty()) View.VISIBLE else View.GONE
    }

    private fun showManageFavoriteLiveChannelsDialog() {
        val channels = loadedLiveChannels.sortedWith(compareBy<Channel, String>(String.CASE_INSENSITIVE_ORDER) { it.name.trim() })
        if (channels.isEmpty()) {
            Toast.makeText(this, "Live channels are still loading", Toast.LENGTH_SHORT).show()
            return
        }
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        val selectedIds = channels.filter { favRepo.isFavorite("LIVE", it.id) }.map { it.id }.toMutableSet()
        val initialIds = selectedIds.toSet()

        val density = resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(6))
        }
        val etSearch = android.widget.EditText(this).apply {
            hint = "Search Live TV channels..."
        }
        container.addView(etSearch)

        val listView = android.widget.ListView(this).apply {
            choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
        }
        val lp = android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
            dp(360)
        )
        container.addView(listView, lp)

        var filtered = channels
        fun bindFiltered(query: String) {
            val q = query.trim()
            filtered = if (q.isEmpty()) channels else channels.filter { it.name.contains(q, ignoreCase = true) }
            val adapter = android.widget.ArrayAdapter(
                this,
                android.R.layout.simple_list_item_multiple_choice,
                filtered.map { it.name }
            )
            listView.adapter = adapter
            filtered.forEachIndexed { idx, ch ->
                listView.setItemChecked(idx, ch.id in selectedIds)
            }
        }
        bindFiltered("")

        listView.setOnItemClickListener { _, _, pos, _ ->
            val ch = filtered.getOrNull(pos) ?: return@setOnItemClickListener
            if (listView.isItemChecked(pos)) {
                selectedIds.add(ch.id)
            } else {
                selectedIds.remove(ch.id)
            }
        }
        etSearch.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                bindFiltered(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        etSearch.setTextColor(android.graphics.Color.WHITE)
        etSearch.setHintTextColor(android.graphics.Color.parseColor("#9AA4B2"))
        var syncJob: kotlinx.coroutines.Job? = null
        com.frank.cleantvplayer.util.TvActionBarDialogHelper.showWithStickyActionBar(
            context = this,
            title = "Manage Favorite Live TV (${channels.size})",
            bodyView = container,
            wrapInScrollView = false,
            syncLabel = "Sync with server",
            saveLabel = "Save",
            cancelLabel = "Cancel",
            isDirty = { selectedIds != initialIds },
            onSync = { handle ->
                handle.btnSync?.isEnabled = false
                handle.btnSync?.text = "Syncing..."
                handle.btnSave?.isEnabled = false
                syncJob = lifecycleScope.launch(Dispatchers.IO) {
                    val summary = favRepo.syncWithServer(authRepository.token, loadedLiveChannels, portalCategoriesLoaded)
                    withContext(Dispatchers.Main) {
                        if (isFinishing || isDestroyed) return@withContext
                        handle.btnSync?.isEnabled = true
                        handle.btnSync?.text = "Sync with server"
                        handle.btnSave?.isEnabled = true
                        selectedIds.clear()
                        selectedIds.addAll(channels.filter { favRepo.isFavorite("LIVE", it.id) }.map { it.id })
                        bindFiltered(etSearch.text?.toString().orEmpty())
                        refreshFavoriteLive()
                        refreshFavorites()
                        val msg = when {
                            summary.localOnly -> "Local-only favorites mode is enabled in Labs"
                            summary.errorMessage != null && !summary.isAuthoritativePull -> "Server sync failed: ${summary.errorMessage}"
                            summary.changed -> "Synced with server (+${summary.addedCount} / -${summary.removedCount})"
                            else -> "Synced with server (up to date)"
                        }
                        Toast.makeText(this@PhoneHomeActivity, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onSave = { handle ->
                val token = authRepository.token
                channels.forEach { ch ->
                    val wasFav = ch.id in initialIds
                    val nowFav = ch.id in selectedIds
                    if (nowFav && !wasFav) {
                        favRepo.addFavoriteChannel(ch, token)
                    } else if (!nowFav && wasFav) {
                        favRepo.removeFavorite(ch.id, token)
                    }
                }
                refreshFavoriteLive()
                refreshFavorites()
                Toast.makeText(this, "Updated Favorite Live TV channels", Toast.LENGTH_SHORT).show()
                handle.dialog.dismiss()
            },
            onCancel = { handle ->
                syncJob?.cancel()
                handle.dialog.dismiss()
            }
        )
    }

    private fun refreshFavorites() {
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        val favItems = favRepo.getNonLiveFavoriteMediaItems()
        if (favItems.isNotEmpty()) {
            favoritesSectionBinding?.tvSectionTitle?.text = "★ Favorites (${favItems.size})"
            favoritesAdapter.updateItems(favItems)
            favoritesSectionBinding?.root?.visibility = View.VISIBLE
        } else {
            favoritesSectionBinding?.root?.visibility = View.GONE
        }
    }

    private fun refreshWatchLater() {
        watchLaterSectionBinding?.root?.visibility = View.GONE
    }

    private fun refreshImportedChannels() {
        val repo = com.frank.cleantvplayer.data.ImportedChannelRepository.getInstance(this)
        val rawChannels = repo.getChannels()
        val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(this)
        val channels = if (chanPrefs.getSortMode() == com.frank.cleantvplayer.data.ChannelSortMode.HEALTHY_FIRST) {
            com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.sortImportedHealthyFirst(rawChannels)
        } else {
            rawChannels
        }
        if (channels.isNotEmpty()) {
            importedSectionBinding?.tvSectionTitle?.text = "🌐 Imported Channels (${channels.size})"
            importedAdapter.updateChannels(channels)
            importedSectionBinding?.root?.visibility = View.VISIBLE
        } else {
            importedSectionBinding?.root?.visibility = View.GONE
        }
    }

    private fun showOptionsDialog() {
        val options = arrayOf(
            run {
                val knownVc = com.frank.cleantvplayer.util.FallbackPreferences.getLastKnownUpdateVersionCode(this)
                val knownVn = com.frank.cleantvplayer.util.FallbackPreferences.getLastKnownUpdateVersionName(this)
                if (knownVc > com.frank.cleantvplayer.BuildConfig.VERSION_CODE && knownVn.isNotBlank()) {
                    "Check for Updates — v$knownVn available"
                } else {
                    "Check for Updates"
                }
            },
            "Account & Subscription",
            "Browse by Category",
            "Customer Support",
            "Live TV Guide",
            "All Channels (Categories)",
            "Favorite Live TV (PiP Guide)",
            "DVR Scheduler",
            "Channel Options (Sort & Hide)",
            "Import channels (M3U)",
            "Backup & Restore Settings",
            "Clear Cache",
            "DaoTV Labs & Fallbacks",
            "Interface Mode (TV / Phone)",
            "Backend Diagnostics",
            com.frank.cleantvplayer.util.BugReportHelper.MENU_LABEL,
            "Server Settings",
            "Subtitle API Keys (SubDL / OpenSubtitles / Gemini)",
            "Clear Saved Login",
            "Logout",
            com.frank.cleantvplayer.ui.AppExitHelper.MENU_LABEL,
            com.frank.cleantvplayer.util.AppVersionHelper.formatVersionLabel(this)
        )

        showDarkBottomSheet(
            title = "Options & Settings (v${com.frank.cleantvplayer.util.AppVersionHelper.getVersionInfo(this).versionName})",
            items = options.toList()
        ) { which ->
            when (which) {
                0 -> com.frank.cleantvplayer.update.AppUpdateChecker.checkForUpdates(this, lifecycleScope, manual = true)
                1 -> showAccountDialog()
                2 -> com.frank.cleantvplayer.ui.LiveGuideNavigator.openCategories(this)
                3 -> showSupportDialog()
                4 -> com.frank.cleantvplayer.ui.LiveGuideNavigator.openCategories(this)
                5 -> com.frank.cleantvplayer.ui.LiveGuideNavigator.openCategories(this)
                6 -> com.frank.cleantvplayer.ui.LiveGuideNavigator.openFavoriteLive(this)
                7 -> startActivity(Intent(this, com.frank.cleantvplayer.ui.DvrSchedulerActivity::class.java))
                8 -> showChannelManagementDialog()
                9 -> startActivity(Intent(this, com.frank.cleantvplayer.ui.ImportM3uActivity::class.java))
                10 -> showBackupRestoreDialog()
                11 -> showClearCacheDialog()
                12 -> showLabsDialog()
                13 -> showInterfaceModeDialog()
                14 -> showDiagnosticsDialog()
                15 -> com.frank.cleantvplayer.util.BugReportHelper.showDialog(
                    activity = this,
                    screenContext = "Phone Home / Options & Settings",
                    voiceLauncher = bugReportVoiceLauncher,
                    diagnosticsProvider = { com.frank.cleantvplayer.util.BufferDiagnosticsTracker.getDiagnosticsReport() }
                )
                16 -> showServerSettingsDialog()
                17 -> com.frank.cleantvplayer.subtitles.SubtitleApiKeyStore.showApiKeysDialog(this)
                18 -> {
                    com.frank.cleantvplayer.ui.DialogManager.showConfirm(
                        activity = this,
                        title = "Clear Saved Login?",
                        message = "Remove saved username and password from this device? Your current session stays signed in until you log out.",
                        positiveLabel = "Clear",
                        negativeLabel = "Cancel",
                        isDestructive = true
                    ) {
                        authRepository.clearSavedCredentials()
                        Toast.makeText(this, "Saved login cleared", Toast.LENGTH_SHORT).show()
                    }
                }
                19 -> {
                    authRepository.logout()
                    val intent = Intent(this, LoginActivity::class.java).apply {
                        putExtra(LoginActivity.EXTRA_FROM_LOGOUT, true)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    }
                    startActivity(intent)
                    finish()
                }
                20 -> {
                    com.frank.cleantvplayer.ui.AppExitHelper.showExitConfirmDialog(this)
                }
                21 -> {
                    com.frank.cleantvplayer.util.AppVersionHelper.showBuildDetailsDialog(this, isPhone = true)
                }
            }
        }
    }

    private fun showClearCacheDialog() {
        val currentSize = com.frank.cleantvplayer.util.CacheClearHelper.getCacheSizeBytes(this)
        val sizeText = com.frank.cleantvplayer.util.CacheClearHelper.formatBytes(currentSize)
        AlertDialog.Builder(this)
            .setTitle("Clear Cache")
            .setMessage("Current cache size: $sizeText\n\nThis clears cached artwork and temporary playback data. Recordings, downloads, favorites, watch history, and your login session will NOT be deleted.")
            .setPositiveButton("Clear Cache") { _, which ->
                if (which != android.content.DialogInterface.BUTTON_POSITIVE) return@setPositiveButton
                lifecycleScope.launch {
                    val freed = com.frank.cleantvplayer.util.CacheClearHelper.clearAllCache(this@PhoneHomeActivity)
                    val freedStr = com.frank.cleantvplayer.util.CacheClearHelper.formatBytes(freed)
                    Toast.makeText(this@PhoneHomeActivity, "Cleared cache: $freedStr freed", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showWatchlistDialog() {
        com.frank.cleantvplayer.util.WatchlistDialogHelper.show(
            context = this,
            onOpenDetails = { item -> openDetails(item) },
            onChanged = { refreshWatchLater() },
            onRestoreHiddenPortal = { loadPortalRows() }
        )
    }

    private fun showHamburgerMenuDialog() {
        val menuItems = arrayOf(
            "Channel Options (Sort & Hide)",
            "Import channels (M3U)",
            "Backup & Restore Settings",
            "DaoTV Labs & Fallbacks",
            "Interface Mode (TV / Phone)"
        )
        showDarkBottomSheet("DaoTV Menu", menuItems.toList()) { which ->
            when (which) {
                0 -> showChannelManagementDialog()
                1 -> startActivity(Intent(this, com.frank.cleantvplayer.ui.ImportM3uActivity::class.java))
                2 -> showBackupRestoreDialog()
                3 -> showLabsDialog()
                4 -> showInterfaceModeDialog()
            }
        }
    }

    private fun showDarkBottomSheet(title: String, items: List<String>, onSelect: (Int) -> Unit) {
        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(this)
        val dp = resources.displayMetrics.density
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setBackgroundColor(android.graphics.Color.parseColor("#0B162C"))
            setPadding(0, (12 * dp).toInt(), 0, (20 * dp).toInt())
        }
        val titleTv = android.widget.TextView(this).apply {
            text = title
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@PhoneHomeActivity, R.color.accent_gold))
            setPadding((20 * dp).toInt(), (8 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
        }
        container.addView(titleTv)

        val scroll = android.widget.ScrollView(this)
        val listLayout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
        }
        items.forEachIndexed { index, label ->
            val row = android.widget.TextView(this).apply {
                text = label
                textSize = 15f
                setTextColor(android.graphics.Color.WHITE)
                minHeight = (48 * dp).toInt()
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((20 * dp).toInt(), (12 * dp).toInt(), (20 * dp).toInt(), (12 * dp).toInt())
                val outValue = android.util.TypedValue()
                context.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
                setBackgroundResource(outValue.resourceId)
                setOnClickListener {
                    sheet.dismiss()
                    onSelect(index)
                }
            }
            listLayout.addView(row)
        }
        scroll.addView(listLayout)
        container.addView(scroll)
        sheet.setContentView(container)
        sheet.show()
    }

    private fun showChannelManagementDialog() {
        val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(this)
        val currentSort = chanPrefs.getSortMode().displayName
        val hiddenCount = chanPrefs.getHiddenChannelIds().size
        val options = arrayOf(
            "Sort Channels (Current: $currentSort)",
            "Manage Hidden Channels ($hiddenCount hidden)",
            "Unhide All Channels"
        )

        AlertDialog.Builder(this)
            .setTitle("Channel Options")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showSortDialog()
                    1 -> showHiddenChannelsDialog()
                    2 -> {
                        chanPrefs.unhideAllChannels()
                        Toast.makeText(this, "All channels are now visible.", Toast.LENGTH_SHORT).show()
                        loadLiveChannels()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSortDialog() {
        val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(this)
        val modes = com.frank.cleantvplayer.data.ChannelSortMode.values()
        val names = modes.map { it.displayName }.toTypedArray()
        val currentIdx = modes.indexOf(chanPrefs.getSortMode()).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle("Sort Live Channels")
            .setSingleChoiceItems(names, currentIdx) { dialog, which ->
                val chosen = modes[which]
                chanPrefs.setSortMode(chosen)
                Toast.makeText(this, "Sorted by: ${chosen.displayName}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                loadLiveChannels()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showHiddenChannelsDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val allChannels = apiClient.getLiveChannels(authRepository.token)
            val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(this@PhoneHomeActivity)
            val hiddenIds = chanPrefs.getHiddenChannelIds().toMutableSet()

            withContext(Dispatchers.Main) {
                if (allChannels.isEmpty()) return@withContext
                val names = allChannels.map { it.name }.toTypedArray()
                val checked = BooleanArray(allChannels.size) { idx ->
                    !hiddenIds.contains(allChannels[idx].id)
                }

                AlertDialog.Builder(this@PhoneHomeActivity)
                    .setTitle("Toggle Channel Visibility")
                    .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                        val chanId = allChannels[which].id
                        chanPrefs.setChannelHidden(chanId, !isChecked)
                    }
                    .setPositiveButton("Apply") { _, _ ->
                        loadLiveChannels()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun showBackupRestoreDialog() {
        AlertDialog.Builder(this)
            .setTitle("Backup & Restore Settings")
            .setMessage(
                "Includes favorites, reminders, playback positions, DVR settings, and playback/autoplay preferences.\n\n" +
                    "Login credentials and subtitle API keys are excluded for security and must be re-entered on a new device."
            )
            .setPositiveButton("Export to File") { _, _ ->
                exportSettingsLauncher.launch("daotv_backup_${System.currentTimeMillis()}.json")
            }
            .setNeutralButton("Import from File") { _, _ ->
                importSettingsLauncher.launch(arrayOf("application/json", "text/*"))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showLabsDialog() {
        val labels = arrayOf(
            "Show Thai subtitle search in CC menu",
            "Thai Voice Search (th-TH)",
            "Aggressive Client Retry & Dialogs",
            "Local-only favorites (pause provider sync)",
            "Background DVR Engine",
            "Live TV Timeshift Buffer (uses extra RAM; applies on next playback start)",
            "Automatic update check",
            "Use DNS-over-HTTPS (Cloudflare 1.1.1.1)",
            "Hardware Video Tunneling (applies on next playback)",
            "Third-Party Metadata Enrichment (TMDB / TVMaze / iptv-org)",
            "CMCD Streaming Telemetry Headers (CTA-5004, default OFF)",
            "When leaving player: Stop stream (instead of PiP)"
        )
        val checked = booleanArrayOf(
            com.frank.cleantvplayer.util.FallbackPreferences.isThaiSubtitlesEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isThaiVoiceSearchEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isAggressiveRetryEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isLocalFavoritesCacheEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isDvrEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isLiveTimeshiftBufferEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isAutoUpdateCheckEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isDnsOverHttpsEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isTunnelingEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isThirdPartyMetadataEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isCmcdEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.getPhoneLeavePlayerAction(this) ==
                com.frank.cleantvplayer.util.FallbackPreferences.LEAVE_PLAYER_STOP
        )

        val currentPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this)
        AlertDialog.Builder(this)
            .setTitle("Labs Settings")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                when (which) {
                    0 -> com.frank.cleantvplayer.util.FallbackPreferences.setThaiSubtitlesEnabled(this, isChecked)
                    1 -> com.frank.cleantvplayer.util.FallbackPreferences.setThaiVoiceSearchEnabled(this, isChecked)
                    2 -> com.frank.cleantvplayer.util.FallbackPreferences.setAggressiveRetryEnabled(this, isChecked)
                    3 -> com.frank.cleantvplayer.util.FallbackPreferences.setLocalFavoritesCacheEnabled(this, isChecked)
                    4 -> com.frank.cleantvplayer.util.FallbackPreferences.setDvrEnabled(this, isChecked)
                    5 -> com.frank.cleantvplayer.util.FallbackPreferences.setLiveTimeshiftBufferEnabled(this, isChecked)
                    6 -> com.frank.cleantvplayer.util.FallbackPreferences.setAutoUpdateCheckEnabled(this, isChecked)
                    7 -> com.frank.cleantvplayer.util.FallbackPreferences.setDnsOverHttpsEnabled(this, isChecked)
                    8 -> com.frank.cleantvplayer.util.FallbackPreferences.setTunnelingEnabled(this, isChecked)
                    9 -> com.frank.cleantvplayer.util.FallbackPreferences.setThirdPartyMetadataEnabled(this, isChecked)
                    10 -> com.frank.cleantvplayer.util.FallbackPreferences.setCmcdEnabled(this, isChecked)
                    11 -> com.frank.cleantvplayer.util.FallbackPreferences.setPhoneLeavePlayerAction(
                        this,
                        if (isChecked) com.frank.cleantvplayer.util.FallbackPreferences.LEAVE_PLAYER_STOP
                        else com.frank.cleantvplayer.util.FallbackPreferences.LEAVE_PLAYER_PIP
                    )
                }
            }
            .setNeutralButton("Buffer: $currentPreset") { _, _ ->
                showPlaybackBufferDialog()
            }
            .setNegativeButton("Diagnostics") { _, _ ->
                showDiagnosticsDialog()
            }
            .setPositiveButton("Done", null)
            .show()
    }

    private fun showDeviceTierOverrideDialog() {
        val options = arrayOf(
            "Auto (Hardware Detected)",
            "T0 — Constrained (1 GB / 720p, no Multiview)",
            "T1 — Low (1.5 GB / 1080p main, 720p Pane 2)",
            "T2 — Standard (≥2 GB TV, ABR Auto)",
            "T3 — Phone / Tablet (ABR Auto)"
        )
        val keys = arrayOf("auto", "t0", "t1", "t2", "t3")
        val current = com.frank.cleantvplayer.util.FallbackPreferences.getDeviceTierOverride(this).lowercase()
        val checkedIdx = keys.indexOf(current).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle("Device Tier Override")
            .setSingleChoiceItems(options, checkedIdx) { dlg, which ->
                com.frank.cleantvplayer.util.FallbackPreferences.setDeviceTierOverride(this, keys[which])
                com.frank.cleantvplayer.util.DeviceCapabilities.invalidate()
                runCatching { com.bumptech.glide.Glide.get(applicationContext).clearMemory() }
                val updated = com.frank.cleantvplayer.util.DeviceCapabilities.get(this)
                Toast.makeText(
                    this,
                    "Tier: ${updated.tier.name} (detected=${updated.autoDetectedTier.name})",
                    Toast.LENGTH_SHORT
                ).show()
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showPlaybackBufferDialog() {
        val presets = arrayOf(
            "Standard (Stability - 30s min / 60s max)",
            "Large (Flaky Wi-Fi - 60s min / 90s max)"
        )
        val currentPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this)
        val selectedIdx = if (currentPreset == com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_LARGE) 1 else 0

        AlertDialog.Builder(this)
            .setTitle("Playback Buffer Preset")
            .setSingleChoiceItems(presets, selectedIdx) { dialog, which ->
                val chosen = if (which == 1) com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_LARGE
                             else com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_STANDARD
                com.frank.cleantvplayer.util.FallbackPreferences.setPlaybackBufferPreset(this, chosen)
                Toast.makeText(this, "Playback buffer set to: $chosen (applies on next playback start)", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showInterfaceModeDialog() {
        val currentMode = DeviceModeManager.getInterfaceMode(this)
        val modes = arrayOf("Auto (Detect Device)", "Force TV Mode (Leanback)", "Force Phone Mode (Touch UI)")
        val currentIdx = when (currentMode) {
            DeviceModeManager.MODE_TV -> 1
            DeviceModeManager.MODE_PHONE -> 2
            else -> 0
        }

        AlertDialog.Builder(this)
            .setTitle("Interface Mode Override")
            .setSingleChoiceItems(modes, currentIdx) { dialog, which ->
                val selected = when (which) {
                    1 -> DeviceModeManager.MODE_TV
                    2 -> DeviceModeManager.MODE_PHONE
                    else -> DeviceModeManager.MODE_AUTO
                }
                DeviceModeManager.setInterfaceMode(this, selected)
                dialog.dismiss()
                Toast.makeText(this, "Interface mode set to: ${modes[which]}", Toast.LENGTH_SHORT).show()

                // Switch immediately
                if (DeviceModeManager.isTv(this)) {
                    startActivity(Intent(this, MainBrowseActivity::class.java))
                    finish()
                } else {
                    recreate()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAccountDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val account = apiClient.getAccountInfo(authRepository.token)
            withContext(Dispatchers.Main) {
                if (account != null) {
                    val info = StringBuilder()
                        .append("Username: ").append(account.username ?: "N/A").append("\n")
                        .append("Status: ").append(account.status ?: "Active").append("\n")
                        .append("Expires: ").append(account.expireDate ?: "Lifetime").append("\n")
                        .append("Created: ").append(account.createdDate ?: "N/A")
                        .toString()

                    AlertDialog.Builder(this@PhoneHomeActivity)
                        .setTitle("Account & Subscription Details")
                        .setMessage(info)
                        .setPositiveButton("OK", null)
                        .show()
                } else {
                    Toast.makeText(this@PhoneHomeActivity, "Account details unavailable", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showSupportDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val support = apiClient.getSupportInfo()
            withContext(Dispatchers.Main) {
                val msg = support?.message ?: "24/7 Support Available"
                AlertDialog.Builder(this@PhoneHomeActivity)
                    .setTitle("Customer Support")
                    .setMessage(msg)
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    private fun showDiagnosticsDialog() {
        val config = ProviderConfig.load(this)
        val token = authRepository.token
        val hasToken = token.isNotBlank()
        val maskedToken = if (hasToken) "${token.take(4)}...${token.takeLast(4)} (${token.length} chars)" else "None"
        val bufferPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this)

        val caps = com.frank.cleantvplayer.util.DeviceCapabilities.get(this)
        val tierOverrideBadge = if (caps.isOverridden) " [OVERRIDE]" else ""
        val report = StringBuilder()
            .append("DaoTV Diagnostics:\n\n")
            .append("App Version: ").append(com.frank.cleantvplayer.BuildConfig.VERSION_NAME)
            .append(" (code ").append(com.frank.cleantvplayer.BuildConfig.VERSION_CODE).append(")\n")
            .append("Device Tier: ").append(caps.tier.name).append(tierOverrideBadge)
            .append(" (detected=").append(caps.autoDetectedTier.name)
            .append(", isLowRam=").append(caps.isLowRam)
            .append(", memClass=").append(caps.memoryClassMb)
            .append("MB, totalRam=").append(caps.totalRamMb)
            .append("MB, widthPx=").append(caps.uiWidthPx)
            .append(", lastErr=").append(com.frank.cleantvplayer.util.DeviceCapabilities.lastErrorClass).append(")\n")
            .append("Mapping: ").append(com.frank.cleantvplayer.data.ChannelIdentityMapper.diagnosticsSummary(this))
            .append(" iptvOrgCache=").append(com.frank.cleantvplayer.data.IptvOrgMetadataEnricher.cacheSize()).append("\n")
            .append("Credits: ").append(com.frank.cleantvplayer.data.IptvOrgMetadataEnricher.ATTRIBUTION_NOTICE).append(" ")
            .append(com.frank.cleantvplayer.data.TvMazeEnricher.ATTRIBUTION_NOTICE).append(" ")
            .append(com.frank.cleantvplayer.data.TmdbByokEnricher.ATTRIBUTION_NOTICE).append(" ")
            .append(com.frank.cleantvplayer.util.SubtitleScorer.ATTRIBUTION_NOTICE).append("\n")
            .append("Keys: ").append(com.frank.cleantvplayer.util.ByokKeyStore.diagnosticsStatus(this)).append("\n")
            .append("Base URL: ").append(config.baseUrl).append("\n")
            .append("Playback buffer: ").append(bufferPreset).append("\n")
            .append("EPG cache: ").append(com.frank.cleantvplayer.data.EpgCategoryHelper.formatDiagnosticsSummary()).append("\n")
            .append("Session Token: ").append(maskedToken).append("\n")
            .append("Device Mode: ").append(DeviceModeManager.getInterfaceMode(this)).append("\n")
            .append("Is TV Mode: ").append(DeviceModeManager.isTv(this)).append("\n")
            .append("Google Cast: ").append(com.frank.cleantvplayer.cast.CastManager.getDiagnosticsString()).append("\n\n")
            .append("--- Dynamic Portal Rows (D6) ---\n")
            .append("• Endpoint: /4/home/<token>\n")
            .append("• Categories Rendered: ").append(portalCategoriesLoaded.size)
            .append(if (portalCategoriesLoaded.isNotEmpty()) " (${portalCategoriesLoaded.joinToString(", ") { it.header }})" else " (Using standard fallback rows)")
            .append("\n\n")
            .append(com.frank.cleantvplayer.util.BufferDiagnosticsTracker.getDiagnosticsReport())
            .append("\n")
            .append(com.frank.cleantvplayer.util.HlsDiagnosticsHelper.getDiagnosticsReport())
            .toString()

        val scrollView = android.widget.ScrollView(this).apply {
            val tv = android.widget.TextView(this@PhoneHomeActivity).apply {
                text = report
                textSize = 13f
                setPadding(40, 20, 40, 20)
                setTextColor(androidx.core.content.ContextCompat.getColor(this@PhoneHomeActivity, R.color.text_white))
            }
            addView(tv)
        }

        AlertDialog.Builder(this)
            .setTitle("System Diagnostics")
            .setView(scrollView)
            .setPositiveButton("OK", null)
            .setNeutralButton("Copy") { _, _ ->
                val redacted = com.frank.cleantvplayer.util.AppVersionHelper.sanitizeDiagnosticsForClipboard(report)
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("DaoTV Diagnostics", redacted))
                Toast.makeText(this, "Diagnostics copied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Tier Override") { _, _ ->
                showDeviceTierOverrideDialog()
            }
            .show()
    }

    private fun showServerSettingsDialog() {
        val config = ProviderConfig.load(this)
        val layout = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        val etBaseUrl = android.widget.EditText(this).apply {
            hint = "Base API URL"
            setText(config.baseUrl)
        }
        val etUserAgent = android.widget.EditText(this).apply {
            hint = "User-Agent"
            setText(config.userAgent)
        }

        layout.addView(etBaseUrl)
        layout.addView(etUserAgent)

        AlertDialog.Builder(this)
            .setTitle("Provider Server Settings")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val newUrl = etBaseUrl.text.toString().trim()
                val newUa = etUserAgent.text.toString().trim()
                com.frank.cleantvplayer.data.ProviderConfigLoader.confirmBaseUrlChangeIfNeeded(
                    this,
                    config.baseUrl,
                    newUrl
                ) {
                    ProviderConfig.saveOverrides(this, newUrl, newUa)
                    MediaApiClient.getInstance(this).reloadConfig()
                    Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
                    loadAllData()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
