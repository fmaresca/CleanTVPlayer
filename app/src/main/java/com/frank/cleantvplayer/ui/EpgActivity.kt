package com.frank.cleantvplayer.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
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
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.EpgGroup
import com.frank.cleantvplayer.data.EpgListItem
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ActivityEpgBinding
import com.frank.cleantvplayer.databinding.ItemEpgChannelBinding
import com.frank.cleantvplayer.databinding.ItemEpgHeaderBinding
import com.frank.cleantvplayer.dvr.DvrScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EpgActivity : FragmentActivity() {
    companion object {
        const val EXTRA_CATEGORY_FILTER = "extra_category_filter"
        const val EXTRA_INITIAL_SEARCH_QUERY = "extra_initial_search_query"
    }

    private lateinit var binding: ActivityEpgBinding
    private lateinit var apiClient: MediaApiClient
    private lateinit var authRepository: AuthRepository
    private val epgItems = mutableListOf<EpgListItem>()
    private var groupedChannels: List<EpgGroup> = emptyList()
    private val collapsedHeaders = mutableSetOf<String>()
    private var showFavoritesOnly = false
    private var categoryFilter: String? = null
    private var currentSearchQuery = ""
    private var savedScrollPosition = 0
    private var lastFocusedEpgPos = RecyclerView.NO_POSITION
    private var lastFocusedEpgOffset = 0
    private var pendingRestoreEpgFocus = false
    private lateinit var adapter: EpgAdapter

    private var isTvMode: Boolean = false
    private var pipPlayer: androidx.media3.exoplayer.ExoPlayer? = null
    private var pipAnalyticsListener: androidx.media3.exoplayer.analytics.AnalyticsListener? = null
    private var isPipMuted: Boolean = true
    private var currentPreviewChannel: Channel? = null
    private var currentPreviewChannelId: String? = null
    private val previewHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var previewDebounceRunnable: Runnable? = null
    private val voiceSearchLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val spoken = com.frank.cleantvplayer.ui.search.VoiceSearchHelper.extractQuery(result)
            if (spoken != null) {
                binding.epgSearchBar.setQueryText(spoken, triggerSearch = true, isSubmit = true)
            } else {
                binding.epgSearchBar.focusSearchInput()
            }
        }
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted && !isFinishing && !isDestroyed) {
                android.app.AlertDialog.Builder(this)
                    .setTitle("Notifications Disabled")
                    .setMessage("EPG reminders will still appear inside the app, or you can enable system notifications in Settings.")
                    .setPositiveButton("Open Settings") { _, _ ->
                        try {
                            val intent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                            }
                            startActivity(intent)
                        } catch (_: Exception) {}
                    }
                    .setNegativeButton("OK", null)
                    .show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedLowVisionMode = com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.isLowVisionModeEnabled(this)

        val isTv = com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)
        isTvMode = isTv
        if (isTv) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        binding = ActivityEpgBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.frank.cleantvplayer.util.PlayerUxPreferences.applyOverscanPadding(this, binding.root)

        if (isTv) {
            setupTvPreview()
        }
        setupHeaderButtonFocus(binding.btnEpgFavoritesFilter)
        setupHeaderButtonFocus(binding.btnEpgDvrSchedule)

        apiClient = MediaApiClient.getInstance(this)
        authRepository = AuthRepository(this)
        categoryFilter = intent.getStringExtra(EXTRA_CATEGORY_FILTER)?.trim()?.takeIf { it.isNotBlank() }
        if (categoryFilter != null) {
            binding.tvEpgHeader.text = "Live TV — $categoryFilter"
        }

        binding.btnEpgDvrSchedule.setOnClickListener {
            startActivity(Intent(this, DvrSchedulerActivity::class.java))
        }
        binding.btnEpgFavoritesFilter.setOnClickListener {
            showFavoritesOnly = !showFavoritesOnly
            updateFavoritesFilterButton()
            applyEpgFilter()
        }
        updateFavoritesFilterButton()

        binding.epgSearchBar.configure(
            categoryLabel = "Live TV",
            historyScopeKey = "epg_live",
            hintText = "🔍 Search Live TV (city, callsign, program, #)...",
            allowEverythingScope = true,
            quickChips = listOf("New York", "Los Angeles", "News", "Sports", "Local")
        )
        binding.epgSearchBar.onVoiceRequested = { prompt ->
            com.frank.cleantvplayer.ui.search.VoiceSearchHelper.launch(
                this,
                voiceSearchLauncher,
                prompt,
                binding.epgSearchBar.etQuery
            )
        }
        binding.epgSearchBar.onQueryChanged = { query, scope, isSubmit ->
            if (scope == com.frank.cleantvplayer.ui.search.CategorySearchBarView.SearchScope.EVERYTHING && query.isNotBlank()) {
                startActivity(
                    com.frank.cleantvplayer.ui.search.ScopedSearchActivity.createIntent(
                        this,
                        com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_EVERYTHING,
                        query
                    )
                )
                binding.epgSearchBar.setScope(com.frank.cleantvplayer.ui.search.CategorySearchBarView.SearchScope.THIS_CATEGORY)
            } else {
                if (currentSearchQuery.isBlank() && query.isNotBlank()) {
                    val lm = binding.rvEpgChannels.layoutManager as? LinearLayoutManager
                    savedScrollPosition = lm?.findFirstVisibleItemPosition() ?: 0
                }
                currentSearchQuery = query
                applyEpgFilter(moveFocusToFirstChannel = isSubmit)
            }
        }
        binding.epgSearchBar.onBackCleared = {
            currentSearchQuery = ""
            applyEpgFilter()
            binding.rvEpgChannels.post {
                (binding.rvEpgChannels.layoutManager as? LinearLayoutManager)
                    ?.scrollToPositionWithOffset(savedScrollPosition, 0)
            }
        }
        intent.getStringExtra(EXTRA_INITIAL_SEARCH_QUERY)?.trim()?.takeIf { it.isNotBlank() }?.let { initial ->
            currentSearchQuery = initial
            binding.epgSearchBar.setQueryText(initial, triggerSearch = false, isSubmit = false)
        }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.epgSearchBar.handleBackPress()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })

        adapter = EpgAdapter(epgItems,
            onHeaderClick = { headerTitle ->
                if (!collapsedHeaders.add(headerTitle)) {
                    collapsedHeaders.remove(headerTitle)
                }
                applyEpgFilter()
            },
            onChannelClick = { channel ->
                releasePipPlayer()
                val intent = Intent(this, PlaybackActivity::class.java).apply {
                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                    putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                    putExtra(PlaybackActivity.EXTRA_POSTER_URL, channel.logoUrl)
                }
                startActivity(intent)
            },
            onChannelFocused = { channel ->
                if (isTvMode) {
                    updatePreviewMetadata(channel)
                    schedulePreview(channel)
                }
            },
            onRecordClick = { channel ->
                val currentProgram = channel.programs.firstOrNull()
                val startEpoch = currentProgram?.startEpochMs ?: System.currentTimeMillis()
                val progTitle = currentProgram?.title ?: channel.name
                val remRepo = com.frank.cleantvplayer.data.ReminderRepository.getInstance(this)
                val isRem = remRepo.isReminderSet(channel.id, startEpoch)

                val options = arrayOf(
                    if (isRem) "Remove Reminder (⏰ Set)" else "Set Reminder (⏰ Remind Me)",
                    "Watch with another channel (Split Screen)",
                    "Schedule DVR Recording",
                    "Schedule Series Recording",
                    "Fix Channel Match / Logo"
                )

                android.app.AlertDialog.Builder(this)
                    .setTitle(progTitle)
                    .setItems(options) { _, which ->
                        when (which) {
                            0 -> {
                                val remId = "${channel.id}_$startEpoch"
                                if (isRem) {
                                    remRepo.removeReminder(remId)
                                    com.frank.cleantvplayer.util.ReminderNotificationManager.cancelReminderAlarm(this, remId)
                                    android.widget.Toast.makeText(this, "Reminder removed", android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    val remItem = com.frank.cleantvplayer.data.ReminderItem(
                                        id = remId,
                                        channelId = channel.id,
                                        channelName = channel.name,
                                        programTitle = progTitle,
                                        startEpochMs = startEpoch,
                                        endEpochMs = currentProgram?.endEpochMs ?: (startEpoch + 3600000L)
                                    )
                                    remRepo.addReminder(remItem)
                                    com.frank.cleantvplayer.util.ReminderNotificationManager.scheduleReminderAlarm(this, remItem)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        com.frank.cleantvplayer.util.ReminderNotificationManager.shouldRequestNotificationPermission(this)
                                    ) {
                                        com.frank.cleantvplayer.util.ReminderNotificationManager.markNotificationPermissionAsked(this)
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                    android.widget.Toast.makeText(this, "Reminder set for $progTitle", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                            1 -> {
                                val intent = Intent(this, PlaybackActivity::class.java).apply {
                                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                                    putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
                                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                                    putExtra(PlaybackActivity.EXTRA_POSTER_URL, channel.logoUrl)
                                    putExtra(PlaybackActivity.EXTRA_START_MULTIVIEW, true)
                                }
                                startActivity(intent)
                            }
                            2 -> {
                                val duration = if (currentProgram != null && currentProgram.endEpochMs > startEpoch) {
                                    currentProgram.endEpochMs - startEpoch
                                } else {
                                    3600000L
                                }
                                DvrScheduler.showScheduleDialog(
                                    this,
                                    channel.name + (currentProgram?.let { " - ${it.title}" } ?: ""),
                                    channel.streamUrl,
                                    channel.streamId,
                                    true,
                                    startEpoch,
                                    duration
                                )
                            }
                            3 -> {
                                val seriesTimes = channel.programs
                                    .filter { it.title.equals(progTitle, ignoreCase = true) }
                                    .map { Pair(it.startEpochMs, (it.endEpochMs - it.startEpochMs).coerceAtLeast(1800000L)) }
                                val count = DvrScheduler.scheduleSeries(this, progTitle, channel.streamUrl, channel.streamId, seriesTimes)
                                if (count > 0) {
                                    android.widget.Toast.makeText(this, "Scheduled $count upcoming episode(s) for series: $progTitle", android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                            4 -> {
                                ChannelMatchDialogHelper.show(this, channel.name) {
                                    if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount)
                                }
                            }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )

        binding.rvEpgChannels.layoutManager = LinearLayoutManager(this)
        binding.rvEpgChannels.adapter = adapter
        binding.rvEpgChannels.addItemDecoration(StickyHeaderItemDecoration(adapter))

        loadChannels()
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this).addChangeListener(favoritesChangeListener)
    }

    override fun onDestroy() {
        releasePipPlayer()
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this).removeChangeListener(favoritesChangeListener)
        super.onDestroy()
    }

    override fun onStop() {
        releasePipPlayer()
        super.onStop()
    }

    private fun setupTvPreview() {
        binding.epgPreviewContainer.visibility = View.VISIBLE
        binding.epgPipPlayerView.useController = false
        binding.btnEpgPipMute.setOnClickListener { togglePipMute() }
        binding.btnEpgPipMute.setOnFocusChangeListener { _, hasFocus -> applyPipMuteStyle(hasFocus) }
        applyPipMuteStyle(false)
        binding.btnEpgPipRetry.setOnFocusChangeListener { v, hasFocus ->
            v.background = android.graphics.drawable.GradientDrawable().apply {
                setColor(androidx.core.content.ContextCompat.getColor(this@EpgActivity, R.color.accent_gold))
                cornerRadius = (6 * resources.displayMetrics.density)
                if (hasFocus) setStroke((3 * resources.displayMetrics.density).toInt(), android.graphics.Color.WHITE)
            }
            v.scaleX = if (hasFocus) 1.06f else 1.0f
            v.scaleY = if (hasFocus) 1.06f else 1.0f
        }
        binding.btnEpgPipRetry.setOnClickListener {
            currentPreviewChannel?.let { ch ->
                currentPreviewChannelId = null
                startPipPreview(ch)
            }
        }
    }

    private fun setupHeaderButtonFocus(btn: android.widget.Button) {
        val d = resources.displayMetrics.density
        btn.setOnFocusChangeListener { v, hasFocus ->
            v.scaleX = if (hasFocus) 1.06f else 1.0f
            v.scaleY = if (hasFocus) 1.06f else 1.0f
            v.elevation = if (hasFocus) 8f * d else 0f
            (v as? android.widget.Button)?.let {
                it.foreground = if (hasFocus) {
                    android.graphics.drawable.GradientDrawable().apply {
                        setColor(android.graphics.Color.TRANSPARENT)
                        cornerRadius = 6f * d
                        setStroke((3 * d).toInt(), android.graphics.Color.WHITE)
                    }
                } else null
            }
        }
    }

    private fun applyPipMuteStyle(hasFocus: Boolean) {
        val d = resources.displayMetrics.density
        binding.btnEpgPipMute.background = android.graphics.drawable.GradientDrawable().apply {
            setColor(if (isPipMuted) android.graphics.Color.parseColor("#CC3A2525") else android.graphics.Color.parseColor("#CC1E3A5F"))
            cornerRadius = 6f * d
            setStroke(
                ((if (hasFocus) 3 else 1) * d).toInt(),
                if (hasFocus) androidx.core.content.ContextCompat.getColor(this@EpgActivity, R.color.accent_gold)
                else android.graphics.Color.parseColor("#66FFFFFF")
            )
        }
    }

    private fun togglePipMute() {
        isPipMuted = !isPipMuted
        pipPlayer?.volume = if (isPipMuted) 0f else 1f
        binding.btnEpgPipMute.text = if (isPipMuted) "Muted" else "Audio On"
        applyPipMuteStyle(binding.btnEpgPipMute.hasFocus())
    }

    private fun updatePreviewMetadata(channel: Channel) {
        currentPreviewChannel = channel
        val displayName = com.frank.cleantvplayer.data.EpgSanitizer.displayChannelName(channel)
        binding.tvPreviewChannelName.text = displayName
        val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(channel)
        val prog = info.nowProgram
        val next = info.nextProgram
        if (prog != null) {
            binding.tvPreviewProgramTitle.text = prog.title
            val validTimes = prog.startEpochMs > 0L && prog.endEpochMs > 0L && prog.endEpochMs > prog.startEpochMs
            if (validTimes) {
                val sdf = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).apply {
                    timeZone = java.util.TimeZone.getDefault()
                }
                binding.tvPreviewProgramTime.text =
                    "${sdf.format(java.util.Date(prog.startEpochMs))} - ${sdf.format(java.util.Date(prog.endEpochMs))}"
                binding.tvPreviewProgramTime.visibility = View.VISIBLE
            } else if (prog.title.trimStart().startsWith("Live", ignoreCase = true)) {
                binding.tvPreviewProgramTime.visibility = View.GONE
            } else {
                binding.tvPreviewProgramTime.text = "Live"
                binding.tvPreviewProgramTime.visibility = View.VISIBLE
            }
        } else if (next != null) {
            binding.tvPreviewProgramTitle.text = "Next: ${next.title}"
            binding.tvPreviewProgramTime.text = if (next.startEpochMs > 0L) {
                java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(next.startEpochMs))
            } else "Upcoming"
            binding.tvPreviewProgramTime.visibility = View.VISIBLE
        } else {
            binding.tvPreviewProgramTitle.text = "Guide unavailable"
            binding.tvPreviewProgramTime.text = "Guide unavailable"
            binding.tvPreviewProgramTime.visibility = View.VISIBLE
        }
    }

    private fun schedulePreview(channel: Channel) {
        if (currentPreviewChannelId == channel.id && pipPlayer?.isPlaying == true) return
        previewDebounceRunnable?.let { previewHandler.removeCallbacks(it) }
        previewDebounceRunnable = Runnable {
            if (!isFinishing && !isDestroyed) {
                startPipPreview(channel)
            }
        }.also {
            previewHandler.postDelayed(it, 650L)
        }
    }

    private fun ensurePipPlayer(): androidx.media3.exoplayer.ExoPlayer {
        pipPlayer?.let { return it }
        val preset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this)
        val ua = ProviderConfig.load(this).userAgent
        val httpFactory = PlaybackActivity.buildHttpDataSourceFactory(ua, emptyMap(), preset)
        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
            .setDataSourceFactory(httpFactory)
            .setLoadErrorHandlingPolicy(androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy())
        val bufferConfig = PlaybackActivity.resolveBufferConfig(preset, null, isImported = false)
        val loadControl = PlaybackActivity.buildSharedLoadControl(bufferConfig, timeshiftBackBufferMs = 0)
        val audioAttrs = androidx.media3.common.AudioAttributes.Builder()
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val exo = androidx.media3.exoplayer.ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, false)
            .build()
        exo.volume = if (isPipMuted) 0f else 1f
        val analytics = com.frank.cleantvplayer.util.BufferDiagnosticsTracker.createAnalyticsListener { null }
        pipAnalyticsListener = analytics
        exo.addAnalyticsListener(analytics)
        exo.addListener(object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                binding.epgPipLoading.visibility =
                    if (state == androidx.media3.common.Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (state == androidx.media3.common.Player.STATE_READY) {
                    binding.epgPipOverlayLogo.visibility = View.GONE
                    binding.epgPipOverlayText.visibility = View.GONE
                    binding.btnEpgPipRetry.visibility = View.GONE
                }
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                binding.epgPipLoading.visibility = View.GONE
                binding.epgPipOverlayLogo.visibility = View.VISIBLE
                binding.epgPipOverlayText.text = "Preview unavailable"
                binding.epgPipOverlayText.visibility = View.VISIBLE
                binding.btnEpgPipRetry.visibility = View.VISIBLE
            }
        })
        binding.epgPipPlayerView.player = exo
        pipPlayer = exo
        return exo
    }

    private fun startPipPreview(channel: Channel) {
        if (currentPreviewChannelId == channel.id && pipPlayer?.isPlaying == true) return
        currentPreviewChannelId = channel.id
        com.frank.cleantvplayer.util.ChannelLogoHelper.loadChannelLogo(
            binding.epgPipOverlayLogo,
            channel.logoUrl,
            channel.name
        )
        binding.epgPipOverlayLogo.visibility = View.GONE
        binding.epgPipOverlayText.visibility = View.GONE
        binding.btnEpgPipRetry.visibility = View.GONE
        binding.epgPipLoading.visibility = View.VISIBLE

        lifecycleScope.launch {
            val streamUrl = withContext(Dispatchers.IO) {
                try {
                    val token = AuthRepository(this@EpgActivity).token
                    val links = MediaApiClient.getInstance(this@EpgActivity).getLiveLinks(channel.streamId, token)
                    links?.let { it.sdLink ?: it.hdLink ?: it.uhdLink ?: it.url } ?: channel.streamUrl
                } catch (_: Exception) {
                    channel.streamUrl
                }
            }
            if (isFinishing || isDestroyed || currentPreviewChannelId != channel.id) return@launch
            if (streamUrl.isNullOrBlank()) {
                binding.epgPipLoading.visibility = View.GONE
                binding.epgPipOverlayLogo.visibility = View.VISIBLE
                binding.epgPipOverlayText.text = "Preview unavailable"
                binding.epgPipOverlayText.visibility = View.VISIBLE
                binding.btnEpgPipRetry.visibility = View.VISIBLE
                return@launch
            }
            val exo = ensurePipPlayer()
            exo.setMediaItem(androidx.media3.common.MediaItem.fromUri(android.net.Uri.parse(streamUrl)))
            exo.prepare()
            exo.playWhenReady = true
        }
    }

    private fun releasePipPlayer() {
        previewDebounceRunnable?.let { previewHandler.removeCallbacks(it) }
        previewDebounceRunnable = null
        currentPreviewChannelId = null
        if (::binding.isInitialized) {
            binding.epgPipPlayerView.player = null
        }
        pipPlayer?.let { exo ->
            pipAnalyticsListener?.let { exo.removeAnalyticsListener(it) }
            exo.stop()
            exo.release()
        }
        pipAnalyticsListener = null
        pipPlayer = null
    }

    private val favoritesChangeListener: () -> Unit = {
        if (!isFinishing && !isDestroyed && ::adapter.isInitialized && epgItems.isNotEmpty()) {
            adapter.notifyItemRangeChanged(0, epgItems.size)
        }
    }

    override fun onPause() {
        releasePipPlayer()
        val rv = binding.rvEpgChannels
        val focused = currentFocus
        pendingRestoreEpgFocus = false
        if (focused != null) {
            val vh = rv.findContainingViewHolder(focused)
            if (vh != null && vh.bindingAdapterPosition != RecyclerView.NO_POSITION) {
                lastFocusedEpgPos = vh.bindingAdapterPosition
                lastFocusedEpgOffset = vh.itemView.top
                pendingRestoreEpgFocus = true
            }
        }
        super.onPause()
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
        com.frank.cleantvplayer.util.ReminderNotificationManager.checkAndShowDueReminders(this)
        if (pendingRestoreEpgFocus && epgItems.isNotEmpty()) {
            val target = lastFocusedEpgPos.coerceIn(0, epgItems.size - 1)
            val offset = lastFocusedEpgOffset
            val lm = binding.rvEpgChannels.layoutManager as? LinearLayoutManager
            lm?.scrollToPositionWithOffset(target, offset)
            binding.rvEpgChannels.post {
                binding.rvEpgChannels.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                    ?: binding.rvEpgChannels.requestFocus()
            }
        }
        if (groupedChannels.isEmpty() || com.frank.cleantvplayer.data.EpgCategoryHelper.isStale()) {
            loadChannels()
        }
    }

    private fun updateFavoritesFilterButton() {
        val gold = androidx.core.content.ContextCompat.getColor(this, R.color.accent_gold)
        val dark = androidx.core.content.ContextCompat.getColor(this, R.color.background_dark)
        val cardBg = androidx.core.content.ContextCompat.getColor(this, R.color.card_background)
        val white = androidx.core.content.ContextCompat.getColor(this, R.color.text_white)
        binding.btnEpgFavoritesFilter.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (showFavoritesOnly) gold else cardBg
        )
        binding.btnEpgFavoritesFilter.setTextColor(if (showFavoritesOnly) dark else white)
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (!::binding.isInitialized) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            android.view.KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (com.frank.cleantvplayer.util.DeviceModeManager.isTv(this) &&
                    event != null && (event.isLongPress || event.repeatCount >= 4) &&
                    com.frank.cleantvplayer.util.PlayerUxPreferences.isHoldLeftJumpToTopEnabled(this)
                ) {
                    (binding.rvEpgChannels.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(0, 0)
                    binding.rvEpgChannels.post {
                        binding.rvEpgChannels.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                    }
                    return true
                }
            }
            android.view.KeyEvent.KEYCODE_SEARCH -> {
                binding.epgSearchBar.focusSearchInput()
                return true
            }
            android.view.KeyEvent.KEYCODE_MENU -> {
                binding.btnEpgFavoritesFilter.performClick()
                return true
            }
            android.view.KeyEvent.KEYCODE_CHANNEL_UP -> {
                jumpEpgListBy(-8)
                return true
            }
            android.view.KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                jumpEpgListBy(8)
                return true
            }
            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                jumpEpgListBy(12)
                return true
            }
            android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> {
                jumpEpgListBy(-12)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun jumpEpgListBy(delta: Int) {
        val rv = binding.rvEpgChannels
        val count = rv.adapter?.itemCount ?: 0
        if (count <= 0) return
        val lm = rv.layoutManager as? LinearLayoutManager ?: return
        val cur = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
        val target = (cur + delta).coerceIn(0, count - 1)
        lm.scrollToPositionWithOffset(target, 0)
        rv.post {
            rv.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
        }
    }

    private fun applyEpgFilter(moveFocusToFirstChannel: Boolean = false) {
        if (!::binding.isInitialized || !::adapter.isInitialized) return
        val allUnique = groupedChannels.flatMap { it.channels }.distinctBy { it.id }
        val customGroups = com.frank.cleantvplayer.data.CustomChannelGroupsStore.toEpgGroups(this, allUnique)
        val sportsMode = com.frank.cleantvplayer.data.LiveSportsHelper.isSportsModeEnabled(this)
        val mergedGroups = if (customGroups.isEmpty()) groupedChannels else customGroups + groupedChannels
        val baseGroups = if (showFavoritesOnly) {
            val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
            val favIds = favRepo.getFavoriteLiveChannelRecords().map { it.id }.toSet()
            val favChannels = allUnique
                .filter { it.id in favIds }
                .sortedWith(compareBy<Channel, String>(String.CASE_INSENSITIVE_ORDER) { it.name.trim() }.thenBy { it.id })
            if (favChannels.isEmpty()) emptyList()
            else listOf(EpgGroup("Favorite Live TV (${favChannels.size})", favChannels))
        } else if (categoryFilter != null) {
            mergedGroups.filter { !it.isFavorites && it.title.equals(categoryFilter, ignoreCase = true) }
        } else if (sportsMode) {
            groupedChannels.mapNotNull { g ->
                val hits = g.channels.filter {
                    com.frank.cleantvplayer.data.LiveSportsHelper.isSportsChannel(it, g.title)
                }
                if (hits.isEmpty()) null else EpgGroup(g.title, hits)
            }
        } else {
            mergedGroups
        }

        val q = currentSearchQuery.trim()
        lifecycleScope.launch {
            val (groupsToDisplay, totalMatches) = withContext(Dispatchers.Default) {
                if (q.isBlank()) {
                    baseGroups to baseGroups.sumOf { it.channels.size }
                } else {
                    var runningIndex = 0
                    val filtered = baseGroups.mapNotNull { group ->
                        val hits = group.channels.mapNotNull { ch ->
                            runningIndex++
                            if (com.frank.cleantvplayer.data.SearchMatcher.matchesChannel(ch, q, runningIndex)) ch else null
                        }
                        if (hits.isEmpty()) null else EpgGroup("${group.title} (${hits.size})", hits)
                    }
                    filtered to filtered.sumOf { it.channels.size }
                }
            }
            val effectiveCollapsed = if (q.isNotBlank()) emptySet() else collapsedHeaders
            val flattened = EpgCategoryHelper.flattenGroups(groupsToDisplay, effectiveCollapsed)
            val oldList = epgItems.toList()
            val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldList.size
                override fun getNewListSize(): Int = flattened.size
                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                    val o = oldList[oldItemPosition]
                    val n = flattened[newItemPosition]
                    return when {
                        o is EpgListItem.Header && n is EpgListItem.Header -> o.title == n.title
                        o is EpgListItem.ChannelItem && n is EpgListItem.ChannelItem -> o.channel.id == n.channel.id
                        else -> false
                    }
                }
                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                    oldList[oldItemPosition] == flattened[newItemPosition]
            })
            epgItems.clear()
            epgItems.addAll(flattened)
            diff.dispatchUpdatesTo(adapter)
            binding.epgSearchBar.updateResultStatus(totalMatches, "channels")

            if (groupsToDisplay.isEmpty()) {
                val diag = apiClient.diagnosticsMap["getLiveChannels"]
                val netErr = (diag?.lastStatusCode ?: 200) !in 200..299 || !diag?.lastErrorMessage.isNullOrBlank()
                binding.tvEmptyState.text = when {
                    q.isNotBlank() -> ""
                    showFavoritesOnly && groupedChannels.isNotEmpty() -> "No favorite Live TV channels yet."
                    netErr -> "Couldn't load channels — check connection\n(Tap to retry)"
                    else -> "No channels available."
                }
                binding.tvEmptyState.setOnClickListener { if (!showFavoritesOnly && q.isBlank()) loadChannels() }
                binding.tvEmptyState.visibility = if (q.isNotBlank()) View.GONE else View.VISIBLE
                binding.rvEpgChannels.visibility = View.GONE
            } else {
                binding.tvEmptyState.visibility = View.GONE
                binding.rvEpgChannels.visibility = View.VISIBLE
                if (moveFocusToFirstChannel && q.isNotBlank()) {
                    pendingRestoreEpgFocus = false
                    binding.rvEpgChannels.post {
                        val firstChanIdx = epgItems.indexOfFirst { it is EpgListItem.ChannelItem }.coerceAtLeast(0)
                        binding.rvEpgChannels.findViewHolderForAdapterPosition(firstChanIdx)?.itemView?.requestFocus()
                            ?: binding.rvEpgChannels.requestFocus()
                    }
                } else if (pendingRestoreEpgFocus && epgItems.isNotEmpty()) {
                    pendingRestoreEpgFocus = false
                    val target = lastFocusedEpgPos.coerceIn(0, epgItems.size - 1)
                    val offset = lastFocusedEpgOffset
                    val lm = binding.rvEpgChannels.layoutManager as? LinearLayoutManager
                    lm?.scrollToPositionWithOffset(target, offset)
                    binding.rvEpgChannels.post {
                        binding.rvEpgChannels.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                            ?: binding.rvEpgChannels.requestFocus()
                    }
                }
            }
        }
    }

    private fun loadChannels() {
        if (!::apiClient.isInitialized || !::authRepository.isInitialized) return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val groups = EpgCategoryHelper.loadGroupedChannels(this@EpgActivity, apiClient, authRepository.token)
                withContext(Dispatchers.Main) {
                    if (groups.isEmpty() && groupedChannels.isNotEmpty()) {
                        android.widget.Toast.makeText(
                            this@EpgActivity,
                            "Showing cached guide — refresh failed",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        return@withContext
                    }
                    groupedChannels = groups
                    applyEpgFilter()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("DaoTV_Epg", "Failed to load EPG channels", e)
                withContext(Dispatchers.Main) {
                    if (groupedChannels.isEmpty()) {
                        binding.tvEmptyState.text = "Couldn't load channels — check connection\n(Tap to retry)"
                        binding.tvEmptyState.setOnClickListener { loadChannels() }
                        binding.tvEmptyState.visibility = android.view.View.VISIBLE
                        binding.rvEpgChannels.visibility = android.view.View.GONE
                    }
                }
            }
        }
    }

    class EpgAdapter(
        private val items: List<EpgListItem>,
        private val onHeaderClick: (String) -> Unit,
        private val onChannelClick: (Channel) -> Unit,
        private val onChannelFocused: (Channel) -> Unit = {},
        private val onRecordClick: (Channel) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>(), StickyHeaderItemDecoration.StickyHeaderAdapter {

        companion object {
            private const val VIEW_TYPE_HEADER = 0
            private const val VIEW_TYPE_CHANNEL = 1
        }

        class HeaderViewHolder(val binding: ItemEpgHeaderBinding) : RecyclerView.ViewHolder(binding.root)
        class ViewHolder(val binding: ItemEpgChannelBinding) : RecyclerView.ViewHolder(binding.root)

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is EpgListItem.Header -> VIEW_TYPE_HEADER
            is EpgListItem.ChannelItem -> VIEW_TYPE_CHANNEL
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == VIEW_TYPE_HEADER) {
                HeaderViewHolder(ItemEpgHeaderBinding.inflate(inflater, parent, false))
            } else {
                ViewHolder(ItemEpgChannelBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = items[position]) {
                is EpgListItem.Header -> {
                    val h = holder as HeaderViewHolder
                    h.binding.tvHeaderTitle.text = item.title
                    h.binding.tvHeaderCount.text = "${item.count}"
                    h.binding.tvHeaderChevron.text = if (item.isCollapsed) "▶" else "▼"
                    h.itemView.setOnClickListener { onHeaderClick(item.title) }
                }
                is EpgListItem.ChannelItem -> {
                    val h = holder as ViewHolder
                    val channel = item.channel
                    val ctx = h.itemView.context
                    val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(ctx)
                    val isFav = favRepo.isFavorite("LIVE", channel.id)
                    val displayName = com.frank.cleantvplayer.data.EpgSanitizer.displayChannelName(channel)
                    h.binding.tvChannelName.text = if (isFav) "★ $displayName" else displayName

                    val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(channel)
                    val currentProgram = info.nowProgram
                    val descHint = info.description.trim().take(90).takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                    if (currentProgram != null) {
                        h.binding.tvProgramTitle.text = "${currentProgram.title}$descHint"
                        h.binding.tvProgramTitle.setTextColor(android.graphics.Color.WHITE)
                        h.binding.tvProgramTitle.setTypeface(null, android.graphics.Typeface.BOLD)
                        if (currentProgram.startEpochMs <= 0L ||
                            currentProgram.endEpochMs <= 0L ||
                            currentProgram.endEpochMs <= currentProgram.startEpochMs
                        ) {
                            if (currentProgram.title.trimStart().startsWith("Live", ignoreCase = true)) {
                                h.binding.tvProgramTime.visibility = View.GONE
                            } else {
                                h.binding.tvProgramTime.text = "Live"
                                h.binding.tvProgramTime.visibility = View.VISIBLE
                            }
                        } else {
                            val startStr = formatTime(currentProgram.startEpochMs)
                            val endStr = formatTime(currentProgram.endEpochMs)
                            h.binding.tvProgramTime.text = "$startStr - $endStr"
                            h.binding.tvProgramTime.visibility = View.VISIBLE
                        }
                    } else if (info.nextProgram != null) {
                        val next = info.nextProgram
                        h.binding.tvProgramTitle.text = "Next: ${next.title}$descHint"
                        h.binding.tvProgramTitle.setTextColor(android.graphics.Color.parseColor("#E9BE4F"))
                        h.binding.tvProgramTime.text = if (next.startEpochMs > 0L) formatTime(next.startEpochMs) else ""
                        h.binding.tvProgramTime.visibility = if (next.startEpochMs > 0L) View.VISIBLE else View.GONE
                    } else {
                        h.binding.tvProgramTitle.text = com.frank.cleantvplayer.data.EpgSanitizer.NO_GUIDE_TEXT
                        h.binding.tvProgramTitle.setTextColor(android.graphics.Color.parseColor("#8E9AAF"))
                        h.binding.tvProgramTitle.setTypeface(null, android.graphics.Typeface.ITALIC)
                        h.binding.tvProgramTime.text = "Guide unavailable"
                        h.binding.tvProgramTime.visibility = View.VISIBLE
                    }

                    val d = ctx.resources.displayMetrics.density
                    fun applyRowFocusStyle(focused: Boolean) {
                        h.itemView.background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(android.graphics.Color.parseColor(if (focused) "#134E7A" else "#0D1C33"))
                            cornerRadius = 8f * d
                            setStroke(
                                ((if (focused) 3 else 1) * d).toInt(),
                                if (focused) androidx.core.content.ContextCompat.getColor(ctx, R.color.accent_gold)
                                else android.graphics.Color.parseColor("#263A55")
                            )
                        }
                        h.itemView.scaleX = if (focused) 1.01f else 1.0f
                        h.itemView.scaleY = if (focused) 1.01f else 1.0f
                    }
                    fun applyWatchFocusStyle(focused: Boolean) {
                        h.binding.btnWatch.backgroundTintList = null
                        h.binding.btnWatch.background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(android.graphics.Color.parseColor(if (focused) "#FFD54F" else "#1E4F80"))
                            cornerRadius = 6f * d
                            setStroke(
                                ((if (focused) 3 else 1) * d).toInt(),
                                if (focused) android.graphics.Color.WHITE
                                else android.graphics.Color.parseColor("#44FFFFFF")
                            )
                        }
                        h.binding.btnWatch.setTextColor(if (focused) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                        h.binding.btnWatch.scaleX = if (focused) 1.08f else 1.0f
                        h.binding.btnWatch.scaleY = if (focused) 1.08f else 1.0f
                    }
                    fun applyRecordFocusStyle(focused: Boolean) {
                        h.binding.btnRecord.backgroundTintList = null
                        h.binding.btnRecord.background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(android.graphics.Color.parseColor(if (focused) "#FF5722" else "#233044"))
                            cornerRadius = 6f * d
                            setStroke(
                                ((if (focused) 3 else 1) * d).toInt(),
                                if (focused) android.graphics.Color.WHITE
                                else android.graphics.Color.parseColor("#44FFFFFF")
                            )
                        }
                        h.binding.btnRecord.setTextColor(android.graphics.Color.WHITE)
                        h.binding.btnRecord.scaleX = if (focused) 1.08f else 1.0f
                        h.binding.btnRecord.scaleY = if (focused) 1.08f else 1.0f
                    }
                    fun syncRowHighlight() {
                        val anyFocused = h.itemView.hasFocus() || h.binding.btnWatch.hasFocus() || h.binding.btnRecord.hasFocus()
                        applyRowFocusStyle(anyFocused)
                        if (anyFocused) {
                            onChannelFocused(channel)
                        }
                    }

                    applyRowFocusStyle(h.itemView.hasFocus() || h.binding.btnWatch.hasFocus() || h.binding.btnRecord.hasFocus())
                    applyWatchFocusStyle(h.binding.btnWatch.hasFocus())
                    applyRecordFocusStyle(h.binding.btnRecord.hasFocus())

                    h.itemView.setOnFocusChangeListener { _, _ -> syncRowHighlight() }
                    h.binding.btnWatch.setOnFocusChangeListener { _, hasFocus ->
                        applyWatchFocusStyle(hasFocus)
                        syncRowHighlight()
                    }
                    h.binding.btnRecord.setOnFocusChangeListener { _, hasFocus ->
                        applyRecordFocusStyle(hasFocus)
                        syncRowHighlight()
                    }

                    com.frank.cleantvplayer.util.ChannelLogoHelper.loadChannelLogo(
                        h.binding.ivChannelLogo,
                        channel.logoUrl,
                        displayName
                    )

                    val toggleFavAction = {
                        com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleChannel(ctx, channel, h.itemView) {
                            val pos = h.bindingAdapterPosition
                            if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos)
                        }
                        Unit
                    }
                    com.frank.cleantvplayer.util.FavoriteToggleHelper.applyAccessibility(
                        h.itemView,
                        displayName,
                        isFav,
                        toggleFavAction
                    )
                    h.itemView.setOnLongClickListener {
                        val opts = arrayOf(
                            if (isFav) "Remove from Favorites" else "Add to Favorites",
                            "Add to Custom Group..."
                        )
                        android.app.AlertDialog.Builder(h.itemView.context)
                            .setTitle(displayName)
                            .setItems(opts) { _, which ->
                                if (which == 0) {
                                    toggleFavAction()
                                } else {
                                    (h.itemView.context as? android.app.Activity)?.let { act ->
                                        com.frank.cleantvplayer.data.CustomChannelGroupsStore.showAssignChannelDialog(
                                            activity = act,
                                            channelTitle = displayName,
                                            streamId = channel.streamId,
                                            streamUrl = channel.streamUrl
                                        )
                                    }
                                }
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                        true
                    }
                    h.binding.btnWatch.setOnClickListener { onChannelClick(channel) }
                    h.binding.btnRecord.setOnClickListener { onRecordClick(channel) }
                    h.itemView.setOnClickListener { onChannelClick(channel) }
                }
            }
        }

        override fun getItemCount(): Int = items.size

        override fun isHeader(position: Int): Boolean {
            return position in items.indices && items[position] is EpgListItem.Header
        }

        override fun getHeaderPositionForItem(itemPosition: Int): Int {
            for (i in itemPosition downTo 0) {
                if (isHeader(i)) return i
            }
            return RecyclerView.NO_POSITION
        }

        override fun bindHeaderData(headerView: View, headerPosition: Int) {
            val item = items.getOrNull(headerPosition) as? EpgListItem.Header ?: return
            headerView.findViewById<TextView>(R.id.tvHeaderTitle)?.text = item.title
            headerView.findViewById<TextView>(R.id.tvHeaderCount)?.text = "${item.count}"
            headerView.findViewById<TextView>(R.id.tvHeaderChevron)?.text = if (item.isCollapsed) "▶" else "▼"
        }

        private val timeFormatThreadLocal = object : ThreadLocal<java.text.SimpleDateFormat>() {
            override fun initialValue(): java.text.SimpleDateFormat =
                java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        }

        private fun formatTime(epochMs: Long): String {
            val sdf = timeFormatThreadLocal.get()!!.apply {
                timeZone = java.util.TimeZone.getDefault()
            }
            return sdf.format(java.util.Date(epochMs))
        }
    }
}
