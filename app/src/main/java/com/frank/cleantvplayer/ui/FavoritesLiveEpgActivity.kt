package com.frank.cleantvplayer.ui

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.EpgSanitizer
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.ui.search.CategorySearchBarView
import com.frank.cleantvplayer.ui.search.VoiceSearchHelper
import com.frank.cleantvplayer.util.BufferDiagnosticsTracker
import com.frank.cleantvplayer.util.ChannelLogoHelper
import com.frank.cleantvplayer.util.DeviceModeManager
import com.frank.cleantvplayer.util.FallbackPreferences
import com.frank.cleantvplayer.util.FavoriteToggleHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Standalone Favorites Live TV page with embedded live PiP preview (Top-Left),
 * program metadata (Top-Right), and full-width horizontal time-grid EPG (Bottom),
 * matching the approved reference layout (20261219_065438.jpg).
 */
class FavoritesLiveEpgActivity : FragmentActivity() {

    private lateinit var searchBar: CategorySearchBarView
    private lateinit var playerView: PlayerView
    private lateinit var pipOverlayLogo: ImageView
    private lateinit var pipOverlayText: TextView
    private lateinit var btnPipRetry: Button
    private lateinit var pipLoading: ProgressBar
    private lateinit var btnMute: Button

    private lateinit var tvProgTitle: TextView
    private lateinit var tvProgDesc: TextView
    private lateinit var tvProgNext: TextView
    private lateinit var tvProgHint: TextView

    private lateinit var tvSlot1: TextView
    private lateinit var tvSlot2: TextView
    private lateinit var tvSlot3: TextView
    private lateinit var rvFavorites: RecyclerView
    private lateinit var emptyContainer: LinearLayout
    private lateinit var tvEmpty: TextView
    private lateinit var btnAllChannels: Button

    private lateinit var adapter: FavEpgAdapter
    private var allFavChannels: List<Channel> = emptyList()
    private var displayedChannels: List<Channel> = emptyList()
    private var epgByStreamId: Map<Int, Channel> = emptyMap()

    private var pipPlayer: ExoPlayer? = null
    private var pipAnalyticsListener: AnalyticsListener? = null
    private var isMuted: Boolean = true
    private var isTvMode: Boolean = true
    private var focusedIndex: Int = 0
    private var currentPreviewChannelId: String? = null
    private var filterQuery: String = ""
    private var windowStartMs: Long = 0L
    private var lastEpgRefreshMs: Long = 0L
    private var isFirstResume: Boolean = true

    private val handler = Handler(Looper.getMainLooper())
    private var previewDebounceRunnable: Runnable? = null

    private val voiceSearchLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val spoken = VoiceSearchHelper.extractQuery(result)
            if (spoken != null) {
                searchBar.setQueryText(spoken, triggerSearch = true, isSubmit = true)
            } else {
                searchBar.focusSearchInput()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedLowVisionMode = com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.isLowVisionModeEnabled(this)
        val isTv = DeviceModeManager.isTv(this)
        isTvMode = isTv
        if (isTv) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        computeHalfHourWindow()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A1324"))
            val padH = dp(if (isTv) 28 else 10)
            val padV = dp(if (isTv) 16 else 10)
            setPadding(padH, padV, padH, padV)
        }

        // Top Search Bar (compact, vector mic, Thai locale)
        searchBar = CategorySearchBarView(this).apply {
            configure(
                categoryLabel = "Favorites",
                historyScopeKey = "favorites_live_epg",
                hintText = "Search favorite channels or programs...",
                allowEverythingScope = false
            )
            onQueryChanged = { q, _, _ ->
                filterQuery = q
                applyFilter()
            }
            onVoiceRequested = { prompt ->
                VoiceSearchHelper.launch(this@FavoritesLiveEpgActivity, voiceSearchLauncher, prompt, etQuery)
            }
            onBackCleared = {
                filterQuery = ""
                applyFilter()
            }
        }
        root.addView(searchBar)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (searchBar.handleBackPress()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })

        // Top Area: TV = Top-Left Metadata + Top-Right PiP; Phone = vertical stack (PiP then info)
        val topArea = LinearLayout(this).apply {
            orientation = if (isTv) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }

        // PiP Container (16:9) — Top-Right on TV, Top on Phone
        val pipFrame = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            background = GradientDrawable().apply {
                setColor(Color.BLACK)
                setStroke(dp(1), Color.parseColor("#44FFFFFF"))
            }
            val heightPx = if (isTv) dp(186) else dp(196)
            layoutParams = if (isTv) {
                LinearLayout.LayoutParams(0, heightPx, 0.42f)
            } else {
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx)
            }
        }

        playerView = PlayerView(this).apply {
            useController = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        pipFrame.addView(playerView)

        pipOverlayLogo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            visibility = View.GONE
            setPadding(dp(24), dp(24), dp(24), dp(40))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        pipFrame.addView(pipOverlayLogo)

        pipOverlayText = TextView(this).apply {
            text = ""
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            visibility = View.GONE
            setBackgroundColor(Color.parseColor("#AA000000"))
            setPadding(dp(8), dp(4), dp(8), dp(4))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }
        pipFrame.addView(pipOverlayText)

        btnPipRetry = Button(this).apply {
            text = "Retry"
            textSize = 12f
            isAllCaps = false
            isFocusable = true
            setTextColor(Color.BLACK)
            visibility = View.GONE
            setPadding(dp(14), dp(4), dp(14), dp(4))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            fun applyStyle(hasFocus: Boolean) {
                background = GradientDrawable().apply {
                    setColor(ContextCompat.getColor(this@FavoritesLiveEpgActivity, R.color.accent_gold))
                    cornerRadius = dp(6).toFloat()
                    if (hasFocus) setStroke(dp(3), Color.WHITE)
                }
            }
            applyStyle(false)
            setOnFocusChangeListener { _, hasFocus -> applyStyle(hasFocus) }
            setOnClickListener {
                displayedChannels.getOrNull(focusedIndex)?.let { ch ->
                    currentPreviewChannelId = null
                    startPipPreview(ch)
                }
            }
        }
        pipFrame.addView(btnPipRetry)

        pipLoading = ProgressBar(this).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this@FavoritesLiveEpgActivity, R.color.accent_gold)
            )
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER)
        }
        pipFrame.addView(pipLoading)

        btnMute = Button(this).apply {
            text = "Muted"
            textSize = 11f
            isAllCaps = false
            setTextColor(Color.WHITE)
            isFocusable = true
            setPadding(dp(10), dp(4), dp(10), dp(4))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END
            ).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) }
            setOnClickListener { toggleMute() }
            setOnFocusChangeListener { _, hasFocus -> applyMuteStyle(hasFocus) }
        }
        applyMuteStyle(false)
        pipFrame.addView(btnMute)
        if (!isTv) {
            pipFrame.setOnClickListener {
                displayedChannels.getOrNull(focusedIndex)?.let { launchFullscreen(it) }
            }
        }

        // Program Metadata Panel (Top-Left on TV, below PiP on Phone)
        val infoPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.TOP
            layoutParams = if (isTv) {
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.58f).apply { marginEnd = dp(18) }
            } else {
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
        }
        tvProgTitle = TextView(this).apply {
            text = "Favorite Live TV"
            textSize = if (isTv) 21f else 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#FFD54F"))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        tvProgDesc = TextView(this).apply {
            text = "Select a channel below to preview."
            textSize = if (isTv) 15f else 13f
            setTextColor(Color.WHITE)
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(8), 0, 0)
        }
        tvProgNext = TextView(this).apply {
            text = ""
            textSize = 13f
            setTextColor(Color.parseColor("#B8C2CC"))
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(6), 0, 0)
        }
        tvProgHint = TextView(this).apply {
            text = if (isTv) "OK: Full Screen  •  Long-press OK: Pin / Reorder / Remove" else "Tap to preview • Long-press: Pin / Reorder / Remove"
            textSize = 12f
            setTextColor(Color.parseColor("#9AA4B2"))
            setPadding(0, dp(8), 0, 0)
        }
        infoPanel.addView(tvProgTitle)
        infoPanel.addView(tvProgDesc)
        infoPanel.addView(tvProgNext)
        infoPanel.addView(tvProgHint)
        if (isTv) {
            topArea.addView(infoPanel)
            topArea.addView(pipFrame)
        } else {
            topArea.addView(pipFrame)
            topArea.addView(infoPanel)
        }
        root.addView(topArea)

        // Bottom Time-Grid Header: CHANNEL | slot1 | slot2 | slot3
        val gridHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#0D253E"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        val fmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        val chHeader = TextView(this).apply {
            text = "CHANNEL"
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.28f)
        }
        tvSlot1 = makeSlotHeader(fmt.format(Date(windowStartMs)))
        tvSlot2 = makeSlotHeader(fmt.format(Date(windowStartMs + 30 * 60_000L)))
        tvSlot3 = makeSlotHeader(fmt.format(Date(windowStartMs + 60 * 60_000L)))
        gridHeader.addView(chHeader)
        gridHeader.addView(tvSlot1)
        gridHeader.addView(tvSlot2)
        gridHeader.addView(tvSlot3)
        root.addView(gridHeader)

        // Empty State
        emptyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        tvEmpty = TextView(this).apply {
            text = "No favorite live channels yet."
            setTextColor(Color.parseColor("#B8C2CC"))
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
        }
        btnAllChannels = Button(this).apply {
            text = "Open All Channels"
            isAllCaps = false
            setTextColor(Color.BLACK)
            background = GradientDrawable().apply {
                setColor(ContextCompat.getColor(this@FavoritesLiveEpgActivity, R.color.accent_gold))
                cornerRadius = dp(8).toFloat()
            }
            setOnClickListener {
                LiveGuideNavigator.openCategories(this@FavoritesLiveEpgActivity)
                finish()
            }
        }
        emptyContainer.addView(tvEmpty)
        emptyContainer.addView(btnAllChannels)
        root.addView(emptyContainer)

        adapter = FavEpgAdapter()
        rvFavorites = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@FavoritesLiveEpgActivity)
            this.adapter = this@FavoritesLiveEpgActivity.adapter
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(rvFavorites)

        setContentView(root)
        FavoritesRepository.getInstance(this).addChangeListener(favoritesChangeListener)
        loadFavoritesAndEpg()
    }

    private fun makeSlotHeader(label: String): TextView = TextView(this).apply {
        text = label
        setTextColor(Color.WHITE)
        textSize = 13f
        setTypeface(null, Typeface.BOLD)
        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.24f)
        setPadding(dp(8), 0, 0, 0)
    }

    private fun computeHalfHourWindow() {
        val cal = Calendar.getInstance()
        val min = cal.get(Calendar.MINUTE)
        cal.set(Calendar.MINUTE, if (min < 30) 0 else 30)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        windowStartMs = cal.timeInMillis
    }

    private fun applyMuteStyle(hasFocus: Boolean) {
        btnMute.background = GradientDrawable().apply {
            setColor(if (isMuted) Color.parseColor("#CC3A2525") else Color.parseColor("#CC1E3A5F"))
            cornerRadius = dp(6).toFloat()
            setStroke(
                dp(if (hasFocus) 3 else 1),
                if (hasFocus) ContextCompat.getColor(this@FavoritesLiveEpgActivity, R.color.accent_gold) else Color.parseColor("#66FFFFFF")
            )
        }
    }

    private fun toggleMute() {
        isMuted = !isMuted
        pipPlayer?.volume = if (isMuted) 0f else 1f
        btnMute.text = if (isMuted) "Muted" else "Audio On"
        applyMuteStyle(btnMute.hasFocus())
    }

    private fun loadFavoritesAndEpg() {
        val favRepo = FavoritesRepository.getInstance(this)
        allFavChannels = com.frank.cleantvplayer.data.EpgCategoryHelper.enrichChannelsWithCachedEpg(favRepo.getFavoriteLiveChannels())
        applyFilter()

        lifecycleScope.launch(Dispatchers.IO) {
            refreshEpgInternal()
        }
    }

    private suspend fun refreshEpgInternal() {
        try {
            val token = AuthRepository(this@FavoritesLiveEpgActivity).token
            val groups = com.frank.cleantvplayer.data.EpgCategoryHelper.loadGroupedChannels(
                this@FavoritesLiveEpgActivity,
                MediaApiClient.getInstance(this@FavoritesLiveEpgActivity),
                token
            )
            val map = groups.flatMap { it.channels }.associateBy { it.streamId }
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                if (map.isEmpty() && epgByStreamId.isNotEmpty()) {
                    return@withContext
                }
                epgByStreamId = map
                if (map.isNotEmpty()) {
                    lastEpgRefreshMs = System.currentTimeMillis()
                }
                if (adapter.itemCount > 0) adapter.notifyItemRangeChanged(0, adapter.itemCount)
                displayedChannels.getOrNull(focusedIndex)?.let { updateMetadata(it) }
            }
        } catch (_: Exception) {}
    }

    private fun updateSlotHeaders() {
        val fmt = timeFormatThreadLocal.get() ?: SimpleDateFormat("HH:mm", Locale.getDefault())
        tvSlot1.text = fmt.format(Date(windowStartMs))
        tvSlot2.text = fmt.format(Date(windowStartMs + 30 * 60_000L))
        tvSlot3.text = fmt.format(Date(windowStartMs + 60 * 60_000L))
    }

    private fun applyFilter() {
        val q = filterQuery.trim()
        val oldList = displayedChannels
        val newList = if (q.isBlank()) {
            allFavChannels
        } else {
            allFavChannels.filter { ch ->
                val epg = epgByStreamId[ch.streamId] ?: ch
                val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(epg)
                val nowTitle = (info.nowProgram ?: info.nextProgram)?.title.orEmpty()
                ch.name.contains(q, ignoreCase = true) || nowTitle.contains(q, ignoreCase = true)
            }
        }
        val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newList.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition].id == newList[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition] == newList[newItemPosition]
        })
        displayedChannels = newList
        diff.dispatchUpdatesTo(adapter)
        searchBar.updateResultStatus(displayedChannels.size, "favorites")

        if (displayedChannels.isEmpty()) {
            rvFavorites.visibility = View.GONE
            emptyContainer.visibility = View.VISIBLE
            releasePipPlayer()
            if (q.isNotBlank() && allFavChannels.isNotEmpty()) {
                tvEmpty.text = "No favorites match \"$q\""
                btnAllChannels.visibility = View.GONE
                tvProgTitle.text = "No Matching Favorites"
                tvProgDesc.text = "Clear or edit your search above to see your favorite channels."
                tvProgNext.text = ""
            } else {
                tvEmpty.text = "No favorite live channels yet."
                btnAllChannels.visibility = View.VISIBLE
                tvProgTitle.text = "No Favorite Channels"
                tvProgDesc.text = "Long-press OK on any Live TV channel to add it to Favorites."
                tvProgNext.text = ""
            }
        } else {
            emptyContainer.visibility = View.GONE
            rvFavorites.visibility = View.VISIBLE
            focusedIndex = focusedIndex.coerceIn(0, displayedChannels.size - 1)
            val target = displayedChannels[focusedIndex]
            updateMetadata(target)
            schedulePreview(target)
            rvFavorites.post {
                rvFavorites.findViewHolderForAdapterPosition(focusedIndex)?.itemView?.requestFocus()
            }
        }
    }

    private val timeFormatThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    }

    private fun formatTime(epochMs: Long): String {
        if (epochMs <= 0L) return ""
        return timeFormatThreadLocal.get()?.format(Date(epochMs)).orEmpty()
    }

    private fun updateMetadata(channel: Channel) {
        val epgChannel = epgByStreamId[channel.streamId] ?: channel
        val displayName = EpgSanitizer.displayChannelName(channel)
        val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(epgChannel)
        val nowProg = info.nowProgram
        val nextProg = info.nextProgram

        if (nowProg != null) {
            val validTimes = nowProg.startEpochMs > 0L &&
                nowProg.endEpochMs > 0L &&
                nowProg.endEpochMs > nowProg.startEpochMs
            tvProgTitle.text = if (validTimes) {
                val nowMs = System.currentTimeMillis()
                val pct = com.frank.cleantvplayer.data.JumpBackInStore.computeProgressPercent(nowProg.startEpochMs, nowProg.endEpochMs, nowMs)
                val bar = com.frank.cleantvplayer.data.JumpBackInStore.buildProgressBar(pct, 8)
                val rem = com.frank.cleantvplayer.data.JumpBackInStore.formatRemaining(nowProg.endEpochMs, nowMs)
                "${nowProg.title}  $bar $rem (${formatTime(nowProg.startEpochMs)} - ${formatTime(nowProg.endEpochMs)})"
            } else {
                nowProg.title
            }
            val desc = info.description.ifBlank { displayName }
            val cat = channel.streamType?.takeIf { it.isNotBlank() && it.toIntOrNull() == null }?.let { "  •  Category: $it" } ?: ""
            tvProgDesc.text = "$desc$cat"
        } else if (nextProg != null) {
            tvProgTitle.text = if (nextProg.startEpochMs > 0L) {
                "Next: ${nextProg.title} (${formatTime(nextProg.startEpochMs)})"
            } else {
                "Next: ${nextProg.title}"
            }
            val desc = info.description.ifBlank { displayName }
            val cat = channel.streamType?.takeIf { it.isNotBlank() && it.toIntOrNull() == null }?.let { "  •  Category: $it" } ?: ""
            tvProgDesc.text = "$desc$cat"
        } else {
            tvProgTitle.text = displayName
            tvProgDesc.text = "Guide unavailable"
        }
        tvProgNext.text = if (nowProg != null && nextProg != null) {
            if (nextProg.startEpochMs > 0L) {
                "Next: ${nextProg.title} (${formatTime(nextProg.startEpochMs)})"
            } else {
                "Next: ${nextProg.title}"
            }
        } else ""
    }

    private fun schedulePreview(channel: Channel) {
        previewDebounceRunnable?.let { handler.removeCallbacks(it) }
        previewDebounceRunnable = Runnable {
            if (!isFinishing && !isDestroyed) {
                startPipPreview(channel)
            }
        }.also {
            handler.postDelayed(it, 650L)
        }
    }

    private fun ensurePipPlayer(): ExoPlayer {
        pipPlayer?.let { return it }
        val preset = FallbackPreferences.getPlaybackBufferPreset(this)
        val ua = ProviderConfig.load(this).userAgent
        val httpFactory = PlaybackActivity.buildHttpDataSourceFactory(ua, emptyMap(), preset)
        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(httpFactory)
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy())
        val bufferConfig = PlaybackActivity.resolveBufferConfig(preset, null, isImported = false)
        val loadControl = PlaybackActivity.buildSharedLoadControl(bufferConfig, timeshiftBackBufferMs = 0)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val exo = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(audioAttrs, false)
            .build()
        exo.volume = if (isMuted) 0f else 1f
        val analytics = BufferDiagnosticsTracker.createAnalyticsListener { null }
        pipAnalyticsListener = analytics
        exo.addAnalyticsListener(analytics)
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                pipLoading.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                if (state == Player.STATE_READY) {
                    pipOverlayLogo.visibility = View.GONE
                    pipOverlayText.visibility = View.GONE
                    btnPipRetry.visibility = View.GONE
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                pipLoading.visibility = View.GONE
                pipOverlayLogo.visibility = View.VISIBLE
                pipOverlayText.text = "Preview unavailable"
                pipOverlayText.visibility = View.VISIBLE
                btnPipRetry.visibility = View.VISIBLE
            }
        })
        playerView.player = exo
        pipPlayer = exo
        return exo
    }

    private fun startPipPreview(channel: Channel) {
        if (currentPreviewChannelId == channel.id && pipPlayer?.isPlaying == true) return
        currentPreviewChannelId = channel.id
        ChannelLogoHelper.loadChannelLogo(pipOverlayLogo, channel.logoUrl, channel.name)
        pipOverlayLogo.visibility = View.GONE
        pipOverlayText.visibility = View.GONE
        btnPipRetry.visibility = View.GONE
        pipLoading.visibility = View.VISIBLE

        lifecycleScope.launch {
            val streamUrl = withContext(Dispatchers.IO) {
                try {
                    val token = AuthRepository(this@FavoritesLiveEpgActivity).token
                    val links = MediaApiClient.getInstance(this@FavoritesLiveEpgActivity).getLiveLinks(channel.streamId, token)
                    links?.let { it.sdLink ?: it.hdLink ?: it.uhdLink ?: it.url } ?: channel.streamUrl
                } catch (_: Exception) {
                    channel.streamUrl
                }
            }
            if (isFinishing || isDestroyed || currentPreviewChannelId != channel.id) return@launch
            if (streamUrl.isNullOrBlank()) {
                pipLoading.visibility = View.GONE
                pipOverlayLogo.visibility = View.VISIBLE
                pipOverlayText.text = "Preview unavailable"
                pipOverlayText.visibility = View.VISIBLE
                btnPipRetry.visibility = View.VISIBLE
                return@launch
            }
            val exo = ensurePipPlayer()
            exo.setMediaItem(MediaItem.fromUri(Uri.parse(streamUrl)))
            exo.prepare()
            exo.playWhenReady = true
        }
    }

    private fun releasePipPlayer() {
        previewDebounceRunnable?.let { handler.removeCallbacks(it) }
        previewDebounceRunnable = null
        currentPreviewChannelId = null
        playerView.player = null
        pipPlayer?.let { exo ->
            pipAnalyticsListener?.let { exo.removeAnalyticsListener(it) }
            exo.stop()
            exo.release()
        }
        pipAnalyticsListener = null
        pipPlayer = null
    }

    private fun launchFullscreen(channel: Channel) {
        releasePipPlayer()
        val intent = Intent(this, PlaybackActivity::class.java).apply {
            putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
            putExtra(PlaybackActivity.EXTRA_TITLE, EpgSanitizer.displayChannelName(channel))
            putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, channel.id)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
            putExtra(PlaybackActivity.EXTRA_POSTER_URL, channel.logoUrl)
        }
        startActivity(intent)
    }

    override fun onPause() {
        releasePipPlayer()
        super.onPause()
    }

    override fun onStop() {
        releasePipPlayer()
        super.onStop()
    }

    private val favoritesChangeListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed && ::adapter.isInitialized) {
                allFavChannels = com.frank.cleantvplayer.data.EpgCategoryHelper.enrichChannelsWithCachedEpg(
                    FavoritesRepository.getInstance(this).getFavoriteLiveChannels()
                )
                applyFilter()
            }
        }
    }

    override fun onDestroy() {
        FavoritesRepository.getInstance(this).removeChangeListener(favoritesChangeListener)
        releasePipPlayer()
        super.onDestroy()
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
        if (isFirstResume) {
            isFirstResume = false
            return
        }
        val prevWindow = windowStartMs
        computeHalfHourWindow()
        if (windowStartMs != prevWindow && ::tvSlot1.isInitialized) {
            updateSlotHeaders()
        }
        val latest = FavoritesRepository.getInstance(this).getFavoriteLiveChannels()
        allFavChannels = latest
        if (::adapter.isInitialized) {
            applyFilter()
        }
        val epgStale = (System.currentTimeMillis() - lastEpgRefreshMs) > 15 * 60_000L
        if (epgStale) {
            lifecycleScope.launch(Dispatchers.IO) {
                refreshEpgInternal()
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH && ::searchBar.isInitialized) {
            searchBar.focusSearchInput()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private inner class FavEpgAdapter : RecyclerView.Adapter<FavEpgAdapter.RowVH>() {

        inner class RowVH(
            val rowLayout: LinearLayout,
            val ivLogo: ImageView,
            val tvName: TextView,
            val tvCell1: TextView,
            val tvCell2: TextView,
            val tvCell3: TextView,
            val nowLine: View,
            var longPressFired: Boolean = false
        ) : RecyclerView.ViewHolder(rowLayout)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowVH {
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                isFocusableInTouchMode = false
                setPadding(dp(8), dp(6), dp(8), dp(6))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    dp(58)
                ).apply { bottomMargin = dp(2) }
            }

            val chCol = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.28f)
            }
            val ivLogo = ImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(56), dp(36)).apply { marginEnd = dp(8) }
            }
            val tvName = TextView(parent.context).apply {
                setTextColor(Color.WHITE)
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            chCol.addView(ivLogo)
            chCol.addView(tvName)
            row.addView(chCol)

            fun makeCell(): TextView = TextView(parent.context).apply {
                setTextColor(Color.WHITE)
                textSize = 12f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(4), dp(8), dp(4))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 0.24f)
            }

            val c1 = makeCell()
            val c2 = makeCell()
            val nowLine = View(parent.context).apply {
                setBackgroundColor(Color.parseColor("#FF2A1A"))
                layoutParams = LinearLayout.LayoutParams(dp(2), ViewGroup.LayoutParams.MATCH_PARENT)
            }
            val c3 = makeCell()

            row.addView(c1)
            row.addView(nowLine)
            row.addView(c2)
            row.addView(c3)

            return RowVH(row, ivLogo, tvName, c1, c2, c3, nowLine)
        }

        override fun getItemCount(): Int = displayedChannels.size

        override fun onBindViewHolder(holder: RowVH, position: Int) {
            holder.longPressFired = false
            val channel = displayedChannels[position]
            val displayName = EpgSanitizer.displayChannelName(channel)
            val healthBadge = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.formatHealthBadge(channel.streamUrl, channel.name)
            holder.tvName.text = "$displayName$healthBadge"
            ChannelLogoHelper.loadChannelLogo(holder.ivLogo, channel.logoUrl, displayName)

            val epgChannel = epgByStreamId[channel.streamId] ?: channel
            val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(epgChannel)
            val nowProg = info.nowProgram
            val nextProg = info.nextProgram
            val afterNext = nextProg?.let { nxt ->
                val eff = EpgSanitizer.effectivePrograms(epgChannel)
                val idx = eff.indexOfFirst { it.startEpochMs == nxt.startEpochMs && it.title == nxt.title }
                if (idx >= 0 && idx + 1 < eff.size) eff[idx + 1] else null
            }
            when {
                nowProg != null -> {
                    holder.tvCell1.text = nowProg.title
                    holder.tvCell1.setTextColor(Color.WHITE)
                    holder.tvCell2.text = nextProg?.title ?: ""
                    holder.tvCell2.setTextColor(Color.WHITE)
                    holder.tvCell3.text = afterNext?.title ?: ""
                }
                nextProg != null -> {
                    holder.tvCell1.text = "Next: ${nextProg.title}"
                    holder.tvCell1.setTextColor(ContextCompat.getColor(holder.rowLayout.context, R.color.accent_gold))
                    holder.tvCell2.text = afterNext?.title ?: ""
                    holder.tvCell2.setTextColor(Color.WHITE)
                    holder.tvCell3.text = ""
                }
                else -> {
                    holder.tvCell1.text = "Guide unavailable"
                    holder.tvCell1.setTextColor(Color.parseColor("#B0BEC5"))
                    holder.tvCell2.text = ""
                    holder.tvCell3.text = ""
                }
            }

            fun applyRowStyle(hasFocus: Boolean) {
                holder.rowLayout.background = GradientDrawable().apply {
                    setColor(if (hasFocus) Color.parseColor("#1368A8") else Color.parseColor("#0D1C33"))
                    setStroke(
                        dp(if (hasFocus) 3 else 1),
                        if (hasFocus) ContextCompat.getColor(holder.rowLayout.context, R.color.accent_gold) else Color.parseColor("#1AFFFFFF")
                    )
                }
            }

            val isHighlighted = if (isTvMode) {
                holder.rowLayout.hasFocus()
            } else {
                position == focusedIndex
            }
            applyRowStyle(isHighlighted)
            holder.rowLayout.setOnFocusChangeListener { _, hasFocus ->
                if (isTvMode) {
                    applyRowStyle(hasFocus)
                }
                if (hasFocus) {
                    val pos = holder.bindingAdapterPosition
                    if (pos in displayedChannels.indices) {
                        focusedIndex = pos
                        val ch = displayedChannels[pos]
                        updateMetadata(ch)
                        schedulePreview(ch)
                    }
                }
            }

            holder.rowLayout.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos in displayedChannels.indices) {
                    val ch = displayedChannels[pos]
                    if (!isTvMode && pos != focusedIndex) {
                        val old = focusedIndex
                        focusedIndex = pos
                        if (old in displayedChannels.indices) notifyItemChanged(old)
                        notifyItemChanged(pos)
                        updateMetadata(ch)
                        schedulePreview(ch)
                    } else {
                        launchFullscreen(ch)
                    }
                }
            }

            val doRemoveFavorite = {
                FavoriteToggleHelper.toggleChannel(this@FavoritesLiveEpgActivity, channel, holder.rowLayout) {
                    allFavChannels = FavoritesRepository.getInstance(this@FavoritesLiveEpgActivity).getFavoriteLiveChannels()
                    applyFilter()
                }
            }

            val showChannelLongPressMenu = {
                val favRepo = FavoritesRepository.getInstance(this@FavoritesLiveEpgActivity)
                val favId = if (channel.streamId > 0) channel.streamId.toString() else channel.id
                val pinned = favRepo.isPinned(favId)
                val options = arrayOf(
                    if (pinned) "Unpin from Top" else "Pin to Top",
                    "Move Up",
                    "Move Down",
                    "Add to Custom Group...",
                    "Remove from Favorites",
                    "Fix Channel Match / Logo"
                )
                android.app.AlertDialog.Builder(this@FavoritesLiveEpgActivity)
                    .setTitle(if (pinned) "PIN • ${channel.name}" else channel.name)
                    .setItems(options) { _, which ->
                        when (which) {
                            0 -> {
                                val nowPinned = favRepo.togglePinned(favId)
                                android.widget.Toast.makeText(
                                    this@FavoritesLiveEpgActivity,
                                    if (nowPinned) "Pinned ${channel.name} to top" else "Unpinned ${channel.name}",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                loadFavoritesAndEpg()
                            }
                            1 -> {
                                if (favRepo.moveFavoriteUp(favId)) loadFavoritesAndEpg()
                            }
                            2 -> {
                                if (favRepo.moveFavoriteDown(favId)) loadFavoritesAndEpg()
                            }
                            3 -> com.frank.cleantvplayer.data.CustomChannelGroupsStore.showAssignChannelDialog(
                                activity = this@FavoritesLiveEpgActivity,
                                channelTitle = channel.name,
                                streamId = channel.streamId,
                                streamUrl = channel.streamUrl
                            )
                            4 -> doRemoveFavorite()
                            5 -> ChannelMatchDialogHelper.show(this@FavoritesLiveEpgActivity, channel.name) {
                                notifyItemChanged(holder.bindingAdapterPosition.takeIf { it >= 0 } ?: 0)
                            }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }

            holder.rowLayout.setOnLongClickListener {
                if (holder.longPressFired) return@setOnLongClickListener true
                holder.longPressFired = true
                showChannelLongPressMenu()
                true
            }
            holder.rowLayout.setOnKeyListener { _, keyCode, event ->
                if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                    when (event.action) {
                        KeyEvent.ACTION_DOWN -> {
                            if (event.repeatCount == 0) {
                                holder.longPressFired = false
                                event.startTracking()
                                false
                            } else if (event.isLongPress || (event.flags and KeyEvent.FLAG_LONG_PRESS) != 0 || event.repeatCount > 0) {
                                if (!holder.longPressFired) {
                                    holder.longPressFired = true
                                    showChannelLongPressMenu()
                                }
                                true
                            } else {
                                holder.longPressFired
                            }
                        }
                        KeyEvent.ACTION_UP -> {
                            if (holder.longPressFired) {
                                holder.longPressFired = false
                                true
                            } else {
                                false
                            }
                        }
                        else -> false
                    }
                } else {
                    false
                }
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
