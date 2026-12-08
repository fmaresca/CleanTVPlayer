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
    private var liveSectionBinding: ItemPhoneSectionBinding? = null
    private var importedSectionBinding: ItemPhoneSectionBinding? = null
    private var favoritesSectionBinding: ItemPhoneSectionBinding? = null
    private var watchLaterSectionBinding: ItemPhoneSectionBinding? = null
    private var moviesSectionBinding: ItemPhoneSectionBinding? = null
    private var seriesSectionBinding: ItemPhoneSectionBinding? = null
    private var dvrSectionBinding: ItemPhoneSectionBinding? = null
    private var continueWatchingSectionBinding: ItemPhoneSectionBinding? = null
    private var portalCategoriesLoaded: List<MediaCategory> = emptyList()

    // Adapters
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
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        binding = ActivityPhoneHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        apiClient = MediaApiClient.getInstance(this)
        authRepository = AuthRepository(this)
        positionRepo = PlaybackPositionRepository.getInstance(this)

        setupTopBar()
        setupPills()
        initSections()
        loadAllData()
    }

    override fun onResume() {
        super.onResume()
        refreshContinueWatching()
        refreshFavorites()
        refreshWatchLater()
        refreshDvr()
        refreshImportedChannels()
        com.frank.cleantvplayer.util.ReminderNotificationManager.checkAndShowDueReminders(this)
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
            startActivity(Intent(this, PhoneSearchActivity::class.java))
        }

        binding.btnEpg.setOnClickListener {
            startActivity(Intent(this, PhoneEpgActivity::class.java))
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
            button.setOnClickListener {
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
                    val isPoisonedDefault = isSeries &&
                        item.seasonNumber == 1 && item.episodeNumber == 1 &&
                        !Regex("\\s+-\\s+S\\d+E\\d+", RegexOption.IGNORE_CASE).containsMatchIn(item.title)
                    val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                        if (!isSeries) {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        }
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId ?: -1)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, item.id)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl)
                        putExtra(PlaybackActivity.EXTRA_RESTART, false)
                        if (!isPoisonedDefault) {
                            if (item.seasonNumber != null) putExtra(PlaybackActivity.EXTRA_SEASON, item.seasonNumber)
                            if (item.episodeNumber != null) putExtra(PlaybackActivity.EXTRA_EPISODE, item.episodeNumber)
                        }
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
                                    val isPoisonedDefault = isSeries &&
                                        item.seasonNumber == 1 && item.episodeNumber == 1 &&
                                        !Regex("\\s+-\\s+S\\d+E\\d+", RegexOption.IGNORE_CASE).containsMatchIn(item.title)
                                    val intent = Intent(this@PhoneHomeActivity, PlaybackActivity::class.java).apply {
                                        if (!isSeries) {
                                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                                        }
                                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId ?: -1)
                                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, item.id)
                                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl)
                                        putExtra(PlaybackActivity.EXTRA_RESTART, false)
                                        if (!isPoisonedDefault) {
                                            if (item.seasonNumber != null) putExtra(PlaybackActivity.EXTRA_SEASON, item.seasonNumber)
                                            if (item.episodeNumber != null) putExtra(PlaybackActivity.EXTRA_EPISODE, item.episodeNumber)
                                        }
                                    }
                                    startActivity(intent)
                                }
                                1 -> {
                                    positionRepo.clearPosition(item.id)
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

        // 0.6 Watch Later Section
        watchLaterSectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.sectionsContainer, true).apply {
            tvSectionTitle.text = "🕒 Watch Later"
            tvSectionAction.text = "Clear All"
            tvSectionAction.visibility = View.VISIBLE
            tvSectionTitle.setOnClickListener { showWatchlistDialog() }
            tvSectionAction.setOnClickListener {
                val wlRepo = com.frank.cleantvplayer.data.WatchLaterRepository.getInstance(this@PhoneHomeActivity)
                val count = wlRepo.getAll().size
                if (count == 0) {
                    Toast.makeText(this@PhoneHomeActivity, "Watchlist is already empty", Toast.LENGTH_SHORT).show()
                } else {
                    AlertDialog.Builder(this@PhoneHomeActivity)
                        .setTitle("Clear My Watch List?")
                        .setMessage("Remove all $count items from your Watch List?")
                        .setPositiveButton("Clear All") { _, _ ->
                            wlRepo.clearAll()
                            refreshWatchLater()
                            Toast.makeText(this@PhoneHomeActivity, "Watchlist cleared", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            }
            watchLaterAdapter = PhoneMediaAdapter(onItemLongClick = onMediaLongClick) { item ->
                openDetails(item)
            }
            rvSectionItems.layoutManager = LinearLayoutManager(this@PhoneHomeActivity, LinearLayoutManager.HORIZONTAL, false)
            rvSectionItems.adapter = watchLaterAdapter
            root.visibility = View.GONE
        }

        // 1. Live Channels Section
        liveSectionBinding = ItemPhoneSectionBinding.inflate(inflater, binding.sectionsContainer, true).apply {
            tvSectionTitle.text = "📡 Live Channels"
            tvSectionAction.text = "Full Guide"
            tvSectionAction.visibility = View.VISIBLE
            tvSectionAction.setOnClickListener {
                startActivity(Intent(this@PhoneHomeActivity, PhoneEpgActivity::class.java))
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

    private val onMediaLongClick: (MediaItem) -> Boolean = { item ->
        val wlRepo = com.frank.cleantvplayer.data.WatchLaterRepository.getInstance(this)
        val extras = mutableListOf<Pair<String, () -> Unit>>()
        if (wlRepo.isWatchLater(item.id)) {
            extras.add("Remove from Watch List" to {
                wlRepo.remove(item.id)
                refreshWatchLater()
                Toast.makeText(this, "Removed ${item.title} from Watch List", Toast.LENGTH_SHORT).show()
            })
            extras.add("Clear My Watch List" to {
                AlertDialog.Builder(this)
                    .setTitle("Clear My Watch List?")
                    .setMessage("Remove all ${wlRepo.getAll().size} items from your Watch List?")
                    .setPositiveButton("Clear All") { _, _ ->
                        wlRepo.clearAll()
                        refreshWatchLater()
                        Toast.makeText(this, "Watchlist cleared", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            })
        } else {
            extras.add("+ Add to Watch List" to {
                wlRepo.add(item)
                refreshWatchLater()
                Toast.makeText(this, "Added ${item.title} to Watch List", Toast.LENGTH_SHORT).show()
            })
        }
        com.frank.cleantvplayer.dvr.DvrUiDialogs.showMediaItemContextDialog(this, item, extras) {
            refreshDvr()
            refreshContinueWatching()
        }
        true
    }

    private fun openDetails(item: MediaItem) {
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
        loadPortalRows()
        refreshFavorites()
        refreshWatchLater()
        loadLiveChannels()
        loadMovies()
        loadSeries()
        refreshContinueWatching()
        refreshDvr()
        refreshImportedChannels()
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
        val ordered = com.frank.cleantvplayer.data.PortalMirrorHelper.orderPortalCategories(categories)
        var noteworthyChildIndex = -1
        ordered.forEach { category ->
            if (category.items.isEmpty()) return@forEach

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
                val openFeed = {
                    com.frank.cleantvplayer.util.NewEpisodesDialogHelper.show(
                        context = this,
                        items = category.items,
                        onOpenSeries = { item -> openDetails(item) }
                    )
                }
                sectionBinding.tvSectionTitle.setOnClickListener { openFeed() }
                sectionBinding.tvSectionAction.setOnClickListener { openFeed() }
            } else if (showViewAll) {
                sectionBinding.tvSectionAction.setOnClickListener {
                    showCategoryGrid(category.header, category.items, isWide)
                }
            }

            val adapter = PhoneMediaAdapter(category.items.toMutableList(), isWide = isWide, onItemLongClick = onMediaLongClick) { item ->
                openDetails(item)
            }
            sectionBinding.rvSectionItems.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
            sectionBinding.rvSectionItems.adapter = adapter
        }

        if (cwRoot != null && noteworthyChildIndex >= 0) {
            (cwRoot.parent as? android.view.ViewGroup)?.removeView(cwRoot)
            binding.portalRowsContainer.addView(cwRoot, (noteworthyChildIndex + 1).coerceAtMost(binding.portalRowsContainer.childCount))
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
                val rawChannels = apiClient.getLiveChannels(authRepository.token)
                com.frank.cleantvplayer.data.GlobalSearchHelper.updateCachedProviderChannels(rawChannels)
                com.frank.cleantvplayer.dvr.DvrScheduler.syncSeriesRulesWithEpg(this@PhoneHomeActivity, rawChannels)
                com.frank.cleantvplayer.dvr.DvrSeriesSyncWorker.schedule(this@PhoneHomeActivity)
                val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(this@PhoneHomeActivity)
                val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this@PhoneHomeActivity)
                val channels = chanPrefs.filterAndSort(rawChannels, favRepo)
                withContext(Dispatchers.Main) {
                    liveAdapter.updateChannels(channels)
                    liveSectionBinding?.rvSectionItems?.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    liveSectionBinding?.tvSectionErrorMessage?.text = "Failed to load live channels: ${e.message}"
                    liveSectionBinding?.layoutSectionError?.visibility = View.VISIBLE
                    liveSectionBinding?.rvSectionItems?.visibility = View.GONE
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
                val isSeries = pos.type.equals("SERIES", ignoreCase = true)
                val isPoisonedDefault = isSeries &&
                    pos.season == 1 && pos.episode == 1 &&
                    !Regex("\\s+-\\s+S\\d+E\\d+", RegexOption.IGNORE_CASE).containsMatchIn(pos.title)
                val intent = Intent(this, PlaybackActivity::class.java).apply {
                    if (!isSeries) {
                        putExtra(PlaybackActivity.EXTRA_STREAM_URL, pos.streamUrl)
                    }
                    putExtra(PlaybackActivity.EXTRA_TITLE, pos.title)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, pos.streamId)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_ID, pos.id)
                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, pos.type)
                    putExtra(PlaybackActivity.EXTRA_POSTER_URL, pos.posterUrl)
                    putExtra(PlaybackActivity.EXTRA_RESTART, false)
                    if (!isPoisonedDefault) {
                        if (pos.season != null) putExtra(PlaybackActivity.EXTRA_SEASON, pos.season)
                        if (pos.episode != null) putExtra(PlaybackActivity.EXTRA_EPISODE, pos.episode)
                    }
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
        val activeCount = com.frank.cleantvplayer.dvr.DvrServiceState.getSnapshot().size
        dvrSectionBinding?.tvSectionTitle?.text = "📼 DVR Recordings (${recordings.size})"
        dvrSectionBinding?.tvSectionAction?.text = "Scheduler"
        dvrSectionBinding?.tvSectionAction?.visibility = View.VISIBLE
        if (recordings.isNotEmpty()) {
            val items = recordings.map { rec ->
                MediaItem(
                    rawId = rec.id,
                    title = rec.title,
                    streamUrl = rec.filePath,
                    durationMs = rec.durationMs,
                    isLiveRaw = if (rec.isLive) 1 else 0,
                    explicitType = if (rec.source == "DOWNLOADED") "DOWNLOADED${rec.quality?.let { " • $it" } ?: ""}" else "RECORDING"
                )
            }
            dvrAdapter.updateItems(items)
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

    private fun refreshFavorites() {
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        val favItems = favRepo.getAllFavoriteMediaItems()
        if (favItems.isNotEmpty()) {
            favoritesSectionBinding?.tvSectionTitle?.text = "★ Favorites (${favItems.size})"
            favoritesAdapter.updateItems(favItems)
            favoritesSectionBinding?.root?.visibility = View.VISIBLE
        } else {
            favoritesSectionBinding?.root?.visibility = View.GONE
        }
    }

    private fun refreshWatchLater() {
        val wlRepo = com.frank.cleantvplayer.data.WatchLaterRepository.getInstance(this)
        val wlItems = wlRepo.getAll()
        if (wlItems.isNotEmpty()) {
            watchLaterSectionBinding?.tvSectionTitle?.text = "🕒 Watch Later (${wlItems.size})"
            watchLaterAdapter.updateItems(wlItems)
            watchLaterSectionBinding?.root?.visibility = View.VISIBLE
        } else {
            watchLaterSectionBinding?.root?.visibility = View.GONE
        }
    }

    private fun refreshImportedChannels() {
        val repo = com.frank.cleantvplayer.data.ImportedChannelRepository.getInstance(this)
        val channels = repo.getChannels()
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
            "Account & Subscription",
            "Watchlist",
            "Browse by Category",
            "Customer Support",
            "Live TV Guide",
            "DVR Scheduler",
            "Channel Options (Sort & Hide)",
            "Import channels (M3U)",
            "Backup & Restore Settings",
            "Clear Cache",
            "DaoTV Labs & Fallbacks",
            "Interface Mode (TV / Phone)",
            "Backend Diagnostics",
            "Server Settings",
            "Logout"
        )

        AlertDialog.Builder(this)
            .setTitle("Options & Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showAccountDialog()
                    1 -> showWatchlistDialog()
                    2 -> showCategoryDialog()
                    3 -> showSupportDialog()
                    4 -> startActivity(Intent(this, PhoneEpgActivity::class.java))
                    5 -> startActivity(Intent(this, com.frank.cleantvplayer.ui.DvrSchedulerActivity::class.java))
                    6 -> showChannelManagementDialog()
                    7 -> startActivity(Intent(this, com.frank.cleantvplayer.ui.ImportM3uActivity::class.java))
                    8 -> showBackupRestoreDialog()
                    9 -> showClearCacheDialog()
                    10 -> showLabsDialog()
                    11 -> showInterfaceModeDialog()
                    12 -> showDiagnosticsDialog()
                    13 -> showServerSettingsDialog()
                    14 -> {
                        authRepository.logout()
                        startActivity(Intent(this, LoginActivity::class.java))
                        finish()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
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
            onChanged = { refreshWatchLater() }
        )
    }

    private fun showHamburgerMenuDialog() {
        val menuItems = arrayOf(
            "Watchlist",
            "Channel Options (Sort & Hide)",
            "Import channels (M3U)",
            "Backup & Restore Settings",
            "DaoTV Labs & Fallbacks",
            "Interface Mode (TV / Phone)"
        )
        AlertDialog.Builder(this)
            .setTitle("DaoTV Menu")
            .setItems(menuItems) { _, which ->
                when (which) {
                    0 -> showWatchlistDialog()
                    1 -> showChannelManagementDialog()
                    2 -> startActivity(Intent(this, com.frank.cleantvplayer.ui.ImportM3uActivity::class.java))
                    3 -> showBackupRestoreDialog()
                    4 -> showLabsDialog()
                    5 -> showInterfaceModeDialog()
                }
            }
            .setNegativeButton("Close", null)
            .show()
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
        val options = arrayOf(
            "Export Settings to File",
            "Import Settings from File"
        )
        AlertDialog.Builder(this)
            .setTitle("Backup & Restore Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> exportSettingsLauncher.launch("daotv_backup_${System.currentTimeMillis()}.json")
                    1 -> importSettingsLauncher.launch(arrayOf("application/json", "text/*"))
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showLabsDialog() {
        val labels = arrayOf(
            "Thai Subtitle Scraper / Local Import",
            "Thai Voice Search (th-TH)",
            "Aggressive Client Retry & Dialogs",
            "Local Offline Favorites Cache",
            "Background DVR Engine"
        )
        val checked = booleanArrayOf(
            com.frank.cleantvplayer.util.FallbackPreferences.isThaiSubtitlesEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isThaiVoiceSearchEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isAggressiveRetryEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isLocalFavoritesCacheEnabled(this),
            com.frank.cleantvplayer.util.FallbackPreferences.isDvrEnabled(this)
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
                Toast.makeText(this, "Playback buffer set to: $chosen", Toast.LENGTH_SHORT).show()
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

    private fun showCategoryDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val tags = apiClient.getTags(authRepository.token)
            withContext(Dispatchers.Main) {
                if (tags.isNotEmpty()) {
                    val tagNames = tags.map { it.name }.toTypedArray()
                    AlertDialog.Builder(this@PhoneHomeActivity)
                        .setTitle("Browse by Category")
                        .setItems(tagNames) { _, which ->
                            val chosenTag = tags[which]
                            Toast.makeText(this@PhoneHomeActivity, "Selected: ${chosenTag.name}", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("Close", null)
                        .show()
                } else {
                    Toast.makeText(this@PhoneHomeActivity, "No categories returned from server", Toast.LENGTH_SHORT).show()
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

        val report = StringBuilder()
            .append("DaoTV Diagnostics:\n\n")
            .append("App Version: ").append(com.frank.cleantvplayer.BuildConfig.VERSION_NAME)
            .append(" (code ").append(com.frank.cleantvplayer.BuildConfig.VERSION_CODE).append(")\n")
            .append("Base URL: ").append(config.baseUrl).append("\n")
            .append("Playback buffer: ").append(bufferPreset).append("\n")
            .append("Session Token: ").append(maskedToken).append("\n")
            .append("Device Mode: ").append(DeviceModeManager.getInterfaceMode(this)).append("\n")
            .append("Is TV Mode: ").append(DeviceModeManager.isTv(this)).append("\n")
            .append("Google Cast: ").append(com.frank.cleantvplayer.cast.CastManager.getDiagnosticsString()).append("\n\n")
            .append("--- Dynamic Portal Rows (D6) ---\n")
            .append("• Endpoint: /4/home/<token>\n")
            .append("• Categories Rendered: ").append(portalCategoriesLoaded.size)
            .append(if (portalCategoriesLoaded.isNotEmpty()) " (${portalCategoriesLoaded.joinToString(", ") { it.header }})" else " (Using standard fallback rows)")
            .append("\n\n")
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
                ProviderConfig.saveOverrides(this, etBaseUrl.text.toString().trim(), etUserAgent.text.toString().trim())
                MediaApiClient.getInstance(this).reloadConfig()
                Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
                loadAllData()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
