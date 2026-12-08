package com.frank.cleantvplayer.ui

import android.app.AlertDialog
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.widget.ImageView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.frank.cleantvplayer.R
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.ImportedChannelRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ActivityPlaybackBinding
import com.frank.cleantvplayer.databinding.ActivityPlaybackMultiviewBinding
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import com.frank.cleantvplayer.util.SubtitleStylePreferences
import com.frank.cleantvplayer.util.TvHomeChannelsHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class PlaybackActivity : FragmentActivity() {
    private lateinit var binding: ActivityPlaybackBinding
    private var player: ExoPlayer? = null
    private var activeStreamUrl: String? = null
    private var videoTitle: String = "Video"
    private var baseSeriesTitle: String = "Video"
    private var streamId: Int = -1
    private var isLive: Boolean = false
    private var mediaType: String = "MOVIE"
    private var seriesSeason: Int = 1
    private var seriesEpisode: Int = 1
    private var hasKnownEpisodeIdentity: Boolean = true
    private var mediaId: String = ""
    private var posterUrl: String? = null
    private var saveJob: Job? = null
    private var feedbackRunnable: Runnable? = null
    private var latestStreamLinks: com.frank.cleantvplayer.data.StreamLinksResponse? = null
    private var liveReconnectBufferMs: Long = 3000L
    private var isImported: Boolean = false
    private var customUserAgent: String? = null
    private var customReferrer: String? = null
    private var customUserAgent2: String? = null
    private var customReferrer2: String? = null
    private var bufferingTimeoutRunnable: Runnable? = null
    private var currentSubtitleOffsetMs: Long = 0L

    // F10: Sleep Timer
    private var sleepTimerJob: Job? = null
    private var stopAtEpisodeEnd: Boolean = false

    // F2: Auto-play next episode
    private var nextEpisodeCountdownJob: Job? = null
    private var nextEpisodeTarget: EpisodeDetail? = null

    // F15: Reconnection tracking
    private var reconnectAttempt = 0
    private var lastReplayedUrl: String? = null
    private var consecutiveUrlErrors = 0
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    // Chromecast integration (Phone mode only)
    private var castListener: com.frank.cleantvplayer.cast.CastManager.CastListener? = null

    // F16: Multi-View Split Screen
    private var isMultiView: Boolean = false

    private val subtitleSafPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val subConfig = MediaItem.SubtitleConfiguration.Builder(uri)
                .setMimeType(deriveSubtitleMime(uri.toString()))
                .setLanguage("th")
                .setLabel("Local Subtitle")
                .setSelectionFlags(androidx.media3.common.C.SELECTION_FLAG_DEFAULT)
                .build()
            applySubtitleConfiguration(subConfig)
            Toast.makeText(this, "Loaded subtitle file", Toast.LENGTH_SHORT).show()
        }
    }
    private var focusedPane: Int = 1 // 1 = Left / Top, 2 = Right / Bottom
    private var player2: ExoPlayer? = null
    private var activeStreamUrl2: String? = null
    private var videoTitle2: String = ""
    private var streamId2: Int = -1
    private var isImported2: Boolean = false
    private var posterUrl2: String? = null
    private var multiViewBinding: ActivityPlaybackMultiviewBinding? = null
    private var liveChannelsList: List<MultiViewPickerItem> = emptyList()

    companion object {
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_STREAM_ID = "extra_stream_id"
        const val EXTRA_IS_LIVE = "extra_is_live"
        const val EXTRA_MEDIA_TYPE = "extra_media_type"
        const val EXTRA_MEDIA_ID = "extra_media_id"
        const val EXTRA_POSTER_URL = "extra_poster_url"
        const val EXTRA_RESTART = "extra_restart"
        const val EXTRA_SEASON = "extra_season"
        const val EXTRA_EPISODE = "extra_episode"
        const val EXTRA_BASE_TITLE = "extra_base_title"
        const val EXTRA_IS_IMPORTED = "extra_is_imported"
        const val EXTRA_USER_AGENT = "extra_user_agent"
        const val EXTRA_REFERRER = "extra_referrer"

        // F16 Intent extras
        const val EXTRA_START_MULTIVIEW = "extra_start_multiview"
        const val EXTRA_SECOND_STREAM_URL = "extra_second_stream_url"
        const val EXTRA_SECOND_TITLE = "extra_second_title"
        const val EXTRA_SECOND_STREAM_ID = "extra_second_stream_id"
        const val EXTRA_SECOND_IS_IMPORTED = "extra_second_is_imported"
        const val EXTRA_SECOND_POSTER_URL = "extra_second_poster_url"
        const val EXTRA_SECOND_USER_AGENT = "extra_second_user_agent"
        const val EXTRA_SECOND_REFERRER = "extra_second_referrer"
        private const val ACTION_PIP_TOGGLE_PLAY = "com.frank.cleantvplayer.ACTION_PIP_TOGGLE_PLAY"

        data class ClampedBufferConfig(
            val minBufferMs: Int,
            val maxBufferMs: Int,
            val bufferForPlaybackMs: Int,
            val bufferForPlaybackAfterRebufferMs: Int
        )

        fun clampBufferDurations(
            minBufferMs: Int,
            maxBufferMs: Int,
            bufferForPlaybackMs: Int,
            bufferForPlaybackAfterRebufferMs: Int
        ): ClampedBufferConfig {
            val safePlayback = bufferForPlaybackMs.coerceAtLeast(0)
            val safeAfterRebuffer = bufferForPlaybackAfterRebufferMs.coerceAtLeast(0)
            val safeMin = maxOf(minBufferMs, safePlayback, safeAfterRebuffer)
            val safeMax = maxOf(maxBufferMs, safeMin)
            return ClampedBufferConfig(safeMin, safeMax, safePlayback, safeAfterRebuffer)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val isTv = com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)
        if (isTv) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR
        }

        binding = ActivityPlaybackBinding.inflate(layoutInflater)
        setContentView(binding.root)

        activeStreamUrl = intent.getStringExtra(EXTRA_STREAM_URL)
        videoTitle = intent.getStringExtra(EXTRA_TITLE) ?: "Video"
        baseSeriesTitle = intent.getStringExtra(EXTRA_BASE_TITLE)?.takeIf { it.isNotBlank() }
            ?: videoTitle.replace(Regex("(\\s+-\\s+S\\d+E\\d+(?::.*?)?)+$", RegexOption.IGNORE_CASE), "").ifBlank { videoTitle }
        streamId = intent.getIntExtra(EXTRA_STREAM_ID, -1)
        isLive = intent.getBooleanExtra(EXTRA_IS_LIVE, false)
        mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE) ?: if (isLive) "LIVE" else "MOVIE"
        posterUrl = intent.getStringExtra(EXTRA_POSTER_URL)
        val hasSeasonExtra = intent.hasExtra(EXTRA_SEASON)
        val hasEpisodeExtra = intent.hasExtra(EXTRA_EPISODE)
        if (hasSeasonExtra && hasEpisodeExtra) {
            seriesSeason = intent.getIntExtra(EXTRA_SEASON, 1)
            seriesEpisode = intent.getIntExtra(EXTRA_EPISODE, 1)
            hasKnownEpisodeIdentity = true
        } else {
            val seMatch = Regex("\\s+-\\s+S(\\d+)E(\\d+)", RegexOption.IGNORE_CASE)
                .findAll(videoTitle)
                .lastOrNull()
            if (seMatch != null) {
                seriesSeason = seMatch.groupValues[1].toIntOrNull() ?: 1
                seriesEpisode = seMatch.groupValues[2].toIntOrNull() ?: 1
                hasKnownEpisodeIdentity = true
            } else {
                seriesSeason = intent.getIntExtra(EXTRA_SEASON, 1)
                seriesEpisode = intent.getIntExtra(EXTRA_EPISODE, 1)
                hasKnownEpisodeIdentity = !mediaType.equals("SERIES", ignoreCase = true)
            }
        }
        if (mediaType.equals("SERIES", ignoreCase = true) && !hasKnownEpisodeIdentity) {
            activeStreamUrl = null
        }
        isImported = intent.getBooleanExtra(EXTRA_IS_IMPORTED, false) || (streamId <= 0 && isLive)
        customUserAgent = intent.getStringExtra(EXTRA_USER_AGENT)
        customReferrer = intent.getStringExtra(EXTRA_REFERRER)

        val dataUri = intent.data
        if (dataUri != null && dataUri.scheme == "daotv") {
            dataUri.getQueryParameter("streamId")?.toIntOrNull()?.let { if (it > 0) streamId = it }
            dataUri.getQueryParameter("title")?.let { if (it.isNotBlank()) videoTitle = it }
            dataUri.getQueryParameter("isLive")?.let { isLive = it.toBoolean() }
            dataUri.getQueryParameter("mediaType")?.let { if (it.isNotBlank()) mediaType = it }
        }

        mediaId = intent.getStringExtra(EXTRA_MEDIA_ID) ?: run {
            if (streamId > 0) {
                streamId.toString()
            } else if (!activeStreamUrl.isNullOrBlank() && activeStreamUrl!!.contains("dvr_")) {
                File(activeStreamUrl!!).nameWithoutExtension
            } else if (!activeStreamUrl.isNullOrBlank()) {
                com.frank.cleantvplayer.data.ImportedChannel.generateId(activeStreamUrl!!)
            } else {
                videoTitle.replace(Regex("[^a-zA-Z0-9]"), "_")
            }
        }

        initPlayer()
        setupTopControls()

        if (isLive) {
            loadLiveChannelsList()
        }

        if (isLive && streamId > 0) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val auth = AuthRepository(this@PlaybackActivity)
                    val links = MediaApiClient.getInstance(this@PlaybackActivity).getLiveLinks(streamId, auth.token)
                    if (links != null) {
                        latestStreamLinks = links
                    }
                } catch (_: Exception) {}
            }
        }

        if (activeStreamUrl.isNullOrBlank() && streamId > 0) {
            resolveStreamUrlAndPlay()
        } else if (!activeStreamUrl.isNullOrBlank()) {
            playMedia(activeStreamUrl!!)
        }

        val startMultiViewRequested = intent.getBooleanExtra(EXTRA_START_MULTIVIEW, false)
        val secondTitle = intent.getStringExtra(EXTRA_SECOND_TITLE)
        val secondUrl = intent.getStringExtra(EXTRA_SECOND_STREAM_URL)
        val secondId = intent.getIntExtra(EXTRA_SECOND_STREAM_ID, -1)
        val secondImported = intent.getBooleanExtra(EXTRA_SECOND_IS_IMPORTED, false)
        val secondPoster = intent.getStringExtra(EXTRA_SECOND_POSTER_URL)
        val secondUserAgent = intent.getStringExtra(EXTRA_SECOND_USER_AGENT)
        val secondReferrer = intent.getStringExtra(EXTRA_SECOND_REFERRER)

        if (startMultiViewRequested && !secondTitle.isNullOrBlank()) {
            binding.root.post {
                startMultiView(secondTitle, secondUrl, secondId, secondImported, secondPoster, secondUserAgent, secondReferrer)
            }
        } else if (startMultiViewRequested) {
            binding.root.post {
                openChannelPickerForMultiView()
            }
        }
    }

    private fun setupTopControls() {
        setupSubtitleButton()
        setupFavoriteButton()
        setupAddChannelButton()
        setupPipButton()
        setupSkipButtons()
        setupSpeedButton()
        setupAudioButton()
        setupSleepTimerButton()
        setupCastControls()

        binding.playerView.setControllerVisibilityListener(androidx.media3.ui.PlayerView.ControllerVisibilityListener { visibility ->
            binding.topControlsLayout.visibility = visibility
            if (visibility == View.VISIBLE) {
                updateTopControlsFocusOrder()
            }
        })
        updateTopControlsFocusOrder()
    }

    private fun isFocusInTopControls(): Boolean {
        val focused = currentFocus ?: return false
        var parent: android.view.ViewParent? = focused.parent
        while (parent != null) {
            if (parent === binding.topControlsLayout) return true
            parent = parent.parent
        }
        return false
    }

    private fun updateTopControlsFocusOrder() {
        val visibleButtons = mutableListOf<View>()
        for (i in 0 until binding.topControlsLayout.childCount) {
            val child = binding.topControlsLayout.getChildAt(i)
            if (child.visibility == View.VISIBLE && child.isFocusable) {
                visibleButtons.add(child)
            }
        }
        for (i in visibleButtons.indices) {
            val btn = visibleButtons[i]
            btn.nextFocusLeftId = if (i > 0) visibleButtons[i - 1].id else btn.id
            btn.nextFocusRightId = if (i < visibleButtons.lastIndex) visibleButtons[i + 1].id else btn.id
            btn.nextFocusUpId = binding.playerView.id
            btn.nextFocusDownId = binding.playerView.id
        }
    }

    private fun setupAddChannelButton() {
        if (isLive) {
            binding.btnAddChannel.visibility = View.VISIBLE
            binding.btnAddChannel.setOnClickListener {
                openChannelPickerForMultiView()
            }
        } else {
            binding.btnAddChannel.visibility = View.GONE
        }
    }

    private val pipActionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_PIP_TOGGLE_PLAY) return
            val exo = player ?: return
            if (exo.isPlaying) {
                exo.pause()
            } else {
                exo.play()
            }
            updatePipParams()
        }
    }
    private var isPipReceiverRegistered = false

    private fun setupPipButton() {
        val pipSupported = !isLive &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        if (pipSupported) {
            binding.btnPip.visibility = View.VISIBLE
            binding.btnPip.setOnClickListener {
                enterPipMode()
            }
        } else {
            binding.btnPip.visibility = View.GONE
        }
    }

    private fun buildPipParams(): PictureInPictureParams? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val vs = player?.videoSize
        val aspect = if (vs != null && vs.width > 0 && vs.height > 0) {
            val ratio = vs.width.toFloat() / vs.height.toFloat()
            when {
                ratio < 0.42f -> Rational(42, 100)
                ratio > 2.38f -> Rational(238, 100)
                else -> Rational(vs.width, vs.height)
            }
        } else {
            Rational(16, 9)
        }
        val playing = player?.isPlaying == true
        val iconRes = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val label = if (playing) "Pause" else "Play"
        val pendingIntent = PendingIntent.getBroadcast(
            this,
            1001,
            Intent(ACTION_PIP_TOGGLE_PLAY).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val action = RemoteAction(Icon.createWithResource(this, iconRes), label, label, pendingIntent)
        return PictureInPictureParams.Builder()
            .setAspectRatio(aspect)
            .setActions(listOf(action))
            .build()
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && isInPictureInPictureMode) {
            buildPipParams()?.let { setPictureInPictureParams(it) }
        }
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        binding.playerView.hideController()
        binding.topControlsLayout.visibility = View.GONE
        val params = buildPipParams() ?: return
        try {
            enterPictureInPictureMode(params)
        } catch (e: Exception) {
            Log.w("PlaybackActivity", "Failed to enter PiP: ${e.message}")
            binding.topControlsLayout.visibility = View.VISIBLE
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            binding.topControlsLayout.visibility = View.GONE
            binding.playerView.useController = false
            if (!isPipReceiverRegistered) {
                ContextCompat.registerReceiver(
                    this,
                    pipActionReceiver,
                    IntentFilter(ACTION_PIP_TOGGLE_PLAY),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                isPipReceiverRegistered = true
            }
            updatePipParams()
        } else {
            binding.playerView.useController = true
            binding.topControlsLayout.visibility = View.VISIBLE
            binding.playerView.showController()
            if (isPipReceiverRegistered) {
                try {
                    unregisterReceiver(pipActionReceiver)
                } catch (_: Exception) {}
                isPipReceiverRegistered = false
            }
        }
    }

    private fun setupCastControls() {
        val isTv = com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)
        if (isTv) {
            binding.mediaRouteButton.visibility = View.GONE
            binding.layoutCastingOverlay.visibility = View.GONE
            return
        }

        try {
            com.frank.cleantvplayer.cast.CastManager.init(applicationContext)
            com.google.android.gms.cast.framework.CastButtonFactory.setUpMediaRouteButton(
                applicationContext,
                binding.mediaRouteButton
            )
            binding.mediaRouteButton.visibility = View.VISIBLE
        } catch (e: Exception) {
            Log.w("PlaybackActivity", "Cast setup failed: ${e.message}")
            binding.mediaRouteButton.visibility = View.GONE
        }

        castListener = object : com.frank.cleantvplayer.cast.CastManager.CastListener {
            override fun onCastSessionStarted(session: com.google.android.gms.cast.framework.CastSession) {
                runOnUiThread {
                    handleCastStarted()
                }
            }

            override fun onCastSessionEnded(lastPositionMs: Long) {
                runOnUiThread {
                    handleCastEnded(lastPositionMs)
                }
            }

            override fun onRemotePlaybackStateChanged(isPlaying: Boolean) {
                runOnUiThread {
                    binding.btnCastPlayPause.text = if (isPlaying) "Pause" else "Play"
                }
            }
        }
        castListener?.let { com.frank.cleantvplayer.cast.CastManager.addListener(it) }

        binding.btnCastPlayPause.setOnClickListener {
            com.frank.cleantvplayer.cast.CastManager.getRemoteMediaClient()?.togglePlayback()
        }

        binding.btnCastDisconnect.setOnClickListener {
            try {
                com.google.android.gms.cast.framework.CastContext.getSharedInstance(this)
                    .sessionManager.endCurrentSession(true)
            } catch (e: Exception) {
                Log.w("PlaybackActivity", "Error ending cast session: ${e.message}")
            }
        }

        if (com.frank.cleantvplayer.cast.CastManager.isConnected()) {
            handleCastStarted()
        }
    }

    private fun handleCastStarted() {
        if (com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)) return
        val streamUrl = activeStreamUrl
        val currentPos = player?.currentPosition ?: 0L
        player?.pause()
        binding.layoutCastingOverlay.visibility = View.VISIBLE
        val deviceName = com.frank.cleantvplayer.cast.CastManager.getConnectedDeviceName() ?: "Screen"
        binding.tvCastingStatus.text = "Casting to $deviceName"
        binding.tvCastingMediaTitle.text = videoTitle
        binding.btnCastPlayPause.text = "Pause"

        if (!streamUrl.isNullOrBlank()) {
            val subs = latestStreamLinks?.subtitles ?: emptyList()
            val loaded = com.frank.cleantvplayer.cast.CastManager.loadMedia(
                streamUrl = streamUrl,
                title = videoTitle,
                isLive = isLive,
                posterUrl = posterUrl,
                startPositionMs = currentPos,
                subtitles = subs
            )
            if (!loaded) {
                binding.layoutCastingOverlay.visibility = View.GONE
                Toast.makeText(this, "Couldn't start casting", Toast.LENGTH_SHORT).show()
                player?.play()
            }
        } else {
            binding.layoutCastingOverlay.visibility = View.GONE
            Toast.makeText(this, "Couldn't start casting", Toast.LENGTH_SHORT).show()
            player?.play()
        }
    }

    private fun handleCastEnded(lastPositionMs: Long) {
        if (com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)) return
        binding.layoutCastingOverlay.visibility = View.GONE
        if (!isLive && lastPositionMs > 0) {
            player?.seekTo(lastPositionMs)
        }
        player?.play()
    }

    private fun initPlayer() {
        val defaultUserAgent = com.frank.cleantvplayer.data.ProviderConfig.load(this).userAgent
        val resolvedUserAgent = if (!customUserAgent.isNullOrBlank()) customUserAgent!! else defaultUserAgent
        val httpDataSourceFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setUserAgent(resolvedUserAgent)
            .setConnectTimeoutMs(8000)
            .setReadTimeoutMs(12000)
            .setAllowCrossProtocolRedirects(true)
        if (!customReferrer.isNullOrBlank()) {
            httpDataSourceFactory.setDefaultRequestProperties(mapOf("Referer" to customReferrer!!))
        }
        val dataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(this, httpDataSourceFactory)

        val isAggressive = com.frank.cleantvplayer.util.FallbackPreferences.isAggressiveRetryEnabled(this)
        val maxRetries = if (isAggressive) 6 else 3
        val errorHandlingPolicy = object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(maxRetries) {
            override fun getRetryDelayMsFor(loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val normalDelay = super.getRetryDelayMsFor(loadErrorInfo)
                return if (normalDelay == androidx.media3.common.C.TIME_UNSET) normalDelay else Math.min(normalDelay, 15000L)
            }
        }

        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
            .setDataSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(errorHandlingPolicy)

        val bufferPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this)
        val loadControl = if (isImported) {
            val isLarge = bufferPreset == com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_LARGE
            val minBuf = if (isLarge) 60000 else 30000
            val maxBuf = if (isLarge) 90000 else 60000
            androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(minBuf, maxBuf, 2500, 5000)
                .build()
        } else {
            val rawMin = if ((latestStreamLinks?.bufferTime ?: 0) > 0) latestStreamLinks!!.bufferTime * 1000 else androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MIN_BUFFER_MS
            val rawMax = if ((latestStreamLinks?.maxbufferTime ?: 0) > 0) latestStreamLinks!!.maxbufferTime * 1000 else androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_MAX_BUFFER_MS
            val rawPlayback = if ((latestStreamLinks?.rebufferTime ?: 0) > 0) latestStreamLinks!!.rebufferTime * 1000 else androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS
            val rawAfterRebuffer = if ((latestStreamLinks?.reconnectbufferTime ?: 0) > 0) latestStreamLinks!!.reconnectbufferTime * 1000 else androidx.media3.exoplayer.DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
            val clamped = clampBufferDurations(rawMin, rawMax, rawPlayback, rawAfterRebuffer)
            androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    clamped.minBufferMs,
                    clamped.maxBufferMs,
                    clamped.bufferForPlaybackMs,
                    clamped.bufferForPlaybackAfterRebufferMs
                )
                .build()
        }

        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        val trackSelector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this).apply {
            parameters = buildUponParameters()
                .setMaxVideoSize(maxOf(w, h), minOf(w, h))
                .build()
        }
        val bandwidthMeter = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(this)

        val renderersFactory = createTextOffsetRenderersFactory()

        player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setBandwidthMeter(bandwidthMeter)
            .build().apply {
            playWhenReady = true
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updatePipParams()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_BUFFERING) {
                        binding.layoutBuffering.visibility = View.VISIBLE
                        binding.playerBuffering.visibility = View.VISIBLE
                        binding.tvBufferingWeakConnection.visibility = View.GONE
                        bufferingTimeoutRunnable?.let { binding.root.removeCallbacks(it) }
                        bufferingTimeoutRunnable = Runnable {
                            if (player?.playbackState == Player.STATE_BUFFERING) {
                                binding.tvBufferingWeakConnection.visibility = View.VISIBLE
                            }
                        }.also {
                            binding.root.postDelayed(it, 5000L)
                        }
                    } else {
                        bufferingTimeoutRunnable?.let { binding.root.removeCallbacks(it) }
                        binding.layoutBuffering.visibility = View.GONE
                        binding.playerBuffering.visibility = View.GONE
                        binding.tvBufferingWeakConnection.visibility = View.GONE
                    }

                    if (playbackState == Player.STATE_READY) {
                        reconnectAttempt = 0
                        consecutiveUrlErrors = 0
                        lastReplayedUrl = null
                        startPeriodicSave()
                    } else if (playbackState == Player.STATE_ENDED) {
                        saveJob?.cancel()
                        if (stopAtEpisodeEnd) {
                            if (com.frank.cleantvplayer.cast.CastManager.isConnected()) {
                                com.frank.cleantvplayer.cast.CastManager.stopRemotePlayback()
                            }
                            player?.pause()
                            finish()
                            return
                        }
                        if (!isLive && mediaId.isNotBlank()) {
                            val exo = player
                            val duration = exo?.duration ?: 0L
                            val type = when {
                                activeStreamUrl?.startsWith("/") == true || activeStreamUrl?.startsWith("file://") == true -> "RECORDING"
                                mediaType.equals("SERIES", ignoreCase = true) -> "SERIES"
                                else -> "MOVIE"
                            }
                            val saveEpisodeIdentity = mediaType.equals("SERIES", ignoreCase = true) && hasKnownEpisodeIdentity
                            PlaybackPositionRepository.getInstance(this@PlaybackActivity).savePosition(
                                id = mediaId,
                                title = videoTitle,
                                type = type,
                                positionMs = duration,
                                durationMs = duration,
                                streamUrl = activeStreamUrl,
                                streamId = streamId,
                                posterUrl = posterUrl,
                                isLive = false,
                                season = if (saveEpisodeIdentity) seriesSeason else null,
                                episode = if (saveEpisodeIdentity) seriesEpisode else null
                            )
                            val pos = PlaybackPositionRepository.getInstance(this@PlaybackActivity).getPosition(mediaId)
                            if (pos != null) {
                                TvHomeChannelsHelper.updateWatchNext(this@PlaybackActivity, pos)
                            }
                        }
                        if (mediaType == "SERIES" && streamId > 0) {
                            handleEpisodeEnded()
                        }
                    }
                }

                override fun onTracksChanged(tracks: Tracks) {
                    if (isLive) {
                        val hasCc = hasTextTrack(player)
                        binding.btnSubtitles.visibility = if (hasCc) View.VISIBLE else View.GONE
                        updateTopControlsFocusOrder()
                        if (isMultiView) {
                            multiViewBinding?.btnCcPane1?.visibility = if (hasCc) View.VISIBLE else View.GONE
                            updateMultiViewCcLabel(multiViewBinding?.btnCcPane1, player)
                        }
                    }
                    updateSubtitleButtonLabel()
                }

                override fun onPlayerError(error: PlaybackException) {
                    handlePlayerErrorWithReconnect(error)
                }
            })
        }
        binding.playerView.player = player
        applyCurrentSubtitleStyle()
    }

    private fun handlePlayerErrorWithReconnect(error: PlaybackException) {
        Log.e("PlaybackActivity", "Playback Error: ${error.message}", error)
        if (isFinishing || isDestroyed) return

        val isAggressive = com.frank.cleantvplayer.util.FallbackPreferences.isAggressiveRetryEnabled(this)
        if (isLive && streamId > 0) {
            val authRepo = AuthRepository(this)
            val apiClient = MediaApiClient.getInstance(this)
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    apiClient.reportLiveStreamError(
                        authRepo.token,
                        com.frank.cleantvplayer.data.LiveStreamError(
                            stream_id = streamId,
                            stream_name = videoTitle,
                            device = android.os.Build.MODEL
                        )
                    )
                } catch (_: Exception) {}
            }
        }

        if (activeStreamUrl != null && activeStreamUrl == lastReplayedUrl) {
            consecutiveUrlErrors++
        } else {
            lastReplayedUrl = activeStreamUrl
            consecutiveUrlErrors = 1
        }

        if (isAggressive && reconnectAttempt < 5) {
            reconnectAttempt++
            val backoffMs = (1L shl (reconnectAttempt - 1)).coerceAtMost(15L) * 1000L
            binding.layoutBuffering.visibility = View.VISIBLE
            binding.playerBuffering.visibility = View.VISIBLE
            binding.tvBufferingWeakConnection.text = "Reconnecting (attempt $reconnectAttempt/5)..."
            binding.tvBufferingWeakConnection.visibility = View.VISIBLE
            Toast.makeText(this, "Connection interrupted. Reconnecting ($reconnectAttempt/5)...", Toast.LENGTH_SHORT).show()

            binding.root.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    if (consecutiveUrlErrors >= 2 && streamId > 0) {
                        resolveStreamUrlAndPlay()
                    } else if (!activeStreamUrl.isNullOrBlank()) {
                        playMedia(activeStreamUrl!!)
                    } else if (streamId > 0) {
                        resolveStreamUrlAndPlay()
                    }
                }
            }, backoffMs)
            return
        }

        reconnectAttempt = 0
        val reconnectWait = if (liveReconnectBufferMs > 0) liveReconnectBufferMs else 3000L
        if (!isAggressive && isLive && consecutiveUrlErrors < 3) {
            binding.layoutBuffering.visibility = View.VISIBLE
            binding.playerBuffering.visibility = View.VISIBLE
            Toast.makeText(this, "Stream interrupted. Reconnecting in ${reconnectWait / 1000}s...", Toast.LENGTH_SHORT).show()
            binding.root.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    if (consecutiveUrlErrors >= 2 && streamId > 0) {
                        resolveStreamUrlAndPlay()
                    } else if (!activeStreamUrl.isNullOrBlank()) {
                        playMedia(activeStreamUrl!!)
                    } else if (streamId > 0) {
                        resolveStreamUrlAndPlay()
                    }
                }
            }, reconnectWait)
            return
        }

        AlertDialog.Builder(this)
            .setTitle("Playback Error")
            .setMessage("Unable to play stream (${error.localizedMessage ?: "Network or codec error"}).")
            .setPositiveButton("Retry") { _, _ ->
                reconnectAttempt = 0
                if (streamId > 0) {
                    resolveStreamUrlAndPlay()
                } else if (!activeStreamUrl.isNullOrBlank()) {
                    playMedia(activeStreamUrl!!)
                }
            }
            .setNeutralButton("External Player") { _, _ ->
                launchExternalPlayer(activeStreamUrl)
            }
            .setNegativeButton("Close") { _, _ ->
                finish()
            }
            .show()
    }

    private fun launchExternalPlayer(streamUrl: String?) {
        val url = streamUrl ?: activeStreamUrl
        if (url.isNullOrBlank()) {
            Toast.makeText(this, "Stream URL unavailable for external player", Toast.LENGTH_SHORT).show()
            return
        }
        val uri = if (url.startsWith("/") || url.startsWith("file://")) {
            Uri.fromFile(File(url.removePrefix("file://")))
        } else {
            Uri.parse(url)
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "video/*")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(Intent.createChooser(intent, "Play with..."))
        } catch (e: Exception) {
            Toast.makeText(this, "No external video player installed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupSpeedButton() {
        binding.btnSpeed.setOnClickListener {
            val speeds = arrayOf("0.5x", "0.75x", "1.0x (Normal)", "1.25x", "1.5x", "2.0x")
            val values = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
            AlertDialog.Builder(this)
                .setTitle("Playback Speed")
                .setItems(speeds) { _, which ->
                    val chosenSpeed = values[which]
                    player?.playbackParameters = PlaybackParameters(chosenSpeed)
                    binding.btnSpeed.text = speeds[which].substringBefore(" ")
                    Toast.makeText(this, "Speed: ${speeds[which]}", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun setupAudioButton() {
        binding.btnAudio.setOnClickListener {
            val exo = player ?: return@setOnClickListener
            val audioTracks = mutableListOf<Tracks.Group>()
            exo.currentTracks.groups.forEach { group ->
                if (group.type == androidx.media3.common.C.TRACK_TYPE_AUDIO) {
                    audioTracks.add(group)
                }
            }
            if (audioTracks.isEmpty()) {
                Toast.makeText(this, "No alternate audio tracks available", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val trackLabels = mutableListOf<String>()
            val trackInfos = mutableListOf<Pair<Tracks.Group, Int>>()
            audioTracks.forEachIndexed { groupIdx, group ->
                for (trackIdx in 0 until group.length) {
                    val format = group.getTrackFormat(trackIdx)
                    val lang = format.language?.uppercase() ?: "Undetermined"
                    val label = format.label ?: "Track ${groupIdx + 1}"
                    val selected = group.isTrackSelected(trackIdx)
                    val prefix = if (selected) "✓ " else "   "
                    trackLabels.add("$prefix$label ($lang)")
                    trackInfos.add(Pair(group, trackIdx))
                }
            }

            AlertDialog.Builder(this)
                .setTitle("Select Audio Track")
                .setItems(trackLabels.toTypedArray()) { _, which ->
                    val (group, trackIdx) = trackInfos[which]
                    val trackFormat = group.getTrackFormat(trackIdx)
                    exo.trackSelectionParameters = exo.trackSelectionParameters
                        .buildUpon()
                        .setPreferredAudioLanguage(trackFormat.language)
                        .build()
                    Toast.makeText(this, "Audio: ${trackFormat.language ?: "Selected"}", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun setupSleepTimerButton() {
        binding.btnSleep.setOnClickListener {
            val options = arrayOf(
                "Turn Off Sleep Timer",
                "15 Minutes",
                "30 Minutes",
                "60 Minutes",
                "90 Minutes",
                "End of Current Episode"
            )
            AlertDialog.Builder(this)
                .setTitle("Sleep Timer")
                .setItems(options) { _, which ->
                    sleepTimerJob?.cancel()
                    stopAtEpisodeEnd = false
                    when (which) {
                        0 -> {
                            binding.btnSleep.text = "Sleep"
                            Toast.makeText(this, "Sleep timer turned off", Toast.LENGTH_SHORT).show()
                        }
                        1 -> startSleepCountdown(15 * 60 * 1000L, "15m")
                        2 -> startSleepCountdown(30 * 60 * 1000L, "30m")
                        3 -> startSleepCountdown(60 * 60 * 1000L, "60m")
                        4 -> startSleepCountdown(90 * 60 * 1000L, "90m")
                        5 -> {
                            stopAtEpisodeEnd = true
                            binding.btnSleep.text = "Sleep (End)"
                            Toast.makeText(this, "Will stop at end of episode", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    private fun startSleepCountdown(durationMs: Long, label: String) {
        binding.btnSleep.text = "Sleep ($label)"
        Toast.makeText(this, "Sleep timer set for $label", Toast.LENGTH_SHORT).show()
        sleepTimerJob?.cancel()
        sleepTimerJob = lifecycleScope.launch(Dispatchers.Main) {
            delay(durationMs)
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this@PlaybackActivity, "Sleep timer expired. Stopping playback.", Toast.LENGTH_SHORT).show()
                if (com.frank.cleantvplayer.cast.CastManager.isConnected()) {
                    com.frank.cleantvplayer.cast.CastManager.stopRemotePlayback()
                }
                player?.pause()
                finish()
            }
        }
    }

    private fun showSubtitleStyleDialog() {
        val sizes = arrayOf(SubtitleStylePreferences.SIZE_SMALL, SubtitleStylePreferences.SIZE_MEDIUM, SubtitleStylePreferences.SIZE_LARGE)
        val colors = arrayOf(SubtitleStylePreferences.COLOR_WHITE, SubtitleStylePreferences.COLOR_YELLOW, SubtitleStylePreferences.COLOR_CYAN)
        val bgs = arrayOf(SubtitleStylePreferences.BG_TRANSLUCENT, SubtitleStylePreferences.BG_SOLID_BLACK, SubtitleStylePreferences.BG_NONE)
        val positions = arrayOf(SubtitleStylePreferences.POS_TOP_CENTER, SubtitleStylePreferences.POS_BOTTOM)

        val currentSize = SubtitleStylePreferences.getSize(this)
        val currentColor = SubtitleStylePreferences.getColor(this)
        val currentBg = SubtitleStylePreferences.getBackground(this)
        val currentPos = SubtitleStylePreferences.getPosition(this)

        val options = arrayOf(
            "Size: $currentSize",
            "Color: $currentColor",
            "Background: $currentBg",
            "Position: $currentPos"
        )

        AlertDialog.Builder(this)
            .setTitle("Subtitle Appearance")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Subtitle Size")
                            .setItems(sizes) { _, sIdx ->
                                SubtitleStylePreferences.setSize(this, sizes[sIdx])
                                applyCurrentSubtitleStyle()
                            }.show()
                    }
                    1 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Subtitle Color")
                            .setItems(colors) { _, cIdx ->
                                SubtitleStylePreferences.setColor(this, colors[cIdx])
                                applyCurrentSubtitleStyle()
                            }.show()
                    }
                    2 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Subtitle Background")
                            .setItems(bgs) { _, bIdx ->
                                SubtitleStylePreferences.setBackground(this, bgs[bIdx])
                                applyCurrentSubtitleStyle()
                            }.show()
                    }
                    3 -> {
                        AlertDialog.Builder(this)
                            .setTitle("Subtitle Position")
                            .setItems(positions) { _, pIdx ->
                                SubtitleStylePreferences.setPosition(this, positions[pIdx])
                                applyCurrentSubtitleStyle()
                            }.show()
                    }
                }
            }
            .setPositiveButton("Done", null)
            .show()
    }

    private fun applyStyleToSubtitleView(subView: androidx.media3.ui.SubtitleView?) {
        subView ?: return
        subView.setApplyEmbeddedStyles(false)
        subView.setFractionalTextSize(SubtitleStylePreferences.getFractionalTextSize(this))
        subView.setStyle(SubtitleStylePreferences.getCaptionStyle(this))
        subView.setBottomPaddingFraction(SubtitleStylePreferences.getBottomPaddingFraction(this))
    }

    private fun applyCurrentSubtitleStyle() {
        applyStyleToSubtitleView(binding.playerView.subtitleView)
        applyStyleToSubtitleView(multiViewBinding?.playerView1?.subtitleView)
        applyStyleToSubtitleView(multiViewBinding?.playerView2?.subtitleView)
    }

    private fun hasTextTrack(exo: ExoPlayer?): Boolean {
        val groups = exo?.currentTracks?.groups ?: return false
        for (group in groups) {
            if (group.type == androidx.media3.common.C.TRACK_TYPE_TEXT) {
                for (i in 0 until group.length) {
                    if (group.isTrackSupported(i)) return true
                }
            }
        }
        return false
    }

    private fun isTextTrackEnabled(exo: ExoPlayer?): Boolean {
        val groups = exo?.currentTracks?.groups ?: return false
        if (exo.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_TEXT)) {
            return false
        }
        for (group in groups) {
            if (group.type == androidx.media3.common.C.TRACK_TYPE_TEXT) {
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) return true
                }
            }
        }
        return false
    }

    private fun setLiveCcEnabled(exo: ExoPlayer?, enabled: Boolean) {
        exo ?: return
        if (!enabled) {
            exo.trackSelectionParameters = exo.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
                .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_TEXT)
                .build()
        } else {
            val builder = exo.trackSelectionParameters
                .buildUpon()
                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false)
            var firstGroup: androidx.media3.common.Tracks.Group? = null
            var firstIdx = -1
            for (group in exo.currentTracks.groups) {
                if (group.type == androidx.media3.common.C.TRACK_TYPE_TEXT) {
                    for (i in 0 until group.length) {
                        if (group.isTrackSupported(i)) {
                            firstGroup = group
                            firstIdx = i
                            break
                        }
                    }
                }
                if (firstGroup != null) break
            }
            if (firstGroup != null && firstIdx >= 0) {
                builder.setOverrideForType(
                    androidx.media3.common.TrackSelectionOverride(firstGroup.mediaTrackGroup, firstIdx)
                )
            }
            exo.trackSelectionParameters = builder.build()
            applyCurrentSubtitleStyle()
        }
    }

    private fun createTextOffsetRenderersFactory(): androidx.media3.exoplayer.RenderersFactory {
        return object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildTextRenderers(
                context: android.content.Context,
                output: androidx.media3.exoplayer.text.TextOutput,
                outputLooper: android.os.Looper,
                extensionRendererMode: Int,
                out: ArrayList<androidx.media3.exoplayer.Renderer>
            ) {
                super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, out)
                for (i in out.indices) {
                    val delegate = out[i]
                    out[i] = object : androidx.media3.exoplayer.Renderer by delegate {
                        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
                            val adjustedUs = (positionUs - currentSubtitleOffsetMs * 1000L).coerceAtLeast(0L)
                            delegate.render(adjustedUs, elapsedRealtimeUs)
                        }
                    }
                }
            }
        }
    }

    private fun updateMultiViewCcLabel(btn: android.widget.Button?, exo: ExoPlayer?) {
        btn ?: return
        btn.text = if (isTextTrackEnabled(exo)) "CC: On" else "CC: Off"
    }

    private fun updateSubtitleButtonLabel() {
        val exo = player
        if (!isTextTrackEnabled(exo)) {
            binding.btnSubtitles.text = "CC: Off"
            return
        }
        var activeLang: String? = null
        val groups = exo?.currentTracks?.groups ?: emptyList()
        for (group in groups) {
            if (group.type == androidx.media3.common.C.TRACK_TYPE_TEXT) {
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) {
                        activeLang = group.getTrackFormat(i).language
                        break
                    }
                }
            }
            if (activeLang != null) break
        }
        val code = activeLang?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("und", ignoreCase = true) }
            ?.uppercase()
        binding.btnSubtitles.text = if (code != null) "CC: $code" else "CC: On"
    }

    private fun handleEpisodeEnded() {
        val authRepo = AuthRepository(this)
        val token = authRepo.token
        if (token.isBlank() || streamId <= 0 || !hasKnownEpisodeIdentity) return
        if (!com.frank.cleantvplayer.util.AutoplayPreferences.isAutoplayEnabled(this, streamId.toString())) {
            return
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val client = MediaApiClient.getInstance(this@PlaybackActivity)
            val details = client.getSeriesDetails(streamId, token) ?: return@launch
            val allEpisodes = details.seasons.flatMap { season ->
                season.episodes.map { it.copy(season = season.seasonNumber) }
            }

            val nextEp = allEpisodes.firstOrNull {
                it.season == seriesSeason && it.episodeNumber == seriesEpisode + 1
            } ?: allEpisodes.firstOrNull {
                it.season == seriesSeason + 1 && it.episodeNumber == 1
            }

            if (nextEp != null) {
                nextEpisodeTarget = nextEp
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    showNextEpisodeCountdown(nextEp)
                }
            }
        }
    }

    private fun showNextEpisodeCountdown(episode: EpisodeDetail) {
        binding.layoutNextEpisode.visibility = View.VISIBLE
        binding.tvNextEpisodeTitle.text = episode.displayTitle
        binding.btnPlayNextNow.setOnClickListener {
            playNextEpisode(episode)
        }
        binding.btnCancelNext.setOnClickListener {
            nextEpisodeCountdownJob?.cancel()
            binding.layoutNextEpisode.visibility = View.GONE
        }

        nextEpisodeCountdownJob?.cancel()
        nextEpisodeCountdownJob = lifecycleScope.launch(Dispatchers.Main) {
            for (sec in 5 downTo 1) {
                binding.tvNextEpisodeCountdown.text = "Next episode starts in ${sec}s..."
                delay(1000L)
            }
            playNextEpisode(episode)
        }
    }

    private fun playNextEpisode(episode: EpisodeDetail) {
        nextEpisodeCountdownJob?.cancel()
        binding.layoutNextEpisode.visibility = View.GONE
        val streamUrl = episode.hd ?: episode.sd ?: episode.uhd
        val epMediaId = if (episode.episodeId > 0) episode.episodeId.toString() else "${streamId}_s${episode.season}e${episode.episodeNumber}"

        val intent = Intent(this, PlaybackActivity::class.java).apply {
            putExtra(EXTRA_STREAM_ID, streamId)
            putExtra(EXTRA_SEASON, episode.season)
            putExtra(EXTRA_EPISODE, episode.episodeNumber)
            putExtra(EXTRA_MEDIA_ID, epMediaId)
            putExtra(EXTRA_TITLE, "$baseSeriesTitle - S${episode.season}E${episode.episodeNumber}: ${episode.name}")
            putExtra(EXTRA_BASE_TITLE, baseSeriesTitle)
            putExtra(EXTRA_IS_LIVE, false)
            putExtra(EXTRA_MEDIA_TYPE, "SERIES")
            putExtra(EXTRA_POSTER_URL, episode.cover ?: episode.backdrop ?: posterUrl)
            if (!streamUrl.isNullOrBlank()) {
                putExtra(EXTRA_STREAM_URL, streamUrl)
            }
        }
        startActivity(intent)
        finish()
    }

    private fun setupFavoriteButton() {
        val isSeries = mediaType.equals("SERIES", ignoreCase = true)
        val favKey = when {
            isLive -> if (streamId > 0) streamId.toString() else mediaId
            isSeries -> if (streamId > 0) streamId.toString() else mediaId.substringBefore("_s")
            else -> if (streamId > 0) streamId.toString() else mediaId
        }
        if (mediaType.equals("TRAILER", ignoreCase = true) || favKey.isBlank()) {
            binding.btnFavorite.visibility = View.GONE
            return
        }
        binding.btnFavorite.visibility = View.VISIBLE
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        val authRepo = AuthRepository(this)

        fun updateFavUi(isFav: Boolean) {
            if (isFav) {
                binding.btnFavorite.text = "★ Fav"
                binding.btnFavorite.setTextColor(ContextCompat.getColor(this, R.color.accent_gold))
            } else {
                binding.btnFavorite.text = "☆ Fav"
                binding.btnFavorite.setTextColor(ContextCompat.getColor(this, R.color.text_white))
            }
        }

        updateFavUi(favRepo.isFavorite(favKey))

        binding.btnFavorite.setOnClickListener {
            val nowFav = if (isLive) {
                if (streamId > 0) {
                    val ch = com.frank.cleantvplayer.data.Channel(
                        streamId = streamId,
                        name = videoTitle,
                        logoUrl = posterUrl,
                        streamUrl = activeStreamUrl
                    )
                    favRepo.toggleFavoriteChannel(ch, authRepo.token)
                } else {
                    val item = com.frank.cleantvplayer.data.MediaItem(
                        rawId = mediaId.takeIf { it.isNotBlank() },
                        title = videoTitle,
                        explicitType = "LIVE",
                        isLiveRaw = 1,
                        streamUrl = activeStreamUrl,
                        cover = posterUrl
                    )
                    favRepo.toggleFavorite(item, authRepo.token)
                }
            } else {
                val item = com.frank.cleantvplayer.data.MediaItem(
                    code = if (streamId > 0) streamId else null,
                    rawId = favKey,
                    title = if (isSeries) baseSeriesTitle else videoTitle,
                    explicitType = if (isSeries) "SERIES" else "MOVIE",
                    streamUrl = activeStreamUrl,
                    cover = posterUrl
                )
                favRepo.toggleFavorite(item, authRepo.token)
            }
            updateFavUi(nowFav)
            val msg = if (isLive) {
                if (nowFav) "Channel added to Favorites" else "Channel removed from Favorites"
            } else {
                if (nowFav) "Added to Favorites" else "Removed from Favorites"
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupSubtitleButton() {
        if (isLive) {
            binding.btnSubtitles.visibility = if (hasTextTrack(player)) View.VISIBLE else View.GONE
        }
        updateSubtitleButtonLabel()
        binding.btnSubtitles.setOnClickListener {
            val p = player
            if (isLive) {
                val ccOn = isTextTrackEnabled(p)
                val offsetLabel = SubtitleStylePreferences.formatOffsetLabel(currentSubtitleOffsetMs)
                val liveOptions = arrayOf(
                    if (!ccOn) "✓ Off" else "  Off",
                    if (ccOn) "✓ CC" else "  CC",
                    "Subtitle Delay / Offset ($offsetLabel)...",
                    "Subtitle Appearance & Style..."
                )
                AlertDialog.Builder(this)
                    .setTitle("Closed Captions")
                    .setItems(liveOptions) { _, which ->
                        when (which) {
                            0 -> setLiveCcEnabled(player, false)
                            1 -> setLiveCcEnabled(player, true)
                            2 -> showSubtitleOffsetDialog()
                            3 -> showSubtitleStyleDialog()
                        }
                    }
                    .show()
                return@setOnClickListener
            }
            val embeddedTracks = mutableListOf<Pair<androidx.media3.common.Tracks.Group, Int>>()
            p?.currentTracks?.groups?.forEach { group ->
                if (group.type == androidx.media3.common.C.TRACK_TYPE_TEXT) {
                    for (i in 0 until group.length) {
                        if (group.isTrackSupported(i)) {
                            embeddedTracks.add(Pair(group, i))
                        }
                    }
                }
            }

            val providerSubs = latestStreamLinks?.subtitles ?: emptyList()
            val isThaiFallback = com.frank.cleantvplayer.util.FallbackPreferences.isThaiSubtitlesEnabled(this)

            val options = mutableListOf<String>()
            options.add("Off")

            embeddedTracks.forEach { (group, idx) ->
                val format = group.getTrackFormat(idx)
                val isSelected = group.isTrackSelected(idx)
                val lang = format.language ?: "und"
                val prefix = if (isSelected) "✓ " else "  "
                val trackName = format.label ?: if (format.sampleMimeType?.contains("cea", true) == true) {
                    "Closed Captions ($lang)"
                } else {
                    "Embedded ($lang)"
                }
                options.add("$prefix$trackName")
            }

            providerSubs.forEach { sub ->
                val label = sub.display_language.ifBlank { sub.iso_lang.ifBlank { sub.file_name } }
                options.add("  $label")
            }

            if (isThaiFallback) {
                options.add("[Fallback] Search Thai Subtitles / Local Import")
            }
            val offsetLabel = SubtitleStylePreferences.formatOffsetLabel(currentSubtitleOffsetMs)
            options.add("Subtitle Delay / Offset ($offsetLabel)...")
            options.add("Subtitle Appearance & Style...")

            AlertDialog.Builder(this)
                .setTitle("Select Subtitles / CC")
                .setItems(options.toTypedArray()) { _, which ->
                    val exo = player ?: return@setItems
                    when {
                        which == 0 -> {
                            exo.trackSelectionParameters = exo.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
                                .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_TEXT)
                                .build()
                            removeSubtitles()
                        }
                        which in 1..embeddedTracks.size -> {
                            val (group, trackIndex) = embeddedTracks[which - 1]
                            exo.trackSelectionParameters = exo.trackSelectionParameters
                                .buildUpon()
                                .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, false)
                                .setOverrideForType(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
                                .build()
                        }
                        which in (embeddedTracks.size + 1)..(embeddedTracks.size + providerSubs.size) -> {
                            val sub = providerSubs[which - 1 - embeddedTracks.size]
                            val subConfig = MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.URL))
                                .setMimeType(deriveSubtitleMime(sub.URL))
                                .setLanguage(sub.iso_lang.ifBlank { "und" })
                                .setLabel(sub.display_language.ifBlank { "Subtitles" })
                                .setSelectionFlags(androidx.media3.common.C.SELECTION_FLAG_DEFAULT)
                                .build()
                            applySubtitleConfiguration(subConfig)
                        }
                        isThaiFallback && which == options.size - 3 -> {
                            ThaiSubtitleManager.showImportDialog(
                                this,
                                lifecycleScope,
                                videoTitle,
                                object : ThaiSubtitleManager.SubtitleCallback {
                                    override fun onSubtitleReady(
                                        uri: Uri,
                                        label: String,
                                        language: String,
                                        config: MediaItem.SubtitleConfiguration
                                    ) {
                                        applySubtitleConfiguration(config)
                                    }
                                },
                                onPickDocument = {
                                    subtitleSafPicker.launch(arrayOf("application/x-subrip", "text/vtt", "text/plain", "*/*"))
                                }
                            )
                        }
                        which == options.size - 2 -> {
                            showSubtitleOffsetDialog()
                        }
                        which == options.size - 1 -> {
                            showSubtitleStyleDialog()
                        }
                    }
                }
                .show()
        }
    }

    private fun showSubtitleOffsetDialog() {
        val options = arrayOf(
            "-1.0s (Earlier)",
            "-0.5s (Earlier)",
            "-0.1s (Earlier)",
            "Reset to 0.0s",
            "+0.1s (Later)",
            "+0.5s (Later)",
            "+1.0s (Later)"
        )
        val currentLabel = SubtitleStylePreferences.formatOffsetLabel(currentSubtitleOffsetMs)
        AlertDialog.Builder(this)
            .setTitle("Subtitle Delay / Offset ($currentLabel)")
            .setItems(options, object : android.content.DialogInterface.OnClickListener {
                override fun onClick(dialog: android.content.DialogInterface?, which: Int) {
                    currentSubtitleOffsetMs = when (which) {
                        0 -> (currentSubtitleOffsetMs - 1000L).coerceIn(-10_000L, 10_000L)
                        1 -> (currentSubtitleOffsetMs - 500L).coerceIn(-10_000L, 10_000L)
                        2 -> (currentSubtitleOffsetMs - 100L).coerceIn(-10_000L, 10_000L)
                        3 -> 0L
                        4 -> (currentSubtitleOffsetMs + 100L).coerceIn(-10_000L, 10_000L)
                        5 -> (currentSubtitleOffsetMs + 500L).coerceIn(-10_000L, 10_000L)
                        6 -> (currentSubtitleOffsetMs + 1000L).coerceIn(-10_000L, 10_000L)
                        else -> currentSubtitleOffsetMs
                    }
                    SubtitleStylePreferences.setSubtitleOffsetMs(this@PlaybackActivity, mediaId, currentSubtitleOffsetMs)
                    val newLabel = SubtitleStylePreferences.formatOffsetLabel(currentSubtitleOffsetMs)
                    Toast.makeText(this@PlaybackActivity, "Subtitle offset: $newLabel", Toast.LENGTH_SHORT).show()
                }
            })
            .setNegativeButton("Done", null)
            .show()
    }

    private fun removeSubtitles() {
        val currentExo = player ?: return
        val currentUrl = activeStreamUrl ?: return
        val currentPos = currentExo.currentPosition

        val mediaUri = if (currentUrl.startsWith("/") || currentUrl.startsWith("file://")) {
            val cleanPath = currentUrl.removePrefix("file://")
            Uri.fromFile(File(cleanPath))
        } else {
            Uri.parse(currentUrl)
        }

        val updatedMediaItem = MediaItem.fromUri(mediaUri)
        currentExo.setMediaItem(updatedMediaItem)
        currentExo.prepare()
        currentExo.seekTo(currentPos)
        currentExo.play()
        Toast.makeText(this, "Subtitles turned off", Toast.LENGTH_SHORT).show()
    }

    private fun setupSkipButtons() {
        if (isLive) {
            binding.btnRewind10.visibility = View.GONE
            binding.btnForward30.visibility = View.GONE
        } else {
            binding.btnRewind10.visibility = View.VISIBLE
            binding.btnForward30.visibility = View.VISIBLE
            binding.btnRewind10.setOnClickListener { seekBackward10() }
            binding.btnForward30.setOnClickListener { seekForward30() }
        }
    }

    private fun seekBackward10() {
        val currentExo = player ?: return
        val target = (currentExo.currentPosition - 10_000L).coerceAtLeast(0L)
        currentExo.seekTo(target)
        showSeekFeedback("-10s")
    }

    private fun seekForward30() {
        val currentExo = player ?: return
        val dur = if (currentExo.duration > 0) currentExo.duration else Long.MAX_VALUE
        val target = (currentExo.currentPosition + 30_000L).coerceAtMost(dur)
        currentExo.seekTo(target)
        showSeekFeedback("+30s")
    }

    private fun showSeekFeedback(text: String) {
        binding.tvSeekFeedback.text = text
        binding.tvSeekFeedback.visibility = View.VISIBLE
        feedbackRunnable?.let { binding.tvSeekFeedback.removeCallbacks(it) }
        feedbackRunnable = Runnable {
            binding.tvSeekFeedback.visibility = View.GONE
        }.also {
            binding.tvSeekFeedback.postDelayed(it, 1200L)
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isMultiView && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (focusedPane != 1) {
                        setFocusedPane(1)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (focusedPane != 2) {
                        setFocusedPane(2)
                        return true
                    }
                }
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_DPAD_UP -> {
                    changeFocusedChannel(true)
                    return true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    changeFocusedChannel(false)
                    return true
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                    exitMultiView()
                    return true
                }
                KeyEvent.KEYCODE_PROG_YELLOW -> {
                    swapPanes()
                    return true
                }
            }
        }
        if (!isLive && event.action == KeyEvent.ACTION_DOWN) {
            val controllerVisible = binding.playerView.isControllerFullyVisible || isFocusInTopControls()
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> {
                    seekForward30()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> {
                    seekBackward10()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!controllerVisible) {
                        seekForward30()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (!controllerVisible) {
                        seekBackward10()
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun deriveSubtitleMime(url: String): String {
        val clean = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            clean.endsWith(".vtt") -> androidx.media3.common.MimeTypes.TEXT_VTT
            clean.endsWith(".ass") || clean.endsWith(".ssa") -> androidx.media3.common.MimeTypes.TEXT_SSA
            else -> androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
        }
    }

    private fun startPeriodicSave() {
        saveJob?.cancel()
        if (isLive) return
        saveJob = lifecycleScope.launch(Dispatchers.Main) {
            while (isActive) {
                delay(30_000L) // 30 seconds periodic save interval
                saveCurrentPlaybackPosition()
            }
        }
    }

    private fun saveCurrentPlaybackPosition() {
        if (isLive || mediaId.isBlank() || mediaType.equals("TRAILER", ignoreCase = true)) return
        val currentExo = player ?: return
        val current = currentExo.currentPosition
        val duration = currentExo.duration
        if (current > 0 && duration > 0) {
            val type = when {
                activeStreamUrl?.startsWith("/") == true || activeStreamUrl?.startsWith("file://") == true -> "RECORDING"
                mediaType.equals("SERIES", ignoreCase = true) -> "SERIES"
                else -> "MOVIE"
            }
            val saveEpisodeIdentity = mediaType.equals("SERIES", ignoreCase = true) && hasKnownEpisodeIdentity
            PlaybackPositionRepository.getInstance(this).savePosition(
                id = mediaId,
                title = videoTitle,
                type = type,
                positionMs = current,
                durationMs = duration,
                streamUrl = activeStreamUrl,
                streamId = streamId,
                posterUrl = posterUrl,
                isLive = isLive,
                season = if (saveEpisodeIdentity) seriesSeason else null,
                episode = if (saveEpisodeIdentity) seriesEpisode else null
            )
        }
    }

    private fun applySubtitleConfiguration(subConfig: MediaItem.SubtitleConfiguration) {
        val currentExo = player ?: return
        val currentUrl = activeStreamUrl ?: return
        val currentPos = currentExo.currentPosition

        val mediaUri = if (currentUrl.startsWith("/") || currentUrl.startsWith("file://")) {
            val cleanPath = currentUrl.removePrefix("file://")
            Uri.fromFile(File(cleanPath))
        } else {
            Uri.parse(currentUrl)
        }

        val updatedMediaItem = MediaItem.Builder()
            .setUri(mediaUri)
            .setSubtitleConfigurations(listOf(subConfig))
            .build()

        currentExo.setMediaItem(updatedMediaItem)
        currentExo.prepare()
        currentExo.seekTo(currentPos)
        currentExo.play()

        Toast.makeText(this, "Subtitles applied: ${subConfig.label}", Toast.LENGTH_SHORT).show()
    }

    private fun playMedia(url: String) {
        val currentExo = player ?: return
        activeStreamUrl = url
        currentSubtitleOffsetMs = SubtitleStylePreferences.getSubtitleOffsetMs(this, mediaId)

        if (!com.frank.cleantvplayer.util.DeviceModeManager.isTv(this) && com.frank.cleantvplayer.cast.CastManager.isConnected()) {
            handleCastStarted()
            return
        }

        val mediaUri = if (url.startsWith("/") || url.startsWith("file://")) {
            val cleanPath = url.removePrefix("file://")
            Uri.fromFile(File(cleanPath))
        } else {
            Uri.parse(url)
        }

        val positionRepo = PlaybackPositionRepository.getInstance(this)
        val shouldRestart = intent.getBooleanExtra(EXTRA_RESTART, false)
        val savedPosition = if (!isLive && !shouldRestart) positionRepo.getPosition(mediaId) else null

        val mediaItem = if (isLive) {
            val liveConfig = MediaItem.LiveConfiguration.Builder()
                .setTargetOffsetMs(3000L)
                .setMinOffsetMs(2000L)
                .setMaxOffsetMs(30000L)
                .setMinPlaybackSpeed(0.97f)
                .setMaxPlaybackSpeed(1.03f)
                .build()
            MediaItem.Builder()
                .setUri(mediaUri)
                .setLiveConfiguration(liveConfig)
                .build()
        } else {
            val localPath = if (url.startsWith("/") || url.startsWith("file://")) url.removePrefix("file://") else null
            val offlineSubPath = if (localPath != null) {
                com.frank.cleantvplayer.dvr.DvrManager.getRecordings(this)
                    .firstOrNull { it.filePath == localPath }?.subtitlePath
                    ?.takeIf { File(it).exists() }
            } else null

            if (offlineSubPath != null) {
                val mime = if (offlineSubPath.endsWith(".vtt", true)) {
                    androidx.media3.common.MimeTypes.TEXT_VTT
                } else {
                    androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
                }
                val subConfig = MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(File(offlineSubPath)))
                    .setMimeType(mime)
                    .setLanguage("und")
                    .setLabel("Downloaded Subtitles")
                    .setSelectionFlags(androidx.media3.common.C.SELECTION_FLAG_DEFAULT)
                    .build()
                MediaItem.Builder()
                    .setUri(mediaUri)
                    .setSubtitleConfigurations(listOf(subConfig))
                    .build()
            } else {
                MediaItem.fromUri(mediaUri)
            }
        }
        if (isLive) {
            binding.btnSubtitles.visibility = View.GONE
            updateTopControlsFocusOrder()
            multiViewBinding?.btnCcPane1?.visibility = View.GONE
            setLiveCcEnabled(currentExo, false)
        }
        currentExo.setMediaItem(mediaItem)
        currentExo.prepare()

        if (savedPosition != null && savedPosition.positionMs > 0 && !savedPosition.isWatched) {
            currentExo.seekTo(savedPosition.positionMs)
            val sec = (savedPosition.positionMs / 1000) % 60
            val min = (savedPosition.positionMs / (1000 * 60)) % 60
            val hr = savedPosition.positionMs / (1000 * 60 * 60)
            val timeStr = if (hr > 0) String.format("%02d:%02d:%02d", hr, min, sec) else String.format("%02d:%02d", min, sec)
            Toast.makeText(this, "Resuming playback at $timeStr", Toast.LENGTH_SHORT).show()
        }

        currentExo.play()
    }

    private fun resolveStreamUrlAndPlay() {
        binding.playerBuffering.visibility = View.VISIBLE
        lifecycleScope.launch(Dispatchers.IO) {
            val apiClient = MediaApiClient.getInstance(this@PlaybackActivity)
            val authRepo = AuthRepository(this@PlaybackActivity)
            val streamLinks = if (mediaType.equals("SERIES", ignoreCase = true)) {
                if (!hasKnownEpisodeIdentity && streamId > 0) {
                    val details = apiClient.getSeriesDetails(streamId, authRepo.token)
                    val latestSeason = details?.seasons?.maxByOrNull { it.seasonNumber }
                    val latestEp = latestSeason?.episodes?.maxByOrNull { it.episodeNumber }
                    if (latestSeason != null && latestEp != null) {
                        seriesSeason = latestSeason.seasonNumber
                        seriesEpisode = latestEp.episodeNumber
                        hasKnownEpisodeIdentity = true
                        withContext(Dispatchers.Main) {
                            if (!isFinishing && !isDestroyed) {
                                videoTitle = "$baseSeriesTitle - S${seriesSeason}E${seriesEpisode}: ${latestEp.name}"
                            }
                        }
                    }
                }
                if (hasKnownEpisodeIdentity) {
                    apiClient.getSeriesLinks(streamId, seriesSeason, seriesEpisode, authRepo.token)
                } else {
                    null
                }
            } else if (mediaType.equals("LIVE", ignoreCase = true)) {
                apiClient.getLiveLinks(streamId, authRepo.token)
            } else {
                apiClient.getMovieLinks(streamId, authRepo.token)
            }
            Log.d("PlaybackActivity", "Resolved stream links for $mediaType id $streamId: $streamLinks")

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                binding.playerBuffering.visibility = View.GONE
                latestStreamLinks = streamLinks
                if ((streamLinks?.reconnectbufferTime ?: 0) > 0) {
                    liveReconnectBufferMs = streamLinks!!.reconnectbufferTime * 1000L
                }
                val link = streamLinks?.let { it.hdLink ?: it.sdLink ?: it.uhdLink ?: it.url }
                if (!link.isNullOrBlank()) {
                    Log.d("PlaybackActivity", "Selected stream url: $link")
                    playMedia(link)
                } else {
                    Log.w("PlaybackActivity", "No stream URL found in response for $mediaType id $streamId")
                    if (streamLinks?.error == 2 || streamLinks?.message?.contains("expired", ignoreCase = true) == true) {
                        AlertDialog.Builder(this@PlaybackActivity)
                            .setTitle("Session Expired")
                            .setMessage("Your login session has expired. Please sign in again.")
                            .setCancelable(false)
                            .setPositiveButton("Sign In") { _, _ ->
                                authRepo.clearSession()
                                val intent = Intent(this@PlaybackActivity, LoginActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                }
                                startActivity(intent)
                                finish()
                            }
                            .show()
                    } else {
                        AlertDialog.Builder(this@PlaybackActivity)
                            .setTitle("Stream Unavailable")
                            .setMessage("Couldn't open this title — stream link resolution failed.")
                            .setPositiveButton("Retry") { _, _ ->
                                resolveStreamUrlAndPlay()
                            }
                            .setNegativeButton("Close") { _, _ ->
                                finish()
                            }
                            .show()
                    }
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        saveCurrentPlaybackPosition()
        if (!inPip) {
            saveJob?.cancel()
            player?.pause()
            player2?.pause()
        }
    }

    override fun onStop() {
        super.onStop()
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        saveCurrentPlaybackPosition()
        if (!inPip) {
            saveJob?.cancel()
            player?.pause()
            player2?.pause()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isPipReceiverRegistered) {
            try {
                unregisterReceiver(pipActionReceiver)
            } catch (_: Exception) {}
            isPipReceiverRegistered = false
        }
        castListener?.let { com.frank.cleantvplayer.cast.CastManager.removeListener(it) }
        bufferingTimeoutRunnable?.let { binding.root.removeCallbacks(it) }
        feedbackRunnable?.let { binding.tvSeekFeedback.removeCallbacks(it) }
        saveJob?.cancel()
        player2?.release()
        player2 = null
        player?.release()
        player = null
    }

    // ==========================================
    // F16: Multi-View (Split Screen) Implementation
    // ==========================================

    private fun loadLiveChannelsList() {
        lifecycleScope.launch(Dispatchers.IO) {
            val list = mutableListOf<MultiViewPickerItem>()
            try {
                val token = AuthRepository(this@PlaybackActivity).token
                if (token.isNotBlank()) {
                    val channels = MediaApiClient.getInstance(this@PlaybackActivity).getLiveChannels(token)
                    for (ch in channels) {
                        list.add(
                            MultiViewPickerItem(
                                title = ch.name,
                                streamUrl = ch.streamUrl,
                                streamId = ch.streamId,
                                isImported = false,
                                logoUrl = ch.logoUrl,
                                epgNow = ch.programs.firstOrNull()?.title
                            )
                        )
                    }
                }
            } catch (_: Exception) {}

            try {
                val imported = ImportedChannelRepository.getInstance(this@PlaybackActivity).getChannels()
                for (imp in imported) {
                    list.add(
                        MultiViewPickerItem(
                            title = imp.name,
                            streamUrl = imp.streamUrl,
                            streamId = -1,
                            isImported = true,
                            logoUrl = imp.logoUrl,
                            epgNow = imp.groupTitle.takeIf { !it.isNullOrBlank() } ?: "Imported"
                        )
                    )
                }
            } catch (_: Exception) {}

            withContext(Dispatchers.Main) {
                liveChannelsList = list
            }
        }
    }

    fun openChannelPickerForMultiView() {
        val picker = MultiViewChannelPicker(
            context = this,
            scope = lifecycleScope,
            excludeStreamId = streamId,
            excludeStreamUrl = activeStreamUrl,
            onChannelSelected = { item ->
                startMultiView(
                    title2 = item.title,
                    streamUrl2 = item.streamUrl,
                    streamId2 = item.streamId,
                    isImported2 = item.isImported,
                    logoUrl2 = item.logoUrl,
                    userAgent2 = item.userAgent,
                    referrer2 = item.httpReferrer
                )
            }
        )
        picker.show()
    }

    private fun initPlayer2(userAgent2: String? = customUserAgent2, referrer2: String? = customReferrer2) {
        val defaultUserAgent = ProviderConfig.load(this).userAgent
        val resolvedUserAgent = if (!userAgent2.isNullOrBlank()) userAgent2 else defaultUserAgent
        val httpDataSourceFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setUserAgent(resolvedUserAgent)
            .setConnectTimeoutMs(8000)
            .setReadTimeoutMs(12000)
            .setAllowCrossProtocolRedirects(true)
        if (!referrer2.isNullOrBlank()) {
            httpDataSourceFactory.setDefaultRequestProperties(mapOf("Referer" to referrer2))
        }
        val dataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(this, httpDataSourceFactory)

        val isAggressive = com.frank.cleantvplayer.util.FallbackPreferences.isAggressiveRetryEnabled(this)
        val maxRetries = if (isAggressive) 6 else 3
        val errorHandlingPolicy = object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(maxRetries) {
            override fun getRetryDelayMsFor(loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val normalDelay = super.getRetryDelayMsFor(loadErrorInfo)
                return if (normalDelay == androidx.media3.common.C.TIME_UNSET) normalDelay else Math.min(normalDelay, 15000L)
            }
        }

        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
            .setDataSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(errorHandlingPolicy)

        val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(30000, 60000, 2500, 5000)
            .build()
        val bandwidthMeter = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(this)

        player2 = ExoPlayer.Builder(this, createTextOffsetRenderersFactory())
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setBandwidthMeter(bandwidthMeter)
            .build().apply {
                playWhenReady = true
                volume = 0f
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        val mv = multiViewBinding ?: return
                        mv.bufferingOverlay2.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                    }
                    override fun onTracksChanged(tracks: Tracks) {
                        val mv = multiViewBinding ?: return
                        val hasCc = hasTextTrack(player2)
                        mv.btnCcPane2.visibility = if (hasCc) View.VISIBLE else View.GONE
                        updateMultiViewCcLabel(mv.btnCcPane2, player2)
                    }

                override fun onPlayerError(error: PlaybackException) {
                        Log.e("PlaybackActivity", "Player 2 Error: ${error.message}", error)
                        if (!activeStreamUrl2.isNullOrBlank()) {
                            binding.root.postDelayed({
                                if (isMultiView && !isFinishing && !isDestroyed) {
                                    playMedia2(activeStreamUrl2!!)
                                }
                            }, 3000L)
                        }
                    }
                })
            }
    }

    private fun startMultiView(
        title2: String,
        streamUrl2: String?,
        streamId2: Int,
        isImported2: Boolean,
        logoUrl2: String?,
        userAgent2: String? = null,
        referrer2: String? = null
    ) {
        if (isFinishing || isDestroyed) return
        isMultiView = true
        focusedPane = 1
        videoTitle2 = title2
        activeStreamUrl2 = streamUrl2
        this.streamId2 = streamId2
        this.isImported2 = isImported2
        posterUrl2 = logoUrl2
        customUserAgent2 = userAgent2
        customReferrer2 = referrer2

        val mv = ActivityPlaybackMultiviewBinding.inflate(layoutInflater)
        multiViewBinding = mv
        setContentView(mv.root)

        // Detach player 1 from single-view playerView and attach to mv.playerView1
        binding.playerView.player = null
        mv.playerView1.player = player
        player?.volume = 1.0f

        // Init player 2 and attach to mv.playerView2
        if (player2 == null) {
            initPlayer2(userAgent2, referrer2)
        }
        mv.playerView2.player = player2
        player2?.volume = 0.0f

        // Headers
        mv.tvTitle1.text = videoTitle
        loadLogoInto(posterUrl, mv.ivLogo1)

        mv.tvTitle2.text = videoTitle2
        loadLogoInto(posterUrl2, mv.ivLogo2)

        // Setup touch / click listeners
        mv.layoutPane1.setOnClickListener { setFocusedPane(1) }
        mv.layoutPane2.setOnClickListener { setFocusedPane(2) }
        mv.btnDiagMultiView.setOnClickListener {
            val sb = StringBuilder()
            sb.append("--- Split Screen Multi-View Diagnostics ---\n")
            sb.append("Focused Pane: ").append(focusedPane).append(" (Audio Active)\n\n")
            sb.append("[Pane 1 - ").append(videoTitle).append("]\n")
            sb.append(com.frank.cleantvplayer.util.HlsDiagnosticsHelper.inspectActivePlayer(player, videoTitle))
            sb.append("\n[Pane 2 - ").append(videoTitle2).append("]\n")
            sb.append(com.frank.cleantvplayer.util.HlsDiagnosticsHelper.inspectActivePlayer(player2, videoTitle2))
            AlertDialog.Builder(this)
                .setTitle("Multi-View Stream Diagnostics")
                .setMessage(sb.toString())
                .setPositiveButton("OK", null)
                .show()
        }
        mv.btnSwapPanes.setOnClickListener { swapPanes() }
        mv.btnExitMultiView.setOnClickListener { exitMultiView() }
        mv.btnSleepMultiView.setOnClickListener { binding.btnSleep.performClick() }

        mv.btnCcPane1.visibility = if (hasTextTrack(player)) View.VISIBLE else View.GONE
        updateMultiViewCcLabel(mv.btnCcPane1, player)
        mv.btnCcPane1.setOnClickListener {
            val enable = !isTextTrackEnabled(player)
            setLiveCcEnabled(player, enable)
            updateMultiViewCcLabel(mv.btnCcPane1, player)
        }

        mv.btnCcPane2.visibility = if (hasTextTrack(player2)) View.VISIBLE else View.GONE
        updateMultiViewCcLabel(mv.btnCcPane2, player2)
        mv.btnCcPane2.setOnClickListener {
            val enable = !isTextTrackEnabled(player2)
            setLiveCcEnabled(player2, enable)
            updateMultiViewCcLabel(mv.btnCcPane2, player2)
        }
        applyCurrentSubtitleStyle()

        // Start playing second stream
        if (!activeStreamUrl2.isNullOrBlank()) {
            playMedia2(activeStreamUrl2!!)
        } else if (streamId2 > 0) {
            resolveStreamUrlAndPlay2()
        }

        setFocusedPane(1)
        showMultiViewFeedback("Split Screen: $videoTitle & $videoTitle2")
    }

    private fun playMedia2(url: String) {
        val p2 = player2 ?: return
        activeStreamUrl2 = url
        val mediaUri = if (url.startsWith("/") || url.startsWith("file://")) {
            val cleanPath = url.removePrefix("file://")
            Uri.fromFile(File(cleanPath))
        } else {
            Uri.parse(url)
        }
        val mediaItem = MediaItem.fromUri(mediaUri)
        multiViewBinding?.btnCcPane2?.visibility = View.GONE
        setLiveCcEnabled(p2, false)
        p2.setMediaItem(mediaItem)
        p2.prepare()
        p2.play()
    }

    private fun resolveStreamUrlAndPlay2() {
        val sid = streamId2
        if (sid <= 0) return
        multiViewBinding?.bufferingOverlay2?.visibility = View.VISIBLE
        lifecycleScope.launch(Dispatchers.IO) {
            val apiClient = MediaApiClient.getInstance(this@PlaybackActivity)
            val authRepo = AuthRepository(this@PlaybackActivity)
            val streamLinks = apiClient.getLiveLinks(sid, authRepo.token)
            withContext(Dispatchers.Main) {
                if (!isMultiView || isFinishing || isDestroyed) return@withContext
                multiViewBinding?.bufferingOverlay2?.visibility = View.GONE
                val link = streamLinks?.let { it.hdLink ?: it.sdLink ?: it.uhdLink ?: it.url }
                if (!link.isNullOrBlank()) {
                    playMedia2(link)
                } else {
                    Toast.makeText(this@PlaybackActivity, "Second stream unavailable", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun setFocusedPane(pane: Int) {
        focusedPane = pane
        val mv = multiViewBinding ?: return
        if (pane == 1) {
            mv.borderOverlay1.visibility = View.VISIBLE
            mv.borderOverlay2.visibility = View.GONE
            player?.volume = 1.0f
            player2?.volume = 0.0f
            mv.badgeMuted1.visibility = View.GONE
            mv.badgeMuted2.visibility = View.VISIBLE
            showMultiViewFeedback("Focus: $videoTitle (Audio On)")
        } else {
            mv.borderOverlay1.visibility = View.GONE
            mv.borderOverlay2.visibility = View.VISIBLE
            player?.volume = 0.0f
            player2?.volume = 1.0f
            mv.badgeMuted1.visibility = View.VISIBLE
            mv.badgeMuted2.visibility = View.GONE
            showMultiViewFeedback("Focus: $videoTitle2 (Audio On)")
        }
    }

    private fun swapPanes() {
        val mv = multiViewBinding ?: return

        val tempTitle = videoTitle
        val tempUrl = activeStreamUrl
        val tempId = streamId
        val tempImported = isImported
        val tempPoster = posterUrl
        val tempLinks = latestStreamLinks

        videoTitle = videoTitle2
        activeStreamUrl = activeStreamUrl2
        streamId = streamId2
        isImported = isImported2
        posterUrl = posterUrl2
        latestStreamLinks = null

        videoTitle2 = tempTitle
        activeStreamUrl2 = tempUrl
        streamId2 = tempId
        isImported2 = tempImported
        posterUrl2 = tempPoster

        mv.tvTitle1.text = videoTitle
        loadLogoInto(posterUrl, mv.ivLogo1)

        mv.tvTitle2.text = videoTitle2
        loadLogoInto(posterUrl2, mv.ivLogo2)

        if (!activeStreamUrl.isNullOrBlank()) {
            playMedia(activeStreamUrl!!)
        } else if (streamId > 0) {
            resolveStreamUrlAndPlay()
        }

        if (!activeStreamUrl2.isNullOrBlank()) {
            playMedia2(activeStreamUrl2!!)
        } else if (streamId2 > 0) {
            resolveStreamUrlAndPlay2()
        }

        showMultiViewFeedback("⇄ Panes Swapped")
    }

    private fun exitMultiView() {
        if (!isMultiView) return
        isMultiView = false

        player2?.stop()
        player2?.release()
        player2 = null

        val mv = multiViewBinding
        if (mv != null) {
            mv.playerView1.player = null
            mv.playerView2.player = null
        }
        multiViewBinding = null

        if (focusedPane == 2) {
            videoTitle = videoTitle2
            activeStreamUrl = activeStreamUrl2
            streamId = streamId2
            isImported = isImported2
            posterUrl = posterUrl2
            latestStreamLinks = null
        }

        setContentView(binding.root)
        binding.playerView.player = player
        player?.volume = 1.0f

        setupTopControls()

        if (!activeStreamUrl.isNullOrBlank()) {
            playMedia(activeStreamUrl!!)
        } else if (streamId > 0) {
            resolveStreamUrlAndPlay()
        }

        showSeekFeedback("Single View: $videoTitle")
    }

    private fun changeFocusedChannel(next: Boolean) {
        if (liveChannelsList.isEmpty()) return
        val currentId = if (focusedPane == 1) streamId else streamId2
        val currentUrl = if (focusedPane == 1) activeStreamUrl else activeStreamUrl2
        val otherId = if (focusedPane == 1) streamId2 else streamId
        val otherUrl = if (focusedPane == 1) activeStreamUrl2 else activeStreamUrl

        var curIdx = liveChannelsList.indexOfFirst {
            (currentId > 0 && it.streamId == currentId) || (!currentUrl.isNullOrBlank() && it.streamUrl == currentUrl)
        }
        if (curIdx < 0) curIdx = 0

        var newIdx = if (next) {
            (curIdx + 1) % liveChannelsList.size
        } else {
            (curIdx - 1 + liveChannelsList.size) % liveChannelsList.size
        }

        var target = liveChannelsList[newIdx]
        if ((otherId > 0 && target.streamId == otherId) || (!otherUrl.isNullOrBlank() && target.streamUrl == otherUrl)) {
            newIdx = if (next) {
                (newIdx + 1) % liveChannelsList.size
            } else {
                (newIdx - 1 + liveChannelsList.size) % liveChannelsList.size
            }
            target = liveChannelsList[newIdx]
        }

        if (focusedPane == 1) {
            videoTitle = target.title
            activeStreamUrl = target.streamUrl
            streamId = target.streamId
            isImported = target.isImported
            posterUrl = target.logoUrl
            multiViewBinding?.tvTitle1?.text = videoTitle
            loadLogoInto(posterUrl, multiViewBinding?.ivLogo1)
            if (!activeStreamUrl.isNullOrBlank()) {
                playMedia(activeStreamUrl!!)
            } else if (streamId > 0) {
                resolveStreamUrlAndPlay()
            }
            showMultiViewFeedback("Pane 1: $videoTitle")
        } else {
            videoTitle2 = target.title
            activeStreamUrl2 = target.streamUrl
            streamId2 = target.streamId
            isImported2 = target.isImported
            posterUrl2 = target.logoUrl
            multiViewBinding?.tvTitle2?.text = videoTitle2
            loadLogoInto(posterUrl2, multiViewBinding?.ivLogo2)
            if (!activeStreamUrl2.isNullOrBlank()) {
                playMedia2(activeStreamUrl2!!)
            } else if (streamId2 > 0) {
                resolveStreamUrlAndPlay2()
            }
            showMultiViewFeedback("Pane 2: $videoTitle2")
        }
    }

    private fun loadLogoInto(url: String?, imageView: ImageView?) {
        if (imageView == null) return
        if (!url.isNullOrBlank()) {
            val userAgent = ProviderConfig.load(this).userAgent
            if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
                val glideUrl = GlideUrl(url, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
                Glide.with(this)
                    .load(glideUrl)
                    .placeholder(R.drawable.ic_launcher)
                    .error(R.drawable.ic_launcher)
                    .into(imageView)
            } else {
                Glide.with(this)
                    .load(url)
                    .placeholder(R.drawable.ic_launcher)
                    .error(R.drawable.ic_launcher)
                    .into(imageView)
            }
        } else {
            imageView.setImageResource(R.drawable.ic_launcher)
        }
    }

    private fun showMultiViewFeedback(msg: String) {
        val mv = multiViewBinding ?: return
        mv.tvMultiViewFeedback.text = msg
        mv.tvMultiViewFeedback.visibility = View.VISIBLE
        mv.tvMultiViewFeedback.removeCallbacks(feedbackRunnable)
        feedbackRunnable = Runnable {
            mv.tvMultiViewFeedback.visibility = View.GONE
        }.also {
            mv.tvMultiViewFeedback.postDelayed(it, 2000L)
        }
    }
}
