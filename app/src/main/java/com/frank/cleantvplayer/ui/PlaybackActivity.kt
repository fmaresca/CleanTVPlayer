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
    private var mediaSession: androidx.media3.session.MediaSession? = null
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
    private var mainFeedbackRunnable: Runnable? = null
    private var multiViewFeedbackRunnable: Runnable? = null
    private var multiViewControlsHideRunnable: Runnable? = null
    private var isMultiViewControlsVisible: Boolean = false
    private var lastFocusedTopControlId: Int = View.NO_ID
    private var lastFocusedMultiViewControlId: Int = View.NO_ID
    private var activeOverlayDialogCount: Int = 0
    private var latestStreamLinks: com.frank.cleantvplayer.data.StreamLinksResponse? = null
    private var liveReconnectBufferMs: Long = 3000L
    private var isImported: Boolean = false
    private var customUserAgent: String? = null
    private var customReferrer: String? = null
    private var tmdbId: String? = null
    private var imdbId: String? = null
    private var subtitleFetchJob: Job? = null
    private var customUserAgent2: String? = null
    private var customReferrer2: String? = null
    private var bufferingTimeoutRunnable: Runnable? = null
    private var pendingReconnectRunnable: Runnable? = null
    private var appliedLowVisionMode: Boolean = false

    private fun cancelPendingReconnect() {
        pendingReconnectRunnable?.let {
            if (::binding.isInitialized) binding.root.removeCallbacks(it)
        }
        pendingReconnectRunnable = null
    }
    private var currentSubtitleOffsetMs: Long = 0L

    // F10: Sleep Timer
    private var sleepTimerJob: Job? = null
    private var stopAtEpisodeEnd: Boolean = false

    // F2: Auto-play next episode
    private data class EpisodeSnapshot(
        val streamId: Int,
        val season: Int,
        val episode: Int,
        val generation: Long,
        val baseTitle: String = "",
        val posterUrl: String? = null,
        val tmdbId: String? = null,
        val imdbId: String? = null
    )

    private var nextEpisodeCountdownJob: Job? = null
    private var nearEndSaveJob: Job? = null
    private var endedResolveJob: Job? = null
    private var seriesDetailsPrefetchJob: Job? = null
    private var nextEpisodeTarget: EpisodeDetail? = null
    private var nextEpisodeTransitionInFlight: Boolean = false
    private var nearEndPrefetchTriggered: Boolean = false
    private var error90Latched: Boolean = false
    private var explicitPipRequested: Boolean = false
    private var episodeEndedHandled: Boolean = false
    private var autoplayExplicitlyCancelled: Boolean = false
    private var finaleResolvedForGeneration: Long = -1L
    private var resolveStreamJob: Job? = null
    private var resolveStreamJob2: Job? = null
    private val pane2ZapGeneration = java.util.concurrent.atomic.AtomicLong(0L)

    // F15: Reconnection tracking
    private var reconnectAttempt = 0
    private var lastReplayedUrl: String? = null
    private var consecutiveUrlErrors = 0
    private val epgZapGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val epgBannerGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private var authRefreshAttemptedForCurrentPlayback = false

    // Chromecast integration (Phone mode only)
    private var castListener: com.frank.cleantvplayer.cast.CastManager.CastListener? = null

    private var isUntrustedExternal: Boolean = false

    // F16: Multi-View Split Screen
    private var isMultiView: Boolean = false

    private val subtitleSafPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            lifecycleScope.launch(Dispatchers.IO) {
                val subConfig = try {
                    val subDir = getExternalFilesDir("Subtitles") ?: File(filesDir, "Subtitles")
                    if (!subDir.exists()) subDir.mkdirs()
                    var displayName: String? = null
                    contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                        if (cursor.moveToFirst()) {
                            val idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                            if (idx >= 0) displayName = cursor.getString(idx)
                        }
                    }
                    val mimeType = contentResolver.getType(uri)
                    val isVtt = displayName?.endsWith(".vtt", ignoreCase = true) == true ||
                        mimeType.equals("text/vtt", ignoreCase = true) ||
                        uri.toString().endsWith(".vtt", ignoreCase = true)
                    val ext = if (isVtt) "vtt" else "srt"
                    val label = displayName?.takeIf { it.isNotBlank() } ?: "Local Subtitle"
                    val rawFile = File(subDir, "saf_import_${System.currentTimeMillis()}.$ext")
                    contentResolver.openInputStream(uri)?.use { input ->
                        rawFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    val utf8File = com.frank.cleantvplayer.subtitles.SubtitleEncodingNormalizer.ensureThaiUtf8File(rawFile, subDir)
                    ThaiSubtitleManager.buildSubtitleConfiguration(utf8File, label, "th")
                } catch (_: Exception) {
                    MediaItem.SubtitleConfiguration.Builder(uri)
                        .setMimeType(deriveSubtitleMime(uri.toString()))
                        .setLanguage("th")
                        .setLabel("Local Subtitle")
                        .setSelectionFlags(androidx.media3.common.C.SELECTION_FLAG_DEFAULT)
                        .build()
                }
                withContext(Dispatchers.Main) {
                    applySubtitleConfiguration(subConfig)
                    Toast.makeText(this@PlaybackActivity, "Loaded subtitle file", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    private var focusedPane: Int = 1 // 1 = Left / Top, 2 = Right / Bottom
    private var player2: ExoPlayer? = null
    private var activeStreamUrl2: String? = null
    private var videoTitle2: String = ""
    private var streamId2: Int = -1
    private var mediaId2: String = ""
    private var isImported2: Boolean = false
    private var posterUrl2: String? = null
    private var multiViewBinding: ActivityPlaybackMultiviewBinding? = null
    private var liveChannelsList: List<MultiViewPickerItem> = emptyList()
    private var consecutiveUrlErrors2: Int = 0
    private var mainBufferStats: com.frank.cleantvplayer.util.BufferDiagnosticsTracker.SessionStats? = null
    private var splitBufferStats: com.frank.cleantvplayer.util.BufferDiagnosticsTracker.SessionStats? = null
    private var mainAnalyticsListener: androidx.media3.exoplayer.analytics.AnalyticsListener? = null
    private var splitAnalyticsListener: androidx.media3.exoplayer.analytics.AnalyticsListener? = null
    private var mainBandwidthMeter: androidx.media3.exoplayer.upstream.DefaultBandwidthMeter? = null
    private var splitBandwidthMeter: androidx.media3.exoplayer.upstream.DefaultBandwidthMeter? = null
    private var activePlayerBufferConfig: ClampedBufferConfig? = null
    private var activePlayer2BufferConfig: ClampedBufferConfig? = null
    private val mainBehindLiveGuard = BehindLiveWindowRecoveryGuard()
    private val splitBehindLiveGuard = BehindLiveWindowRecoveryGuard()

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
        const val EXTRA_TMDB_ID = "extra_tmdb_id"
        const val EXTRA_IMDB_ID = "extra_imdb_id"
        const val EXTRA_UNTRUSTED_EXTERNAL = "extra_untrusted_external"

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
        private const val ACTION_PIP_STOP = "com.frank.cleantvplayer.ACTION_PIP_STOP"

        internal fun shouldKeepScreenOn(
            isPlaying1: Boolean,
            playWhenReady1: Boolean,
            state1: Int,
            isPlaying2: Boolean = false,
            playWhenReady2: Boolean = false,
            state2: Int = Player.STATE_IDLE
        ): Boolean {
            val active1 = isPlaying1 || (playWhenReady1 && (state1 == Player.STATE_READY || state1 == Player.STATE_BUFFERING))
            val active2 = isPlaying2 || (playWhenReady2 && (state2 == Player.STATE_READY || state2 == Player.STATE_BUFFERING))
            return active1 || active2
        }

        internal fun formatSleepRemainingLabel(remainingMs: Long): String {
            if (remainingMs <= 0L) return "Sleep"
            val mins = ((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1L)
            return "Sleep (${mins}m)"
        }

        internal fun isHttpAuthStatusCode(code: Int): Boolean = code == 401 || code == 403

        internal fun isHttpAuthFailure(error: Throwable?): Boolean {
            var cur = error
            var depth = 0
            while (cur != null && depth < 8) {
                if (cur is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                    if (isHttpAuthStatusCode(cur.responseCode)) return true
                }
                cur = cur.cause
                depth++
            }
            return false
        }

        data class ClampedBufferConfig(
            val minBufferMs: Int,
            val maxBufferMs: Int,
            val bufferForPlaybackMs: Int,
            val bufferForPlaybackAfterRebufferMs: Int
        )

        fun normalizeServerHintToMs(rawHint: Int, fallbackMs: Int): Int {
            if (rawHint <= 0) return fallbackMs
            return if (rawHint <= 120) rawHint * 1000 else rawHint
        }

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

        fun resolveBufferConfig(
            preset: String,
            streamLinks: com.frank.cleantvplayer.data.StreamLinksResponse?,
            isImported: Boolean
        ): ClampedBufferConfig {
            val isLarge = preset == com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_LARGE
            val presetMin = if (isLarge) 60_000 else 30_000
            val presetMax = if (isLarge) 90_000 else 60_000
            val presetPlayback = 2_500
            val presetAfterRebuffer = 5_000

            if (isImported || streamLinks == null) {
                return clampBufferDurations(presetMin, presetMax, presetPlayback, presetAfterRebuffer)
            }

            // Provider StreamLinksResponse values replace preset when > 0, else fall back to v1.49.17 defaults
            val rawMin = normalizeServerHintToMs(streamLinks.bufferTime, 50_000)
            val rawMax = normalizeServerHintToMs(streamLinks.maxbufferTime, 50_000)
            val rawPlayback = normalizeServerHintToMs(streamLinks.rebufferTime, 2_500)
            val rawAfterRebuffer = normalizeServerHintToMs(streamLinks.reconnectbufferTime, 5_000)
            return clampBufferDurations(rawMin, rawMax, rawPlayback, rawAfterRebuffer)
        }

        fun computeTargetBufferBytes(
            memoryClassMb: Int,
            isLive: Boolean,
            timeshiftEnabled: Boolean,
            isSplitScreen: Boolean = false
        ): Int {
            val safeMemMb = memoryClassMb.coerceAtLeast(64)
            val fractionDivisor = when {
                isSplitScreen -> 16L
                isLive && timeshiftEnabled -> 6L
                else -> 8L
            }
            val minBytes = if (isSplitScreen) 16L * 1024L * 1024L else 24L * 1024L * 1024L
            val maxBytes = if (isSplitScreen) 32L * 1024L * 1024L else 64L * 1024L * 1024L
            return ((safeMemMb.toLong() * 1024L * 1024L) / fractionDivisor)
                .coerceIn(minBytes, maxBytes)
                .toInt()
        }

        fun buildSharedLoadControl(
            config: ClampedBufferConfig,
            timeshiftBackBufferMs: Int = 0
        ): androidx.media3.exoplayer.DefaultLoadControl {
            return androidx.media3.exoplayer.DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    config.minBufferMs,
                    config.maxBufferMs,
                    config.bufferForPlaybackMs,
                    config.bufferForPlaybackAfterRebufferMs
                )
                .apply {
                    if (timeshiftBackBufferMs > 0) {
                        setBackBuffer(timeshiftBackBufferMs, true)
                    } else {
                        setBackBuffer(0, false)
                    }
                }
                .build()
        }

        fun resolveHttpTimeoutsMs(preset: String): Pair<Int, Int> {
            return if (preset == com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_LARGE) {
                15_000 to 30_000
            } else {
                10_000 to 15_000
            }
        }

        fun buildHttpDataSourceFactory(
            userAgent: String,
            requestProperties: Map<String, String>,
            preset: String
        ): androidx.media3.datasource.DefaultHttpDataSource.Factory {
            val (connectTimeoutMs, readTimeoutMs) = resolveHttpTimeoutsMs(preset)
            val factory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
                .setUserAgent(userAgent)
                .setConnectTimeoutMs(connectTimeoutMs)
                .setReadTimeoutMs(readTimeoutMs)
                .setAllowCrossProtocolRedirects(true)
            if (requestProperties.isNotEmpty()) {
                factory.setDefaultRequestProperties(requestProperties)
            }
            return factory
        }

        const val LIVE_TIMESHIFT_BACK_BUFFER_MS = 600_000

        fun computeLiveBackBufferMs(
            isLive: Boolean,
            timeshiftEnabled: Boolean
        ): Int {
            if (!isLive || !timeshiftEnabled) return 0
            return LIVE_TIMESHIFT_BACK_BUFFER_MS
        }

        class BehindLiveWindowRecoveryGuard(
            private val maxRecoveriesInWindow: Int = 3,
            private val windowMs: Long = 30_000L,
            private val sustainedResetMs: Long = 15_000L
        ) {
            private val timestamps = ArrayDeque<Long>()
            private var readySinceMs: Long = -1L

            fun onPlaybackStateChanged(state: Int, nowMs: Long) {
                if (state == Player.STATE_READY) {
                    if (readySinceMs < 0L) readySinceMs = nowMs
                    if (nowMs - readySinceMs >= sustainedResetMs) {
                        timestamps.clear()
                    }
                } else if (state == Player.STATE_BUFFERING || state == Player.STATE_IDLE || state == Player.STATE_ENDED) {
                    readySinceMs = -1L
                }
            }

            fun checkSustainedReset(nowMs: Long) {
                if (readySinceMs >= 0L && nowMs - readySinceMs >= sustainedResetMs) {
                    timestamps.clear()
                }
            }

            fun tryRecordRecovery(nowMs: Long): Boolean {
                checkSustainedReset(nowMs)
                readySinceMs = -1L
                while (timestamps.isNotEmpty() && nowMs - timestamps.first() > windowMs) {
                    timestamps.removeFirst()
                }
                if (timestamps.size >= maxRecoveriesInWindow) {
                    return false
                }
                timestamps.addLast(nowMs)
                return true
            }

            fun recentCount(nowMs: Long): Int {
                while (timestamps.isNotEmpty() && nowMs - timestamps.first() > windowMs) {
                    timestamps.removeFirst()
                }
                return timestamps.size
            }
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        appliedLowVisionMode = com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.isLowVisionModeEnabled(this)
        super.onCreate(savedInstanceState)

        val isTv = com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)
        if (isTv) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR
        }

        binding = ActivityPlaybackBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.frank.cleantvplayer.util.WindowInsetsHelper.applyPlaybackImmersiveInsets(
            this,
            binding.root,
            binding.topControlsScroll,
            binding.layoutNextEpisode
        )

        applyPlaybackIntent(intent)
        startPlaybackFromIntent(intent)
        setupPhoneTouchGestures()
        setupPhoneStopButton(isTv)
        if (!isTv) {
            onBackPressedDispatcher.addCallback(
                this,
                object : androidx.activity.OnBackPressedCallback(true) {
                    override fun handleOnBackPressed() {
                        shutdownPlayback("GESTURE_BACK", goHome = false)
                    }
                }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        transitionToIntent(intent)
    }

    internal fun transitionToIntent(newIntent: Intent) {
        if (isFinishing || isDestroyed) return
        val fromS = seriesSeason
        val fromE = seriesEpisode
        val fromId = streamId
        if (::binding.isInitialized) {
            binding.layoutNextEpisode.visibility = View.GONE
        }
        nextEpisodeTarget = null
        nextEpisodeTransitionInFlight = false
        nearEndPrefetchTriggered = false
        error90Latched = false
        isShuttingDown = false
        setIntent(newIntent)
        releasePlaybackForNewIntent()
        applyPlaybackIntent(newIntent)
        val gen = epgZapGeneration.get()
        if (mediaType.equals("SERIES", ignoreCase = true)) {
        }
        startPlaybackFromIntent(newIntent)
    }

    private fun releasePlaybackForNewIntent() {
        exitMultiView()
        if (::binding.isInitialized) {
            cancelPendingReconnect()
            bufferingTimeoutRunnable?.let { binding.root.removeCallbacks(it) }
            mainFeedbackRunnable?.let { binding.tvSeekFeedback.removeCallbacks(it) }
            binding.layoutNextEpisode.visibility = View.GONE
        }
        multiViewBinding?.let { mv ->
            multiViewFeedbackRunnable?.let { mv.tvMultiViewFeedback.removeCallbacks(it) }
            multiViewControlsHideRunnable?.let { mv.root.removeCallbacks(it) }
        }
        mainFeedbackRunnable = null
        multiViewFeedbackRunnable = null
        multiViewControlsHideRunnable = null
        saveJob?.cancel()
        saveJob = null
        subtitleFetchJob?.cancel()
        subtitleFetchJob = null
        resolveStreamJob?.cancel()
        resolveStreamJob = null
        resolveStreamJob2?.cancel()
        resolveStreamJob2 = null
        nearEndSaveJob?.cancel()
        nearEndSaveJob = null
        endedResolveJob?.cancel()
        endedResolveJob = null
        seriesDetailsPrefetchJob?.cancel()
        seriesDetailsPrefetchJob = null
        epgZapGeneration.incrementAndGet()
        epgBannerGeneration.incrementAndGet()
        pane2ZapGeneration.incrementAndGet()
        episodeEndedHandled = false
        autoplayExplicitlyCancelled = false
        finaleResolvedForGeneration = -1L
        nearEndPrefetchTriggered = false
        error90Latched = false
        nextEpisodeTransitionInFlight = false
        liveChannelRingBuffer.clear()
        consecutiveUrlErrors2 = 0
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        nextEpisodeCountdownJob?.cancel()
        nextEpisodeCountdownJob = null
        player2?.let { p2 ->
            splitAnalyticsListener?.let { p2.removeAnalyticsListener(it) }
            p2.release()
        }
        splitAnalyticsListener = null
        player2 = null
        player?.let { p ->
            mainAnalyticsListener?.let { p.removeAnalyticsListener(it) }
            p.release()
        }
        mainAnalyticsListener = null
        player = null
    }

    private fun applyPlaybackIntent(intent: Intent) {
        latestStreamLinks = null
        liveReconnectBufferMs = 3000L
        reconnectAttempt = 0
        lastReplayedUrl = null
        consecutiveUrlErrors = 0
        currentSubtitleOffsetMs = 0L
        stopAtEpisodeEnd = false
        nextEpisodeTarget = null
        episodeEndedHandled = false

        isUntrustedExternal = intent.getBooleanExtra(EXTRA_UNTRUSTED_EXTERNAL, false)
        val isExternalDeepLink = (intent.action == Intent.ACTION_VIEW &&
            intent.data?.scheme.equals("daotv", ignoreCase = true)) ||
            (callingPackage != null && callingPackage != packageName)
        val rawExtraStreamUrl = if (isExternalDeepLink) null else intent.getStringExtra(EXTRA_STREAM_URL)
        activeStreamUrl = rawExtraStreamUrl?.takeUnless {
            (isExternalDeepLink || isUntrustedExternal) && (it.startsWith("file://", ignoreCase = true) || it.startsWith("/"))
        }
        videoTitle = intent.getStringExtra(EXTRA_TITLE) ?: "Video"
        streamId = if (isUntrustedExternal) -1 else intent.getIntExtra(EXTRA_STREAM_ID, -1)
        isLive = intent.getBooleanExtra(EXTRA_IS_LIVE, false)
        mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE) ?: if (isLive) "LIVE" else "MOVIE"
        posterUrl = intent.getStringExtra(EXTRA_POSTER_URL)
        customUserAgent = if (isUntrustedExternal) null else intent.getStringExtra(EXTRA_USER_AGENT)
        customReferrer = if (isUntrustedExternal) null else intent.getStringExtra(EXTRA_REFERRER)
        tmdbId = intent.getStringExtra(EXTRA_TMDB_ID)
        imdbId = intent.getStringExtra(EXTRA_IMDB_ID)

        var hasSeason = intent.hasExtra(EXTRA_SEASON)
        var hasEpisode = intent.hasExtra(EXTRA_EPISODE)
        var parsedSeason = intent.getIntExtra(EXTRA_SEASON, 1)
        var parsedEpisode = intent.getIntExtra(EXTRA_EPISODE, 1)

        val dataUri = intent.data
        if (dataUri != null && dataUri.scheme == "daotv") {
            dataUri.getQueryParameter("streamId")?.toIntOrNull()?.let { if (it > 0) streamId = it }
            dataUri.getQueryParameter("title")?.let { if (it.isNotBlank()) videoTitle = it }
            dataUri.getQueryParameter("isLive")?.let { isLive = it.toBoolean() }
            dataUri.getQueryParameter("mediaType")?.let { if (it.isNotBlank()) mediaType = it }
            dataUri.getQueryParameter("season")?.toIntOrNull()?.let {
                if (it >= 0) {
                    parsedSeason = it
                    hasSeason = true
                }
            }
            dataUri.getQueryParameter("episode")?.toIntOrNull()?.let {
                if (it >= 0) {
                    parsedEpisode = it
                    hasEpisode = true
                }
            }
        }

        baseSeriesTitle = intent.getStringExtra(EXTRA_BASE_TITLE)?.takeIf { it.isNotBlank() }
            ?: com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.stripEpisodeSuffix(videoTitle)

        val isSeriesMedia = mediaType.equals("SERIES", ignoreCase = true)
        if (hasSeason && hasEpisode &&
            !(isSeriesMedia && com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.isSuspectDefaultS1E1(
                videoTitle, parsedSeason, parsedEpisode
            ))
        ) {
            seriesSeason = parsedSeason
            seriesEpisode = parsedEpisode
            hasKnownEpisodeIdentity = true
        } else {
            val parsedFromTitle = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.parseEpisodeFromTitle(videoTitle)
            if (parsedFromTitle != null && parsedFromTitle.first >= 0 && parsedFromTitle.second >= 0) {
                seriesSeason = parsedFromTitle.first
                seriesEpisode = parsedFromTitle.second
                hasKnownEpisodeIdentity = true
            } else if (hasSeason && hasEpisode) {
                seriesSeason = parsedSeason
                seriesEpisode = parsedEpisode
                hasKnownEpisodeIdentity = true
            } else {
                seriesSeason = parsedSeason
                seriesEpisode = parsedEpisode
                hasKnownEpisodeIdentity = !isSeriesMedia
            }
        }
        if (isSeriesMedia && !hasKnownEpisodeIdentity) {
            activeStreamUrl = null
        }
        isImported = intent.getBooleanExtra(EXTRA_IS_IMPORTED, false) || (streamId <= 0 && isLive)

        mediaId = if (isSeriesMedia && streamId > 0 && hasKnownEpisodeIdentity && seriesSeason >= 0 && seriesEpisode >= 0) {
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                streamId, seriesSeason, seriesEpisode
            )
        } else {
            intent.getStringExtra(EXTRA_MEDIA_ID) ?: run {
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
        }
    }

    private fun isTvOrLowRamDevice(): Boolean {
        val isTv = com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val isLowRam = am?.isLowRamDevice == true
        return isTv || isLowRam
    }

    private fun getDeviceMemoryClassMb(): Int {
        val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        return am?.memoryClass ?: 192
    }

    private fun ensureMainPlayerBuiltWithLatestLinks() {
        val preset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this)
        val desiredConfig = resolveBufferConfig(preset, latestStreamLinks, isImported)
        val existing = player
        if (existing == null) {
            initPlayer()
            return
        }
        val active = activePlayerBufferConfig
        if (active == null || desiredConfig.minBufferMs > active.minBufferMs ||
            desiredConfig.maxBufferMs > active.maxBufferMs ||
            desiredConfig.bufferForPlaybackMs > active.bufferForPlaybackMs ||
            desiredConfig.bufferForPlaybackAfterRebufferMs > active.bufferForPlaybackAfterRebufferMs
        ) {
            val wasPlaying = existing.playWhenReady
            val resumePos = if (!isLive) existing.currentPosition.coerceAtLeast(0L) else 0L
            val currentMedia = existing.currentMediaItem
            existing.let { p ->
                mainAnalyticsListener?.let { p.removeAnalyticsListener(it) }
                p.release()
            }
            mainAnalyticsListener = null
            player = null
            initPlayer()
            val rebuilt = player ?: return
            if (isMultiView) {
                binding.playerView.player = null
                multiViewBinding?.playerView1?.player = rebuilt
                rebuilt.volume = if (focusedPane == 1) 1.0f else 0.0f
            }
            if (currentMedia != null) {
                rebuilt.setMediaItem(currentMedia)
                if (!isLive && resumePos > 0L) rebuilt.seekTo(resumePos)
                rebuilt.playWhenReady = wasPlaying
                rebuilt.prepare()
            }
        }
    }

    private fun startPlaybackFromIntent(intent: Intent) {
        episodeEndedHandled = false
        autoplayExplicitlyCancelled = false
        finaleResolvedForGeneration = -1L
        nearEndPrefetchTriggered = false
        error90Latched = false
        nextEpisodeTransitionInFlight = false
        explicitPipRequested = false
        setupTopControls()

        if (isLive) {
            loadLiveChannelsList()
        } else if (mediaType.equals("SERIES", ignoreCase = true) && streamId > 0) {
            prefetchSeriesDetails(streamId)
        }

        if (activeStreamUrl.isNullOrBlank() && streamId > 0) {
            resolveStreamUrlAndPlay()
        } else if (!activeStreamUrl.isNullOrBlank()) {
            if (isLive && streamId > 0 && !isImported) {
                lifecycleScope.launch {
                    val links = kotlinx.coroutines.withTimeoutOrNull(1500L) {
                        withContext(Dispatchers.IO) {
                            try {
                                val auth = AuthRepository(this@PlaybackActivity)
                                MediaApiClient.getInstance(this@PlaybackActivity).getLiveLinks(streamId, auth.token)
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                    if (isFinishing || isDestroyed) return@launch
                    if (links != null) {
                        latestStreamLinks = links
                        lifecycleScope.launch(Dispatchers.IO) {
                            runCatching {
                                com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this@PlaybackActivity).reconcileServerFavoriteFlag(
                                    streamId = streamId,
                                    type = "LIVE",
                                    title = videoTitle,
                                    isServerFavorite = links.isFavorite,
                                    posterUrl = posterUrl,
                                    streamUrl = activeStreamUrl
                                )
                            }
                        }
                    }
                    ensureMainPlayerBuiltWithLatestLinks()
                    val tunedKey = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.normalizeChannelName(videoTitle)
                    val lastGood = if (tunedKey.isNotBlank()) com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.getLastGood(tunedKey) else null
                    val preferredUrl = if (lastGood != null && !com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.isInCooldown(lastGood.url)) {
                        lastGood.url
                    } else {
                        activeStreamUrl!!
                    }
                    activeStreamUrl = preferredUrl
                    playMedia(preferredUrl)
                }
            } else {
                initPlayer()
                val tunedKey = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.normalizeChannelName(videoTitle)
                val lastGood = if (tunedKey.isNotBlank()) com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.getLastGood(tunedKey) else null
                val preferredUrl = if (lastGood != null && !com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.isInCooldown(lastGood.url)) {
                    lastGood.url
                } else {
                    activeStreamUrl!!
                }
                activeStreamUrl = preferredUrl
                playMedia(preferredUrl)
            }
        } else {
            initPlayer()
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

    private var isShuttingDown: Boolean = false

    private fun setupPhoneStopButton(isTv: Boolean) {
        if (isTv) {
            binding.btnPhoneStop.visibility = View.GONE
            return
        }
        binding.btnPhoneStop.setOnClickListener {
            Toast.makeText(this, "Stream stopped", Toast.LENGTH_SHORT).show()
            shutdownPlayback("STOP_BUTTON", goHome = true)
        }
        // Optional accelerator: long-pressing Play/Pause on Phone also stops & returns to Main Menu.
        binding.playerView.findViewById<View>(androidx.media3.ui.R.id.exo_play_pause)?.setOnLongClickListener {
            Toast.makeText(this, "Stream stopped", Toast.LENGTH_SHORT).show()
            shutdownPlayback("PAUSE_LONG_PRESS", goHome = true)
            true
        }
    }

    private fun shutdownPlayback(reason: String, goHome: Boolean = false) {
        if (isShuttingDown) return
        isShuttingDown = true
        runCatching { saveCurrentPlaybackPosition() }
        resolveStreamJob?.cancel()
        resolveStreamJob = null
        resolveStreamJob2?.cancel()
        resolveStreamJob2 = null
        nearEndSaveJob?.cancel()
        nearEndSaveJob = null
        endedResolveJob?.cancel()
        endedResolveJob = null
        seriesDetailsPrefetchJob?.cancel()
        seriesDetailsPrefetchJob = null
        subtitleFetchJob?.cancel()
        subtitleFetchJob = null
        saveJob?.cancel()
        saveJob = null
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        nextEpisodeCountdownJob?.cancel()
        nextEpisodeCountdownJob = null
        epgZapGeneration.incrementAndGet()
        epgBannerGeneration.incrementAndGet()
        pane2ZapGeneration.incrementAndGet()
        player?.let { p ->
            runCatching {
                p.stop()
                p.clearMediaItems()
            }
        }
        player2?.let { p2 ->
            runCatching {
                p2.stop()
                p2.clearMediaItems()
            }
        }
        if (isPipReceiverRegistered) {
            runCatching { unregisterReceiver(pipActionReceiver) }
            isPipReceiverRegistered = false
        }
        if (goHome && !com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)) {
            val homeIntent = Intent(this, com.frank.cleantvplayer.ui.phone.PhoneHomeActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(homeIntent)
        }
        finish()
    }

    private fun setTopControlsVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        binding.topControlsScroll.visibility = v
        binding.topControlsLayout.visibility = v
        binding.btnPhoneStop.visibility = if (visible && !com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)) {
            View.VISIBLE
        } else {
            View.GONE
        }
    }

    private fun focusLastOrFirstTopControl(): Boolean {
        val saved = if (lastFocusedTopControlId != View.NO_ID) {
            binding.topControlsLayout.findViewById<View>(lastFocusedTopControlId)
        } else null
        if (saved != null && saved.visibility == View.VISIBLE && saved.isFocusable) {
            return saved.requestFocus()
        }
        for (i in 0 until binding.topControlsLayout.childCount) {
            val child = binding.topControlsLayout.getChildAt(i)
            if (child.visibility == View.VISIBLE && child.isFocusable) {
                lastFocusedTopControlId = child.id
                return child.requestFocus()
            }
        }
        return false
    }

    private fun trackOverlayDialog(dialog: AlertDialog, restoreToMultiView: Boolean = isMultiView) {
        activeOverlayDialogCount++
        if (::binding.isInitialized) {
            binding.playerView.controllerShowTimeoutMs = 0
        }
        cancelMultiViewAutoHide()
        dialog.setOnDismissListener {
            activeOverlayDialogCount = (activeOverlayDialogCount - 1).coerceAtLeast(0)
            if (activeOverlayDialogCount == 0 && !isFinishing && !isDestroyed) {
                if (restoreToMultiView && isMultiView) {
                    if (isMultiViewControlsVisible) {
                        scheduleMultiViewAutoHide()
                        focusLastOrFirstMultiViewControl()
                    }
                } else {
                    binding.playerView.controllerShowTimeoutMs = 5000
                    if (binding.playerView.isControllerFullyVisible || binding.topControlsScroll.visibility == View.VISIBLE) {
                        binding.playerView.showController()
                        focusLastOrFirstTopControl()
                    } else {
                        binding.playerView.requestFocus()
                    }
                }
            }
        }
    }

    private fun setupTopControls() {
        setupSubtitleButton()
        setupAspectButton()
        setupChannelsButton()
        setupJumpToLiveButton()
        setupRecordLiveButton()
        setupFavoriteButton()
        setupAddChannelButton()
        setupPipButton()
        setupSkipButtons()
        setupSpeedButton()
        setupAudioButton()
        setupSleepTimerButton()
        setupCastControls()

        binding.playerView.controllerShowTimeoutMs = if (activeOverlayDialogCount > 0) 0 else 5000
        setTopControlsVisible(binding.playerView.isControllerFullyVisible)

        for (i in 0 until binding.topControlsLayout.childCount) {
            val child = binding.topControlsLayout.getChildAt(i)
            val existingListener = child.onFocusChangeListener
            child.onFocusChangeListener = View.OnFocusChangeListener { v, hasFocus ->
                existingListener?.onFocusChange(v, hasFocus)
                if (hasFocus) {
                    if (v.id != View.NO_ID) {
                        lastFocusedTopControlId = v.id
                    }
                    if (activeOverlayDialogCount == 0 && binding.playerView.isControllerFullyVisible) {
                        binding.playerView.showController()
                    }
                }
            }
        }

        binding.playerView.setControllerVisibilityListener(androidx.media3.ui.PlayerView.ControllerVisibilityListener { visibility ->
            val visible = visibility == View.VISIBLE
            setTopControlsVisible(visible)
            if (visible) {
                updateJumpToLiveVisibility()
                updateRecordLiveButtonState()
                updateTopControlsFocusOrder()
            } else if (isFocusInTopControls()) {
                currentFocus?.clearFocus()
                binding.playerView.requestFocus()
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
            when (intent?.action) {
                ACTION_PIP_TOGGLE_PLAY -> {
                    val exo = player ?: return
                    if (exo.isPlaying) {
                        exo.pause()
                    } else {
                        exo.play()
                    }
                    updatePipParams()
                }
                ACTION_PIP_STOP -> {
                    shutdownPlayback("PIP_STOP", goHome = false)
                }
            }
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
        val stopPendingIntent = PendingIntent.getBroadcast(
            this,
            1002,
            Intent(ACTION_PIP_STOP).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopAction = RemoteAction(
            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
            "Stop stream",
            "Stop stream",
            stopPendingIntent
        )
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(aspect)
            .setActions(listOf(action, stopAction))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val leaveAction = com.frank.cleantvplayer.util.FallbackPreferences.getPhoneLeavePlayerAction(this)
            val canAutoEnter = playing &&
                !isMultiView &&
                !com.frank.cleantvplayer.cast.CastManager.isConnected() &&
                !com.frank.cleantvplayer.util.DeviceModeManager.isTv(this) &&
                leaveAction != com.frank.cleantvplayer.util.FallbackPreferences.LEAVE_PLAYER_STOP
            builder.setAutoEnterEnabled(canAutoEnter)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            if (isInPictureInPictureMode || Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                buildPipParams()?.let { runCatching { setPictureInPictureParams(it) } }
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val isTv = com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)
        val inMultiWin = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInMultiWindowMode
        if (!isTv &&
            !isInPictureInPictureMode &&
            !explicitPipRequested &&
            !inMultiWin &&
            activeOverlayDialogCount == 0 &&
            com.frank.cleantvplayer.util.FallbackPreferences.getPhoneLeavePlayerAction(this) ==
            com.frank.cleantvplayer.util.FallbackPreferences.LEAVE_PLAYER_STOP
        ) {
            shutdownPlayback("HOME_LEAVE", goHome = false)
            return
        }
        if (Build.VERSION.SDK_INT in Build.VERSION_CODES.O until Build.VERSION_CODES.S &&
            !isInPictureInPictureMode &&
            !isMultiView &&
            !isTv &&
            !com.frank.cleantvplayer.cast.CastManager.isConnected() &&
            player?.isPlaying == true
        ) {
            enterPipMode()
        }
    }

    private fun enterPipMode() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        explicitPipRequested = true
        binding.playerView.hideController()
        setTopControlsVisible(false)
        val params = buildPipParams()
        if (params == null) {
            explicitPipRequested = false
            setTopControlsVisible(binding.playerView.isControllerFullyVisible)
            return
        }
        try {
            enterPictureInPictureMode(params)
        } catch (e: Exception) {
            explicitPipRequested = false
            Log.w("PlaybackActivity", "Failed to enter PiP: ${e.message}")
            setTopControlsVisible(binding.playerView.isControllerFullyVisible)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            setTopControlsVisible(false)
            binding.playerView.useController = false
            if (!isPipReceiverRegistered) {
                val pipFilter = IntentFilter().apply {
                    addAction(ACTION_PIP_TOGGLE_PLAY)
                    addAction(ACTION_PIP_STOP)
                }
                ContextCompat.registerReceiver(
                    this,
                    pipActionReceiver,
                    pipFilter,
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                isPipReceiverRegistered = true
            }
            updatePipParams()
        } else {
            binding.playerView.useController = true
            setTopControlsVisible(true)
            binding.playerView.showController()
            binding.root.post {
                if (!focusLastOrFirstTopControl()) {
                    binding.playerView.requestFocus()
                }
            }
            if (isPipReceiverRegistered) {
                try {
                    unregisterReceiver(pipActionReceiver)
                } catch (_: Exception) {}
                isPipReceiverRegistered = false
            }
        }
        updateKeepScreenOnState(if (isInPictureInPictureMode) "pip_enter" else "pip_exit")
    }

    private val favoritesChangeListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed && ::binding.isInitialized) {
                setupFavoriteButton()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.isLowVisionModeEnabled(this) != appliedLowVisionMode) {
            recreate()
            return
        }
        com.frank.cleantvplayer.update.AppUpdateChecker.setPlaybackActive(true)
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this).addChangeListener(favoritesChangeListener)
        if (::binding.isInitialized) setupFavoriteButton()
        explicitPipRequested = false
        isShuttingDown = false
        updatePipParams()
        // H1: Home-during-fetch / background return handling
        if (::binding.isInitialized && mediaType.equals("SERIES", ignoreCase = true) && streamId > 0) {
            val countdownActive = nextEpisodeCountdownJob?.isActive == true
            val cardVisible = binding.layoutNextEpisode.visibility == View.VISIBLE
            val finaleResolved = finaleResolvedForGeneration == epgZapGeneration.get()
            if (cardVisible && !countdownActive) {
                if (!autoplayExplicitlyCancelled && binding.tvNextEpisodeCountdown.text?.toString() != "Up Next ready") {
                    binding.tvNextEpisodeCountdown.text = "Up Next ready"
                    binding.btnPlayNextNow.requestFocus()
                }
            } else if (!cardVisible && !countdownActive && episodeEndedHandled &&
                !autoplayExplicitlyCancelled && !finaleResolved &&
                hasKnownEpisodeIdentity && endedResolveJob?.isActive != true
            ) {
                handleEpisodeEnded(forceOfferOnly = true)
            }
        }
        updateKeepScreenOnState("onResume")
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        updateKeepScreenOnState("windowFocus=$hasFocus")
    }

    private fun updateKeepScreenOnState(reason: String, forceOff: Boolean = false) {
        val p1 = player
        val p2 = player2
        val keepOn = if (forceOff) {
            false
        } else {
            shouldKeepScreenOn(
                isPlaying1 = p1?.isPlaying == true,
                playWhenReady1 = p1?.playWhenReady == true,
                state1 = p1?.playbackState ?: Player.STATE_IDLE,
                isPlaying2 = p2?.isPlaying == true,
                playWhenReady2 = p2?.playWhenReady == true,
                state2 = p2?.playbackState ?: Player.STATE_IDLE
            )
        }
        if (keepOn) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        binding.playerView.keepScreenOn = keepOn
        multiViewBinding?.playerView2?.keepScreenOn = keepOn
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
        val providerConfig = com.frank.cleantvplayer.data.ProviderConfig.load(this)
        val scopedHeaders = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.resolvePlaybackHeaders(
            streamUrl = activeStreamUrl,
            configuredHosts = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.extractConfiguredProviderHosts(providerConfig),
            providerUserAgent = providerConfig.userAgent,
            customUserAgent = customUserAgent,
            customReferrer = customReferrer,
            isUntrustedExternal = isUntrustedExternal
        )
        val bufferPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this)
        val httpDataSourceFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(
            com.frank.cleantvplayer.data.MediaApiClient.getInstance(this).streamingOkHttpClient
        )
            .setUserAgent(scopedHeaders.userAgent)
            .apply {
                if (scopedHeaders.requestProperties.isNotEmpty()) {
                    setDefaultRequestProperties(scopedHeaders.requestProperties)
                }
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

        val timeshiftEnabled = com.frank.cleantvplayer.util.FallbackPreferences.isLiveTimeshiftBufferEnabled(this)
        val timeshiftBackBufferMs = computeLiveBackBufferMs(
            isLive = isLive,
            timeshiftEnabled = timeshiftEnabled
        )
        val bufferConfig = resolveBufferConfig(bufferPreset, latestStreamLinks, isImported)
        activePlayerBufferConfig = bufferConfig
        val loadControl = buildSharedLoadControl(bufferConfig, timeshiftBackBufferMs)
        mainBufferStats = com.frank.cleantvplayer.util.BufferDiagnosticsTracker.startSession(
            playerLabel = "main",
            preset = bufferPreset,
            isImported = isImported,
            minBufferMs = bufferConfig.minBufferMs,
            maxBufferMs = bufferConfig.maxBufferMs,
            playbackMs = bufferConfig.bufferForPlaybackMs,
            afterRebufferMs = bufferConfig.bufferForPlaybackAfterRebufferMs,
            liveTargetOffsetMs = null,
            backBufferMs = timeshiftBackBufferMs,
            prioritizeTimeOverSize = false,
            targetBufferBytes = -1,
            rawBufTime = latestStreamLinks?.bufferTime,
            rawMaxBufTime = latestStreamLinks?.maxbufferTime,
            rawRebufTime = latestStreamLinks?.rebufferTime,
            rawReconnectBufTime = latestStreamLinks?.reconnectbufferTime
        )

        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        val tunnelingEnabled = com.frank.cleantvplayer.util.FallbackPreferences.isTunnelingEnabled(this)
        val trackSelector = androidx.media3.exoplayer.trackselection.DefaultTrackSelector(this).apply {
            parameters = buildUponParameters()
                .setMaxVideoSize(maxOf(w, h), minOf(w, h))
                .setTunnelingEnabled(tunnelingEnabled)
                .build()
        }
        val bandwidthMeter = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(this)
        mainBandwidthMeter = bandwidthMeter

        val renderersFactory = createTextOffsetRenderersFactory()
        val mediaAudioAttributes = androidx.media3.common.AudioAttributes.Builder()
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setBandwidthMeter(bandwidthMeter)
            .setAudioAttributes(mediaAudioAttributes, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
            .apply {
                if (com.frank.cleantvplayer.util.DeviceModeManager.isTv(this@PlaybackActivity) &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                ) {
                    setVideoChangeFrameRateStrategy(androidx.media3.common.C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
                }
            }
            .build().apply {
            playWhenReady = true
            runCatching {
                mediaSession?.release()
                mediaSession = androidx.media3.session.MediaSession.Builder(this@PlaybackActivity, this)
                    .setId("daotv_main_${System.nanoTime()}")
                    .build()
            }
            runCatching {
                binding.playerView.subtitleView?.let { sv ->
                    sv.setApplyEmbeddedStyles(true)
                    sv.setApplyEmbeddedFontSizes(true)
                    sv.setUserDefaultStyle()
                    sv.setUserDefaultTextSize()
                }
            }
            val analytics = com.frank.cleantvplayer.util.BufferDiagnosticsTracker.createAnalyticsListener { mainBufferStats }
            mainAnalyticsListener = analytics
            addAnalyticsListener(analytics)
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    updateKeepScreenOnState("onIsPlayingChanged($isPlaying)")
                    updatePipParams()
                    updatePipParams()
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    updateKeepScreenOnState("onPlayWhenReadyChanged($playWhenReady,r=$reason)")
                }

                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                    updatePipParams()
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    mainBehindLiveGuard.onPlaybackStateChanged(
                        playbackState,
                        android.os.SystemClock.elapsedRealtime()
                    )
                    com.frank.cleantvplayer.util.BufferDiagnosticsTracker.onPlaybackState(
                        mainBufferStats, playbackState, player, mainBandwidthMeter
                    )
                    if (playbackState == Player.STATE_BUFFERING) {
                        if (isMultiView) {
                            multiViewBinding?.bufferingOverlay1?.visibility = View.VISIBLE
                        } else {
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
                        }
                    } else {
                        multiViewBinding?.bufferingOverlay1?.visibility = View.GONE
                        bufferingTimeoutRunnable?.let { binding.root.removeCallbacks(it) }
                        binding.layoutBuffering.visibility = View.GONE
                        binding.playerBuffering.visibility = View.GONE
                        binding.tvBufferingWeakConnection.visibility = View.GONE
                    }

                    if (playbackState == Player.STATE_READY) {
                        reconnectAttempt = 0
                        consecutiveUrlErrors = 0
                        if (isLive) {
                            val readyUrl = activeStreamUrl
                            val readyTitle = videoTitle
                            binding.root.postDelayed({
                                if (!isFinishing && !isDestroyed && player?.playbackState == Player.STATE_READY && player?.isPlaying == true) {
                                    val key = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.normalizeChannelName(readyTitle)
                                    if (key.isNotBlank() && !readyUrl.isNullOrBlank()) {
                                        com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.commitLastGood(
                                            applicationContext,
                                            key,
                                            readyUrl
                                        )
                                    }
                                }
                            }, com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.SUSTAINED_PLAY_COMMIT_MS)
                        }
                        authRefreshAttemptedForCurrentPlayback = false
                        lastReplayedUrl = null
                        startPeriodicSave()
                    } else if (playbackState == Player.STATE_ENDED) {
                        saveJob?.cancel()
        subtitleFetchJob?.cancel()
        subtitleFetchJob = null
        stopStreamStatsTicker()
                        if (stopAtEpisodeEnd) {
                            if (com.frank.cleantvplayer.cast.CastManager.isConnected()) {
                                com.frank.cleantvplayer.cast.CastManager.stopRemotePlayback()
                            }
                            player?.pause()
                            finish()
                            return
                        }
                        val isSeries = mediaType.equals("SERIES", ignoreCase = true)
                        if (isSeries && streamId > 0) {
                            if (episodeEndedHandled) {
                                updateKeepScreenOnState("onPlaybackStateChanged(STATE_ENDED_DUP)")
                                return
                            }
                            episodeEndedHandled = true
                        }
                        if (!isLive && mediaId.isNotBlank()) {
                            val exo = player
                            val duration = exo?.duration ?: 0L
                            val type = when {
                                activeStreamUrl?.startsWith("/") == true || activeStreamUrl?.startsWith("file://") == true -> "RECORDING"
                                isSeries -> "SERIES"
                                else -> "MOVIE"
                            }
                            val saveEpisodeIdentity = isSeries && hasKnownEpisodeIdentity
                            val posRepo = PlaybackPositionRepository.getInstance(this@PlaybackActivity)
                            posRepo.markWatched(
                                id = mediaId,
                                title = videoTitle,
                                type = type,
                                durationMs = duration,
                                streamId = streamId,
                                posterUrl = posterUrl,
                                season = if (saveEpisodeIdentity) seriesSeason else null,
                                episode = if (saveEpisodeIdentity) seriesEpisode else null
                            )
                            if (!isSeries) {
                                posRepo.getPosition(mediaId)?.let { pos ->
                                    TvHomeChannelsHelper.updateWatchNext(this@PlaybackActivity, pos)
                                }
                            }
                        }
                        if (isSeries && streamId > 0) {
                            handleEpisodeEnded()
                        }
                    }
                    updateKeepScreenOnState("onPlaybackStateChanged($playbackState)")
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        if (newPosition.positionMs < oldPosition.positionMs) {
                            val dur = player?.duration ?: 0L
                            handleBackwardSeekReset(newPosition.positionMs, dur)
                        } else if (newPosition.positionMs > oldPosition.positionMs) {
                            handleForwardSeekCleanup()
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
                    applyCurrentSubtitleStyle()
                }

                override fun onPlayerError(error: PlaybackException) {
                    val named = com.frank.cleantvplayer.util.DeviceCapabilities
                        .classifyNamedPlaybackError(error.errorCode, error.cause?.message ?: error.message)
                    val fallbackLabel = com.frank.cleantvplayer.playback.PlaybackErrorClassifier.classify(error.errorCode).label
                    com.frank.cleantvplayer.util.DeviceCapabilities.lastErrorClass = named ?: fallbackLabel
                    handlePlayerErrorWithReconnect(error, named)
                }
            })
        }
        val lastRingBuffer = liveChannelRingBuffer
        if (isLive && !activeStreamUrl.isNullOrBlank()) {
            lastRingBuffer.seedIfEmpty(
                com.frank.cleantvplayer.playback.LiveChannelEntry(
                    streamUrl = activeStreamUrl.orEmpty(),
                    title = videoTitle,
                    streamId = streamId,
                    logoUrl = intent.getStringExtra(EXTRA_POSTER_URL),
                    userAgent = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(customUserAgent),
                    httpReferrer = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(customReferrer),
                    isImported = isImported
                )
            )
        }
        applyAbrCapPreference(player)
        applyAccessibilityPlaybackPreferences(player)
        binding.playerView.player = player
        applyCurrentSubtitleStyle()
    }

    private fun applyAccessibilityPlaybackPreferences(exo: ExoPlayer?) {
        val p = exo ?: return
        val descAudio = com.frank.cleantvplayer.util.FallbackPreferences.isDescriptiveAudioEnabled(this)
        p.trackSelectionParameters = com.frank.cleantvplayer.playback.DescriptiveAudioHelper
            .applyPreference(p.trackSelectionParameters, descAudio)
        val savedSpeed = com.frank.cleantvplayer.util.FallbackPreferences.getVodPlaybackSpeed(this)
        p.playbackParameters = com.frank.cleantvplayer.playback.VodPlaybackSpeedPolicy
            .playbackParameters(isLive = isLive, requestedSpeed = savedSpeed)
    }

    internal fun cycleVodPlaybackSpeed() {
        if (isLive) {
            showSeekFeedback("Live TV speed locked at 1.0x")
            return
        }
        val current = com.frank.cleantvplayer.util.FallbackPreferences.getVodPlaybackSpeed(this)
        val next = com.frank.cleantvplayer.playback.VodPlaybackSpeedPolicy.nextSpeedPreset(current)
        com.frank.cleantvplayer.util.FallbackPreferences.setVodPlaybackSpeed(this, next)
        player?.playbackParameters = com.frank.cleantvplayer.playback.VodPlaybackSpeedPolicy
            .playbackParameters(isLive = false, requestedSpeed = next)
        showSeekFeedback("Speed: ${next}x")
    }

    private val liveChannelRingBuffer = com.frank.cleantvplayer.playback.LiveChannelRingBuffer()
    private val backupFeedFailover = com.frank.cleantvplayer.playback.BackupFeedFailover()
    private var transientNetworkRetriesUsed = 0
    private val cmcdSessionId = com.frank.cleantvplayer.playback.CmcdHeaderHelper.newSessionId()

    private fun applyAbrCapPreference(exo: ExoPlayer?) {
        val p = exo ?: return
        val userKey = if (isLive) {
            com.frank.cleantvplayer.util.FallbackPreferences.getAbrCapLive(this)
        } else {
            com.frank.cleantvplayer.util.FallbackPreferences.getAbrCapVod(this)
        }
        val caps = com.frank.cleantvplayer.util.DeviceCapabilities.get(this)
        val isSecondary = (p === player2)
        // Single source of truth for both primary (player1) and secondary (player2) ABR caps.
        val effectiveKey = if (userKey.equals("auto", ignoreCase = true)) {
            caps.defaultAbrCapKey
        } else {
            userKey
        }
        val cap = com.frank.cleantvplayer.playback.AbrQualityCap.fromPrefKey(effectiveKey)
        p.trackSelectionParameters = cap.applyTo(
            params = p.trackSelectionParameters,
            isSecondary = isSecondary,
            tier = caps.tier
        )
    }

    internal fun showAbrCapDialog() {
        val caps = com.frank.cleantvplayer.playback.AbrQualityCap.entries
        val currentKey = if (isLive) {
            com.frank.cleantvplayer.util.FallbackPreferences.getAbrCapLive(this)
        } else {
            com.frank.cleantvplayer.util.FallbackPreferences.getAbrCapVod(this)
        }
        val checkedIdx = caps.indexOfFirst { it.prefKey == currentKey }.coerceAtLeast(0)
        android.app.AlertDialog.Builder(this)
            .setTitle(if (isLive) "Live TV Max Quality (ABR)" else "VOD Max Quality (ABR)")
            .setSingleChoiceItems(caps.map { it.label }.toTypedArray(), checkedIdx) { dlg, which ->
                val picked = caps[which]
                if (isLive) {
                    com.frank.cleantvplayer.util.FallbackPreferences.setAbrCapLive(this, picked.prefKey)
                } else {
                    com.frank.cleantvplayer.util.FallbackPreferences.setAbrCapVod(this, picked.prefKey)
                }
                applyAbrCapPreference(player)
                if (isMultiView) applyAbrCapPreference(player2)
                showSeekFeedback("Quality cap: ${picked.label}")
                dlg.dismiss()
            }
            .setNeutralButton(
                if (player?.trackSelectionParameters?.disabledTrackTypes?.contains(androidx.media3.common.C.TRACK_TYPE_VIDEO) == true) {
                    "Video ON"
                } else {
                    "Audio-Only"
                }
            ) { _, _ ->
                val exo = player ?: return@setNeutralButton
                val currentlyDisabled = exo.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_VIDEO)
                val next = !currentlyDisabled
                exo.trackSelectionParameters = com.frank.cleantvplayer.playback.PlayerExtrasHelper.applyAudioOnly(
                    exo.trackSelectionParameters,
                    next
                )
                showSeekFeedback(if (next) "Audio-Only Mode ON" else "Video restored")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshLiveEpgBanner(targetStreamId: Int, targetTitle: String, favKeyOverride: String = "") {
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        val favKey = favKeyOverride.ifBlank { if (targetStreamId > 0) targetStreamId.toString() else mediaId }
        val starPrefix = if (favKey.isNotBlank() && favRepo.isFavorite("LIVE", favKey)) "★ " else ""
        val bannerGen = epgBannerGeneration.incrementAndGet()
        val quickInfo = com.frank.cleantvplayer.data.StationInfoResolver.resolve(
            com.frank.cleantvplayer.data.Channel(streamId = targetStreamId, name = targetTitle)
        )
        showSeekFeedback(quickInfo.formatBannerLines(targetTitle, starPrefix), 3500L)
        if (targetStreamId > 0 && quickInfo.nowProgram == null && quickInfo.nextProgram == null) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val token = AuthRepository(this@PlaybackActivity).token
                    com.frank.cleantvplayer.data.EpgCategoryHelper.loadGroupedChannels(
                        this@PlaybackActivity,
                        MediaApiClient.getInstance(this@PlaybackActivity),
                        token
                    )
                    if (epgBannerGeneration.get() != bannerGen) return@launch
                    val refreshed = com.frank.cleantvplayer.data.StationInfoResolver.resolve(
                        com.frank.cleantvplayer.data.Channel(streamId = targetStreamId, name = targetTitle)
                    )
                    if (refreshed.nowProgram != null || refreshed.nextProgram != null) {
                        withContext(Dispatchers.Main) {
                            if (epgBannerGeneration.get() == bannerGen) {
                                showSeekFeedback(refreshed.formatBannerLines(targetTitle, starPrefix), 3500L)
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
        }
    }

    internal fun flipToPreviousLiveChannel(): Boolean {
        if (!isLive) return false
        val prev = liveChannelRingBuffer.flipDebounced(android.os.SystemClock.elapsedRealtime(), 250L) ?: return false
        val cleanUa = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(prev.userAgent)
        val cleanRef = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(prev.httpReferrer)
        val newMediaId = if (prev.streamId > 0) {
            prev.streamId.toString()
        } else if (prev.streamUrl.isNotBlank()) {
            com.frank.cleantvplayer.data.ImportedChannel.generateId(prev.streamUrl)
        } else {
            prev.title.replace(Regex("[^a-zA-Z0-9]"), "_")
        }

        if (isMultiView && focusedPane == 2) {
            resolveStreamJob2?.cancel()
            resolveStreamJob2 = null
            pane2ZapGeneration.incrementAndGet()
            activeStreamUrl2 = prev.streamUrl
            videoTitle2 = prev.title
            streamId2 = prev.streamId
            isImported2 = prev.isImported
            posterUrl2 = prev.logoUrl
            customUserAgent2 = cleanUa
            customReferrer2 = cleanRef
            mediaId2 = newMediaId
            consecutiveUrlErrors2 = 0
            multiViewBinding?.tvTitle2?.text = videoTitle2
            loadLogoInto(posterUrl2, multiViewBinding?.ivLogo2)
            if (prev.streamUrl.isNotBlank()) {
                val prevItem2 = androidx.media3.common.MediaItem.fromUri(prev.streamUrl)
                player2?.setMediaSource(buildMediaSourceForHeaders(prev.streamUrl, prevItem2, customUserAgent2, customReferrer2, false))
                player2?.prepare()
                player2?.playWhenReady = true
            } else if (prev.streamId > 0) {
                resolveStreamUrlAndPlay2()
            }
            showMultiViewFeedback("Pane 2 Previous: ${prev.title}")
            return true
        }

        resolveStreamJob?.cancel()
        resolveStreamJob = null
        epgZapGeneration.incrementAndGet()
        activeStreamUrl = prev.streamUrl
        videoTitle = prev.title
        streamId = prev.streamId
        isImported = prev.isImported
        posterUrl = prev.logoUrl
        customUserAgent = cleanUa
        customReferrer = cleanRef
        mediaType = "LIVE"
        mediaId = newMediaId
        transientNetworkRetriesUsed = 0
        consecutiveUrlErrors = 0
        setupFavoriteButton()
        if (isMultiView) {
            multiViewBinding?.tvTitle1?.text = videoTitle
            loadLogoInto(posterUrl, multiViewBinding?.ivLogo1)
        }
        val prevItem = androidx.media3.common.MediaItem.fromUri(prev.streamUrl)
        player?.setMediaSource(buildMediaSourceForHeaders(prev.streamUrl, prevItem, customUserAgent, customReferrer, isUntrustedExternal))
        player?.prepare()
        player?.playWhenReady = true
        refreshLiveEpgBanner(prev.streamId, prev.title, newMediaId)
        return true
    }

    internal fun currentHudTechBadge(): String {
        val exo = player ?: return ""
        val vf = exo.videoFormat
        val af = exo.audioFormat
        val liveOffset = if (isLive) exo.currentLiveOffset.takeIf { it >= 0L } else null
        val capKey = if (isLive) {
            com.frank.cleantvplayer.util.FallbackPreferences.getAbrCapLive(this)
        } else {
            com.frank.cleantvplayer.util.FallbackPreferences.getAbrCapVod(this)
        }
        val capLabel = com.frank.cleantvplayer.playback.AbrQualityCap.fromPrefKey(capKey).label
        return com.frank.cleantvplayer.playback.HudDiagnosticsFormatter.formatBadge(
            liveOffsetMs = liveOffset,
            decoderName = exo.videoDecoderCounters?.let { vf?.codecs },
            width = vf?.width ?: 0,
            height = vf?.height ?: 0,
            bitrateBps = vf?.bitrate ?: 0,
            audioCodec = af?.sampleMimeType?.substringAfter('/'),
            rebufferCount = mainBufferStats?.stallCount ?: 0,
            abrCapLabel = capLabel
        )
    }

    private fun handlePlayerErrorWithReconnect(error: PlaybackException, namedError: String? = null) {
        val effectiveNamed = namedError ?: com.frank.cleantvplayer.util.DeviceCapabilities
            .classifyNamedPlaybackError(error.errorCode, error.cause?.message ?: error.message)
        Log.e(
            "PlaybackActivity",
            "Playback Error: class=${effectiveNamed ?: "generic"} code=${error.errorCode} name=${error.errorCodeName}",
            error
        )
        if (isFinishing || isDestroyed) return

        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
            mainBehindLiveGuard.tryRecordRecovery(android.os.SystemClock.elapsedRealtime())
        ) {
            Log.w("PlaybackActivity", "Main player behind live window (1002); recovering silently")
            com.frank.cleantvplayer.util.BufferDiagnosticsTracker.onBehindLiveWindowRecovery(mainBufferStats)
            player?.let { p ->
                p.seekToDefaultPosition()
                p.prepare()
                p.playWhenReady = true
            }
            return
        }
        com.frank.cleantvplayer.util.BufferDiagnosticsTracker.onPlayerError(mainBufferStats, error)
        val errCategory = com.frank.cleantvplayer.playback.PlaybackErrorClassifier.classify(error.errorCode)
        if (com.frank.cleantvplayer.playback.PlaybackErrorClassifier.shouldRetryOnce(errCategory, transientNetworkRetriesUsed)) {
            transientNetworkRetriesUsed++
            showSeekFeedback("Reconnecting (1/1)...", 1800L)
            player?.prepare()
            player?.playWhenReady = true
            return
        }
        if (isLive) {
            val failedUrl = activeStreamUrl
            if (!failedUrl.isNullOrBlank()) {
                com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.recordRuntimeFailure(failedUrl)
                val alts = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.getAlternatesFor(
                    this,
                    targetTvgId = null,
                    targetName = videoTitle,
                    targetUrl = failedUrl
                ).filter {
                    it.streamUrl != failedUrl &&
                        !com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.isInCooldown(it.streamUrl)
                }
                if (alts.isNotEmpty() && consecutiveUrlErrors < com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.MAX_ALTERNATE_ATTEMPTS_PER_TUNE) {
                    val nextAlt = alts.first()
                    consecutiveUrlErrors++
                    showSeekFeedback("Switching source (${consecutiveUrlErrors + 1}/${alts.size + 1})...", 2000L)
                    activeStreamUrl = nextAlt.streamUrl
                    customUserAgent = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(nextAlt.userAgent) ?: customUserAgent
                    customReferrer = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(nextAlt.httpReferrer) ?: customReferrer
                    val altItem = androidx.media3.common.MediaItem.fromUri(nextAlt.streamUrl)
                    player?.setMediaSource(buildMediaSourceForHeaders(nextAlt.streamUrl, altItem, customUserAgent, customReferrer, isUntrustedExternal))
                    player?.prepare()
                    player?.playWhenReady = true
                    return
                }
            }
        }

        if (isHttpAuthFailure(error) && !authRefreshAttemptedForCurrentPlayback && streamId > 0) {
            authRefreshAttemptedForCurrentPlayback = true
            saveCurrentPlaybackPosition()
            Log.w("PlaybackActivity", "HTTP 401/403 during playback; refreshing auth once and re-resolving stream")
            lifecycleScope.launch(Dispatchers.IO) {
                val authRepo = AuthRepository(this@PlaybackActivity)
                val savedUser = authRepo.getSavedUsername().orEmpty()
                val savedPass = authRepo.getSavedPassword().orEmpty()
                if (authRepo.hasSavedCredentials() && savedUser.isNotBlank() && savedPass.isNotBlank()) {
                    runCatching {
                        MediaApiClient.executeSingleFlightReAuth(
                            failedToken = authRepo.token,
                            currentTokenProvider = { authRepo.token },
                            performLogin = {
                                val res = authRepo.login(savedUser, savedPass)
                                res.token?.takeIf { it.isNotBlank() }
                            },
                            onTokenRefreshed = {
                                MediaApiClient.getInstance(this@PlaybackActivity).resetEpgAuthMemo()
                            }
                        )
                    }
                }
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        resolveStreamUrlAndPlay()
                    }
                }
            }
            return
        }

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

        if (isAggressive && com.frank.cleantvplayer.playback.PlayerExtrasHelper.shouldRetryReconnect(reconnectAttempt)) {
            val backoffMs = com.frank.cleantvplayer.playback.PlayerExtrasHelper.reconnectDelayMs(reconnectAttempt)
            reconnectAttempt++
            val maxAttempts = com.frank.cleantvplayer.playback.PlayerExtrasHelper.MAX_RECONNECT_ATTEMPTS
            binding.layoutBuffering.visibility = View.VISIBLE
            binding.playerBuffering.visibility = View.VISIBLE
            binding.tvBufferingWeakConnection.text = "Reconnecting (attempt $reconnectAttempt/$maxAttempts)..."
            binding.tvBufferingWeakConnection.visibility = View.VISIBLE
            Toast.makeText(this, "Connection interrupted. Reconnecting ($reconnectAttempt/$maxAttempts)...", Toast.LENGTH_SHORT).show()

            cancelPendingReconnect()
            val runnable = Runnable {
                pendingReconnectRunnable = null
                if (!isFinishing && !isDestroyed) {
                    if (consecutiveUrlErrors >= 2 && streamId > 0) {
                        resolveStreamUrlAndPlay()
                    } else if (!activeStreamUrl.isNullOrBlank()) {
                        playMedia(activeStreamUrl!!)
                    } else if (streamId > 0) {
                        resolveStreamUrlAndPlay()
                    }
                }
            }
            pendingReconnectRunnable = runnable
            binding.root.postDelayed(runnable, backoffMs)
            return
        }

        reconnectAttempt = 0
        val reconnectWait = if (liveReconnectBufferMs > 0) liveReconnectBufferMs else 3000L
        if (!isAggressive && isLive && consecutiveUrlErrors < 3) {
            binding.layoutBuffering.visibility = View.VISIBLE
            binding.playerBuffering.visibility = View.VISIBLE
            Toast.makeText(this, "Stream interrupted. Reconnecting in ${reconnectWait / 1000}s...", Toast.LENGTH_SHORT).show()
            cancelPendingReconnect()
            val runnable = Runnable {
                pendingReconnectRunnable = null
                if (!isFinishing && !isDestroyed) {
                    if (consecutiveUrlErrors >= 2 && streamId > 0) {
                        resolveStreamUrlAndPlay()
                    } else if (!activeStreamUrl.isNullOrBlank()) {
                        playMedia(activeStreamUrl!!)
                    } else if (streamId > 0) {
                        resolveStreamUrlAndPlay()
                    }
                }
            }
            pendingReconnectRunnable = runnable
            binding.root.postDelayed(runnable, reconnectWait)
            return
        }

        // M3 + N2: terminal player error handling strictly once per episode generation.
        if (mediaType.equals("SERIES", ignoreCase = true) && streamId > 0 && hasKnownEpisodeIdentity) {
            val pos = player?.currentPosition ?: 0L
            val dur = player?.duration ?: 0L
            if (dur > 0L) {
                val ratio = pos.toDouble() / dur.toDouble()
                if (ratio >= 0.95) {
                    if (episodeEndedHandled) return
                    episodeEndedHandled = true
                    saveCurrentPlaybackPosition()
                    handleEpisodeEnded()
                    return
                } else if (ratio in 0.90..<0.95) {
                    if (episodeEndedHandled || error90Latched) return
                    error90Latched = true
                    saveCurrentPlaybackPosition()
                    handleEpisodeEnded(forceOfferOnly = true)
                    return
                }
            }
        }

        val errorDetail = if (!effectiveNamed.isNullOrBlank()) {
            "$effectiveNamed — ${error.localizedMessage ?: error.errorCodeName}"
        } else {
            error.localizedMessage ?: "Network or codec error"
        }
        AlertDialog.Builder(this)
            .setTitle(if (!effectiveNamed.isNullOrBlank()) "Playback Error ($effectiveNamed)" else "Playback Error")
            .setMessage("Unable to play stream ($errorDetail).")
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
        if (isLive) {
            binding.btnSpeed.visibility = View.GONE
            updateTopControlsFocusOrder()
            return
        }
        binding.btnSpeed.visibility = View.VISIBLE
        binding.btnSpeed.setOnClickListener {
            val speeds = arrayOf("0.5x", "0.75x", "1.0x (Normal)", "1.25x", "1.5x", "1.75x", "2.0x")
            val values = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
            val dlg = AlertDialog.Builder(this)
                .setTitle("Playback Speed")
                .setItems(speeds) { _, which ->
                    val chosenSpeed = values[which]
                    com.frank.cleantvplayer.util.FallbackPreferences.setVodPlaybackSpeed(this, chosenSpeed)
                    player?.playbackParameters = com.frank.cleantvplayer.playback.VodPlaybackSpeedPolicy
                        .playbackParameters(isLive = false, requestedSpeed = chosenSpeed)
                    binding.btnSpeed.text = speeds[which].substringBefore(" ")
                    Toast.makeText(this, "Speed: ${speeds[which]}", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .create()
            trackOverlayDialog(dlg)
            dlg.show()
        }
        updateTopControlsFocusOrder()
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

            val dlg = AlertDialog.Builder(this)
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
                .create()
            trackOverlayDialog(dlg)
            dlg.show()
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
            val dlg = AlertDialog.Builder(this)
                .setTitle("Sleep Timer")
                .setItems(options) { _, which ->
                    sleepTimerJob?.cancel()
                    stopAtEpisodeEnd = false
                    when (which) {
                        0 -> {
                            binding.btnSleep.text = "Sleep"
                            multiViewBinding?.btnSleepMultiView?.text = "Sleep"
                            Toast.makeText(this, "Sleep timer turned off", Toast.LENGTH_SHORT).show()
                        }
                        1 -> startSleepCountdown(15 * 60 * 1000L, "15m")
                        2 -> startSleepCountdown(30 * 60 * 1000L, "30m")
                        3 -> startSleepCountdown(60 * 60 * 1000L, "60m")
                        4 -> startSleepCountdown(90 * 60 * 1000L, "90m")
                        5 -> {
                            stopAtEpisodeEnd = true
                            binding.btnSleep.text = "Sleep (End)"
                            multiViewBinding?.btnSleepMultiView?.text = "Sleep (End)"
                            Toast.makeText(this, "Will stop at end of episode", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton("Cancel", null)
                .create()
            trackOverlayDialog(dlg)
            dlg.show()
        }
    }

    private fun startSleepCountdown(durationMs: Long, label: String) {
        val initialLabel = formatSleepRemainingLabel(durationMs)
        binding.btnSleep.text = initialLabel
        multiViewBinding?.btnSleepMultiView?.text = initialLabel
        Toast.makeText(this, "Sleep timer set for $label", Toast.LENGTH_SHORT).show()
        sleepTimerJob?.cancel()
        sleepTimerJob = lifecycleScope.launch(Dispatchers.Main) {
            val endAtMs = android.os.SystemClock.elapsedRealtime() + durationMs
            while (true) {
                val remainingMs = endAtMs - android.os.SystemClock.elapsedRealtime()
                if (remainingMs <= 0L) break
                val remLabel = formatSleepRemainingLabel(remainingMs)
                binding.btnSleep.text = remLabel
                multiViewBinding?.btnSleepMultiView?.text = remLabel
                delay(remainingMs.coerceAtMost(30_000L))
            }
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this@PlaybackActivity, "Sleep timer expired. Stopping playback.", Toast.LENGTH_SHORT).show()
                if (com.frank.cleantvplayer.cast.CastManager.isConnected()) {
                    com.frank.cleantvplayer.cast.CastManager.stopRemotePlayback()
                }
                player?.run {
                    stop()
                    clearMediaItems()
                }
                player2?.run {
                    stop()
                    clearMediaItems()
                }
                updateKeepScreenOnState("sleepTimerExpired", forceOff = true)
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

        val dlg = AlertDialog.Builder(this)
            .setTitle("Subtitle Appearance")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val subDlg = AlertDialog.Builder(this)
                            .setTitle("Subtitle Size")
                            .setItems(sizes) { _, sIdx ->
                                SubtitleStylePreferences.setSize(this, sizes[sIdx])
                                applyCurrentSubtitleStyle()
                            }.create()
                        trackOverlayDialog(subDlg)
                        subDlg.show()
                    }
                    1 -> {
                        val subDlg = AlertDialog.Builder(this)
                            .setTitle("Subtitle Color")
                            .setItems(colors) { _, cIdx ->
                                SubtitleStylePreferences.setColor(this, colors[cIdx])
                                applyCurrentSubtitleStyle()
                            }.create()
                        trackOverlayDialog(subDlg)
                        subDlg.show()
                    }
                    2 -> {
                        val subDlg = AlertDialog.Builder(this)
                            .setTitle("Subtitle Background")
                            .setItems(bgs) { _, bIdx ->
                                SubtitleStylePreferences.setBackground(this, bgs[bIdx])
                                applyCurrentSubtitleStyle()
                            }.create()
                        trackOverlayDialog(subDlg)
                        subDlg.show()
                    }
                    3 -> {
                        val subDlg = AlertDialog.Builder(this)
                            .setTitle("Subtitle Position")
                            .setItems(positions) { _, pIdx ->
                                SubtitleStylePreferences.setPosition(this, positions[pIdx])
                                applyCurrentSubtitleStyle()
                            }.create()
                        trackOverlayDialog(subDlg)
                        subDlg.show()
                    }
                }
            }
            .setPositiveButton("Done", null)
            .create()
        trackOverlayDialog(dlg)
        dlg.show()
    }

    private fun isThaiSubtitleSelected(): Boolean {
        val groups = player?.currentTracks?.groups ?: return false
        for (group in groups) {
            if (group.type == androidx.media3.common.C.TRACK_TYPE_TEXT) {
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) {
                        val fmt = group.getTrackFormat(i)
                        val lang = fmt.language.orEmpty().lowercase()
                        val label = fmt.label.orEmpty().lowercase()
                        if (lang.startsWith("th") || label.contains("thai") || label.contains("[th")) {
                            return true
                        }
                    }
                }
            }
        }
        return false
    }

    private fun applyStyleToSubtitleView(subView: androidx.media3.ui.SubtitleView?) {
        subView ?: return
        subView.setApplyEmbeddedStyles(false)
        subView.setFractionalTextSize(SubtitleStylePreferences.getFractionalTextSize(this))
        subView.setStyle(SubtitleStylePreferences.getCaptionStyle(this, useThaiFont = isThaiSubtitleSelected()))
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
            init {
                setEnableDecoderFallback(true)
            }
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

    private fun prefetchSeriesDetails(targetStreamId: Int) {
        if (targetStreamId <= 0) return
        seriesDetailsPrefetchJob?.cancel()
        val snapGen = epgZapGeneration.get()
        seriesDetailsPrefetchJob = lifecycleScope.launch(Dispatchers.IO) {
            val authRepo = AuthRepository(this@PlaybackActivity)
            val fetched = com.frank.cleantvplayer.data.SeriesDetailsCache.fetchWithRelogin(
                context = this@PlaybackActivity,
                streamId = targetStreamId,
                initialToken = authRepo.token,
                hasSavedCredentials = authRepo.hasSavedCredentials(),
                login = {
                    val u = authRepo.getSavedUsername().orEmpty()
                    val p = authRepo.getSavedPassword().orEmpty()
                    if (u.isNotBlank() && p.isNotBlank()) authRepo.login(u, p).token.orEmpty() else ""
                },
                fetch = { tok -> MediaApiClient.getInstance(this@PlaybackActivity).getSeriesDetails(targetStreamId, tok) },
                allowStaleFallback = false
            )
            if (fetched != null && fetched.seasons.isNotEmpty()) {
            }
        }
    }

    private fun isSnapshotCurrent(snap: EpisodeSnapshot): Boolean =
        !isFinishing && !isDestroyed &&
            snap.generation == epgZapGeneration.get() &&
            snap.streamId == streamId &&
            snap.season == seriesSeason &&
            snap.episode == seriesEpisode

    private suspend fun loadSeriesDetailsWithCacheAndFallback(targetStreamId: Int): com.frank.cleantvplayer.data.ListSeason? {
        val authRepo = AuthRepository(this)
        return com.frank.cleantvplayer.data.SeriesDetailsCache.fetchWithRelogin(
            context = this,
            streamId = targetStreamId,
            initialToken = authRepo.token,
            hasSavedCredentials = authRepo.hasSavedCredentials(),
            login = {
                val u = authRepo.getSavedUsername().orEmpty()
                val p = authRepo.getSavedPassword().orEmpty()
                if (u.isNotBlank() && p.isNotBlank()) authRepo.login(u, p).token.orEmpty() else ""
            },
            fetch = { tok -> MediaApiClient.getInstance(this).getSeriesDetails(targetStreamId, tok) },
            allowStaleFallback = true
        )
    }

    private fun captureEpisodeSnapshot(): EpisodeSnapshot = EpisodeSnapshot(
        streamId = streamId,
        season = seriesSeason,
        episode = seriesEpisode,
        generation = epgZapGeneration.get(),
        baseTitle = baseSeriesTitle,
        posterUrl = posterUrl,
        tmdbId = tmdbId,
        imdbId = imdbId
    )

    private fun prefetchNextEpisodeNearEnd() {
        if (nearEndPrefetchTriggered || episodeEndedHandled ||
            !mediaType.equals("SERIES", ignoreCase = true) ||
            streamId <= 0 || !hasKnownEpisodeIdentity
        ) return
        nearEndPrefetchTriggered = true
        val snap = captureEpisodeSnapshot()
        nearEndSaveJob?.cancel()
        nearEndSaveJob = lifecycleScope.launch(Dispatchers.IO) {
            val details = loadSeriesDetailsWithCacheAndFallback(snap.streamId) ?: return@launch
            if (!isSnapshotCurrent(snap)) return@launch
            val nextEp = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                .findNextEpisode(details, snap.season, snap.episode)
            if (nextEp == null) {
                finaleResolvedForGeneration = snap.generation
                TvHomeChannelsHelper.removeSeriesWatchNext(this@PlaybackActivity, snap.streamId)
                return@launch
            }
            if (!isSnapshotCurrent(snap)) return@launch
            val nextTitle = "${snap.baseTitle} - S${nextEp.season}E${nextEp.episodeNumber}: ${nextEp.name}"
            val nextPoster = nextEp.cover ?: nextEp.backdrop ?: snap.posterUrl
            val posRepo = PlaybackPositionRepository.getInstance(this@PlaybackActivity)
            posRepo.saveUpNextPosition(
                seriesId = snap.streamId,
                title = nextTitle,
                season = nextEp.season,
                episode = nextEp.episodeNumber,
                posterUrl = nextPoster,
                tmdbId = snap.tmdbId,
                imdbId = snap.imdbId
            )
            val nextMediaId = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                .canonicalEpisodeMediaId(snap.streamId, nextEp.season, nextEp.episodeNumber)
            posRepo.getPosition(nextMediaId)?.let { nextPos ->
                TvHomeChannelsHelper.updateWatchNext(this@PlaybackActivity, nextPos)
            }
            nextEpisodeTarget = nextEp
        }
    }

    private fun handleEpisodeEnded(forceOfferOnly: Boolean = false) {
        if (streamId <= 0 || !hasKnownEpisodeIdentity) return
        val snap = captureEpisodeSnapshot()
        val autoplayEnabled = !forceOfferOnly &&
            com.frank.cleantvplayer.util.AutoplayPreferences.isAutoplayEnabled(this, snap.streamId.toString())

        // N1: keep endedResolveJob separate from nearEndSaveJob so progress/pause save never cancels it.
        nearEndSaveJob?.cancel()
        nearEndSaveJob = null
        endedResolveJob?.cancel()
        endedResolveJob = lifecycleScope.launch(Dispatchers.IO) {
            val details = loadSeriesDetailsWithCacheAndFallback(snap.streamId)
            if (!isSnapshotCurrent(snap)) return@launch
            if (details == null) {
                withContext(Dispatchers.Main) {
                    if (isSnapshotCurrent(snap)) {
                        Toast.makeText(
                            this@PlaybackActivity,
                            "Couldn't load next episode — check connection",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                return@launch
            }
            val nextEp = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                .findNextEpisode(details, snap.season, snap.episode)
            if (nextEp == null) {
                finaleResolvedForGeneration = snap.generation
                TvHomeChannelsHelper.removeSeriesWatchNext(this@PlaybackActivity, snap.streamId)
                return@launch
            }
            if (!isSnapshotCurrent(snap)) return@launch

            val nextTitle = "${snap.baseTitle} - S${nextEp.season}E${nextEp.episodeNumber}: ${nextEp.name}"
            val nextPoster = nextEp.cover ?: nextEp.backdrop ?: snap.posterUrl
            val posRepo = PlaybackPositionRepository.getInstance(this@PlaybackActivity)
            posRepo.saveUpNextPosition(
                seriesId = snap.streamId,
                title = nextTitle,
                season = nextEp.season,
                episode = nextEp.episodeNumber,
                posterUrl = nextPoster,
                tmdbId = snap.tmdbId,
                imdbId = snap.imdbId
            )
            val nextMediaId = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                .canonicalEpisodeMediaId(snap.streamId, nextEp.season, nextEp.episodeNumber)
            posRepo.getPosition(nextMediaId)?.let { nextPos ->
                TvHomeChannelsHelper.updateWatchNext(this@PlaybackActivity, nextPos)
            }

            if (!isSnapshotCurrent(snap)) return@launch
            nextEpisodeTarget = nextEp
            withContext(Dispatchers.Main) {
                if (!isSnapshotCurrent(snap)) {
                    binding.layoutNextEpisode.visibility = View.GONE
                    return@withContext
                }
                showNextEpisodeCountdown(nextEp, snap, startCountdown = autoplayEnabled)
            }
        }
    }

    private fun showNextEpisodeCountdown(
        episode: EpisodeDetail,
        snap: EpisodeSnapshot = captureEpisodeSnapshot(),
        startCountdown: Boolean = true
    ) {
        val isTv = com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)
        binding.layoutNextEpisode.visibility = View.VISIBLE
        binding.tvNextEpisodeTitle.text = "S${episode.season}E${episode.episodeNumber}: ${episode.name.ifBlank { "Episode ${episode.episodeNumber}" }}"
        binding.btnPlayNextNow.isFocusable = true
        binding.btnCancelNext.isFocusable = true
        binding.btnPlayNextNow.setOnClickListener {
            if (isSnapshotCurrent(snap)) {
                playNextEpisode(episode, snap)
            } else {
                binding.layoutNextEpisode.visibility = View.GONE
            }
        }
        binding.btnCancelNext.setOnClickListener {
            autoplayExplicitlyCancelled = true
            nextEpisodeCountdownJob?.cancel()
            nextEpisodeCountdownJob = null
            binding.tvNextEpisodeCountdown.text = "Autoplay cancelled"
            binding.btnPlayNextNow.requestFocus()
        }
        binding.root.post {
            if (binding.layoutNextEpisode.visibility == View.VISIBLE) {
                // M4: default Cancel on TV so accidental DPAD_CENTER doesn't force-skip.
                if (isTv && startCountdown) binding.btnCancelNext.requestFocus()
                else binding.btnPlayNextNow.requestFocus()
            }
        }

        nextEpisodeCountdownJob?.cancel()
        if (!startCountdown) {
            binding.tvNextEpisodeCountdown.text = "Up Next ready"
            return
        }
        nextEpisodeCountdownJob = lifecycleScope.launch(Dispatchers.Main) {
            for (sec in 5 downTo 1) {
                if (!isSnapshotCurrent(snap)) {
                    binding.layoutNextEpisode.visibility = View.GONE
                    return@launch
                }
                binding.tvNextEpisodeCountdown.text = "Next: S${episode.season}E${episode.episodeNumber} starts in ${sec}s"
                delay(1000L)
            }
            if (!isSnapshotCurrent(snap)) {
                binding.layoutNextEpisode.visibility = View.GONE
                return@launch
            }
            playNextEpisode(episode, snap)
        }
    }

    private fun playNextEpisode(
        episode: EpisodeDetail,
        snap: EpisodeSnapshot = captureEpisodeSnapshot()
    ) {
        if (nextEpisodeTransitionInFlight || isFinishing || isDestroyed) return
        nextEpisodeTransitionInFlight = true
        nextEpisodeCountdownJob?.cancel()
        nextEpisodeCountdownJob = null
        nearEndSaveJob?.cancel()
        nearEndSaveJob = null
        endedResolveJob?.cancel()
        endedResolveJob = null
        binding.layoutNextEpisode.visibility = View.GONE
        val epMediaId = if (snap.streamId > 0) {
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                snap.streamId, episode.season, episode.episodeNumber
            )
        } else {
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                mediaId.substringBefore("_s"), episode.season, episode.episodeNumber
            )
        }
        val epTitle = "${snap.baseTitle} - S${episode.season}E${episode.episodeNumber}: ${episode.name}"

        val nextIntent = Intent(this, PlaybackActivity::class.java).apply {
            putExtra(EXTRA_STREAM_ID, snap.streamId)
            putExtra(EXTRA_MEDIA_ID, epMediaId)
            putExtra(EXTRA_TITLE, epTitle)
            putExtra(EXTRA_BASE_TITLE, snap.baseTitle)
            putExtra(EXTRA_IS_LIVE, false)
            putExtra(EXTRA_MEDIA_TYPE, "SERIES")
            putExtra(EXTRA_POSTER_URL, episode.cover ?: episode.backdrop ?: snap.posterUrl)
            putExtra(EXTRA_TMDB_ID, snap.tmdbId)
            putExtra(EXTRA_IMDB_ID, snap.imdbId)
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                this, "SERIES", epTitle, episode.season, episode.episodeNumber
            )
            // Always resolve via getSeriesLinks when streamId > 0; only pass direct URL if streamId <= 0
            if (snap.streamId <= 0) {
                val fallbackUrl = episode.hd ?: episode.sd ?: episode.uhd
                if (!fallbackUrl.isNullOrBlank()) {
                    putExtra(EXTRA_STREAM_URL, fallbackUrl)
                }
            }
        }
        // B1/A1: deterministic in-place transition — NO startActivity(), NO finish().
        transitionToIntent(nextIntent)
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

        val favType = when {
            isLive -> "LIVE"
            isSeries -> "SERIES"
            else -> "MOVIE"
        }
        updateFavUi(favRepo.isFavorite(favType, favKey))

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
                val dlg = AlertDialog.Builder(this)
                    .setTitle("Closed Captions")
                    .setItems(liveOptions) { _, which ->
                        when (which) {
                            0 -> setLiveCcEnabled(player, false)
                            1 -> setLiveCcEnabled(player, true)
                            2 -> showSubtitleOffsetDialog()
                            3 -> showSubtitleStyleDialog()
                        }
                    }
                    .create()
                trackOverlayDialog(dlg)
                dlg.setOnShowListener {
                    dlg.listView?.let { lv ->
                        lv.requestFocus()
                        lv.setSelection(if (ccOn) 1 else 0)
                    }
                }
                dlg.show()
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

            val dlg = AlertDialog.Builder(this)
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
                            val isSeriesMedia = mediaType.equals("SERIES", ignoreCase = true)
                            val providerEnglishUrl = providerSubs.firstOrNull { sub ->
                                val lang = sub.iso_lang.trim().lowercase()
                                val label = sub.display_language.trim().lowercase()
                                lang == "en" || lang == "eng" || lang.startsWith("en-") || label.contains("english")
                            }?.URL?.takeIf { it.isNotBlank() }
                            ThaiSubtitleManager.showImportDialog(
                                this,
                                lifecycleScope,
                                if (isSeriesMedia) baseSeriesTitle else videoTitle,
                                object : ThaiSubtitleManager.SubtitleCallback {
                                    override fun onSubtitleReady(
                                        uri: Uri,
                                        label: String,
                                        language: String,
                                        config: MediaItem.SubtitleConfiguration
                                    ) {
                                        applySubtitleConfiguration(config)
                                    }

                                    override fun onStatusChanged(status: com.frank.cleantvplayer.subtitles.SubtitleStatus) {
                                        showSeekFeedback(status.message)
                                    }
                                },
                                tmdbId = tmdbId,
                                imdbId = imdbId,
                                isSeries = isSeriesMedia,
                                season = if (isSeriesMedia) seriesSeason else null,
                                episode = if (isSeriesMedia) seriesEpisode else null,
                                localMediaPath = activeStreamUrl?.takeIf { it.startsWith("/") || it.startsWith("file://") },
                                fallbackEnglishSubtitleUrl = providerEnglishUrl,
                                onPickDocument = {
                                    subtitleSafPicker.launch(arrayOf("application/x-subrip", "text/vtt", "text/plain", "*/*"))
                                },
                                onJobStarted = { job ->
                                    subtitleFetchJob?.cancel()
                                    subtitleFetchJob = job
                                },
                                onDialogCreated = { subImportDlg ->
                                    trackOverlayDialog(subImportDlg)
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
                .create()
            trackOverlayDialog(dlg)
            dlg.show()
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
        val dlg = AlertDialog.Builder(this)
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
            .create()
        trackOverlayDialog(dlg)
        dlg.show()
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

    private fun handleBackwardSeekReset(targetMs: Long, durationMs: Long) {
        val cancelledCountdown = nextEpisodeCountdownJob?.isActive == true
        if (cancelledCountdown) {
            nextEpisodeCountdownJob?.cancel()
            nextEpisodeCountdownJob = null
        }
        // Always hide Up-Next layout on seek-back (even if stale "Up Next ready" card)
        if (::binding.isInitialized && binding.layoutNextEpisode.visibility == View.VISIBLE) {
            binding.layoutNextEpisode.visibility = View.GONE
        }
        val belowEndThreshold = durationMs > 0L && (targetMs.toDouble() / durationMs.toDouble()) < 0.95
        if (cancelledCountdown || belowEndThreshold) {
            episodeEndedHandled = false
            autoplayExplicitlyCancelled = false
            finaleResolvedForGeneration = -1L
            nearEndPrefetchTriggered = false
            error90Latched = false
        }
    }

    private fun seekBackwardMs(stepMs: Long) {
        val currentExo = player ?: return
        val target = (currentExo.currentPosition - stepMs).coerceAtLeast(0L)
        currentExo.seekTo(target)
        handleBackwardSeekReset(target, currentExo.duration)
        showSeekFeedback("-${stepMs / 1000}s")
    }

    private fun handleForwardSeekCleanup() {
        val countdownActive = nextEpisodeCountdownJob?.isActive == true
        val overlayVisible = ::binding.isInitialized && binding.layoutNextEpisode.visibility == View.VISIBLE
        if (countdownActive || overlayVisible) {
            nextEpisodeCountdownJob?.cancel()
            nextEpisodeCountdownJob = null
            if (::binding.isInitialized) {
                binding.layoutNextEpisode.visibility = View.GONE
            }
            autoplayExplicitlyCancelled = true
        }
    }

    private fun seekForwardMs(stepMs: Long) {
        val currentExo = player ?: return
        handleForwardSeekCleanup()
        val dur = if (currentExo.duration > 0) currentExo.duration else Long.MAX_VALUE
        val target = (currentExo.currentPosition + stepMs).coerceAtMost(dur)
        currentExo.seekTo(target)
        showSeekFeedback("+${stepMs / 1000}s")
    }

    private fun seekBackward10() = seekBackwardMs(10_000L)

    private fun seekForward30() = seekForwardMs(30_000L)

    private fun showSeekFeedback(text: String, durationMs: Long = 1200L) {
        if (!::binding.isInitialized) return
        binding.tvSeekFeedback.text = text
        binding.tvSeekFeedback.visibility = View.VISIBLE
        mainFeedbackRunnable?.let { binding.tvSeekFeedback.removeCallbacks(it) }
        mainFeedbackRunnable = Runnable {
            if (::binding.isInitialized) {
                binding.tvSeekFeedback.visibility = View.GONE
            }
        }.also {
            binding.tvSeekFeedback.postDelayed(it, durationMs)
        }
    }

    private fun isFocusInMultiViewControls(): Boolean {
        val mv = multiViewBinding ?: return false
        val focused = currentFocus ?: return false
        if (focused === mv.btnCcPane1 || focused === mv.btnCcPane2) return true
        var parent: android.view.ViewParent? = focused.parent
        while (parent != null) {
            if (parent === mv.topControlsMultiView) return true
            parent = parent.parent
        }
        return false
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (isMultiView && event.action == KeyEvent.ACTION_DOWN) {
            if (isMultiViewControlsVisible) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> {
                        hideMultiViewControls()
                        return true
                    }
                    KeyEvent.KEYCODE_MENU -> {
                        if (event.repeatCount == 0) {
                            hideMultiViewControls()
                            return true
                        }
                    }
                    KeyEvent.KEYCODE_DPAD_LEFT,
                    KeyEvent.KEYCODE_DPAD_RIGHT,
                    KeyEvent.KEYCODE_DPAD_UP,
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        scheduleMultiViewAutoHide()
                        return super.dispatchKeyEvent(event)
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (event.repeatCount == 0) {
                            if (isFocusInMultiViewControls()) {
                                scheduleMultiViewAutoHide()
                                return super.dispatchKeyEvent(event)
                            } else {
                                hideMultiViewControls()
                                return true
                            }
                        }
                    }
                    KeyEvent.KEYCODE_PROG_YELLOW -> {
                        swapPanes()
                        return true
                    }
                }
            } else {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MENU -> {
                        if (event.repeatCount == 0) {
                            showMultiViewControls(autoFocus = true)
                            return true
                        }
                    }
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
        }
        if (!isMultiView && event.action == KeyEvent.ACTION_DOWN) {
            val controlsVisible = binding.playerView.isControllerFullyVisible ||
                binding.topControlsScroll.visibility == View.VISIBLE ||
                isFocusInTopControls()

            // Step 2: BACK/ESCAPE dismisses overlays before exiting
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) {
                if (binding.layoutNextEpisode.visibility == View.VISIBLE) {
                    if (nextEpisodeCountdownJob?.isActive == true) {
                        // M4: BACK cancels countdown and keeps static Play Next focused
                        autoplayExplicitlyCancelled = true
                        nextEpisodeCountdownJob?.cancel()
                        nextEpisodeCountdownJob = null
                        binding.tvNextEpisodeCountdown.text = "Autoplay cancelled"
                        binding.btnPlayNextNow.requestFocus()
                    } else {
                        binding.layoutNextEpisode.visibility = View.GONE
                        binding.playerView.requestFocus()
                    }
                    return true
                }
                if (controlsVisible) {
                    binding.playerView.hideController()
                    setTopControlsVisible(false)
                    currentFocus?.clearFocus()
                    binding.playerView.requestFocus()
                    return true
                }
            }

            // Step 2: Explicit D-pad show/hide & timer reset
            if (event.keyCode == KeyEvent.KEYCODE_MENU && event.repeatCount == 0) {
                if (controlsVisible) {
                    binding.playerView.hideController()
                    setTopControlsVisible(false)
                    currentFocus?.clearFocus()
                    binding.playerView.requestFocus()
                } else {
                    binding.playerView.showController()
                    setTopControlsVisible(true)
                    binding.root.post { focusLastOrFirstTopControl() }
                }
                return true
            }
            if ((event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) &&
                event.repeatCount == 0
            ) {
                if (binding.layoutNextEpisode.visibility != View.VISIBLE) {
                    if (!controlsVisible) {
                        binding.playerView.showController()
                        setTopControlsVisible(true)
                        binding.root.post { focusLastOrFirstTopControl() }
                        return true
                    } else if (!isFocusInTopControls() && currentFocus === binding.playerView) {
                        binding.playerView.hideController()
                        setTopControlsVisible(false)
                        return true
                    } else if (activeOverlayDialogCount == 0) {
                        binding.playerView.showController()
                    }
                }
            }
            if (controlsVisible && isFocusInTopControls() && activeOverlayDialogCount == 0 &&
                (event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                    event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                    event.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                    event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)
            ) {
                binding.playerView.showController()
            }
        }
        if (!isMultiView && isLive && event.action == KeyEvent.ACTION_DOWN) {
            val controllerVisible = binding.playerView.isControllerFullyVisible || isFocusInTopControls()
            when (event.keyCode) {
                KeyEvent.KEYCODE_CHANNEL_UP -> {
                    zapSingleViewChannel(true)
                    return true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    zapSingleViewChannel(false)
                    return true
                }
                KeyEvent.KEYCODE_GUIDE -> {
                    openQuickChannelSwitcher()
                    return true
                }
                KeyEvent.KEYCODE_LAST_CHANNEL, 186 -> {
                    if (event.repeatCount == 0) {
                        switchToPreviousChannel()
                    }
                    return true
                }
                KeyEvent.KEYCODE_INFO -> {
                    val preset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this)
                    if (isLive) {
                        val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(
                            com.frank.cleantvplayer.data.Channel(streamId = streamId, name = videoTitle)
                        )
                        val starPrefix = if (streamId > 0 && com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this).isFavorite("LIVE", streamId.toString())) "★ " else ""
                        val descLine = info.description.takeIf { it.isNotBlank() }?.take(120)?.let { "\n$it" } ?: ""
                        showSeekFeedback("${info.formatBannerLines(videoTitle, starPrefix)}$descLine\nBuffer: $preset", 4000L)
                    } else {
                        showSeekFeedback("$videoTitle\nBuffer: $preset", 3500L)
                    }
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (!controllerVisible) {
                        player?.let { p ->
                            val newPlayWhenReady = !p.playWhenReady
                            p.playWhenReady = newPlayWhenReady
                            showSeekFeedback(if (newPlayWhenReady) "Playing" else "Paused")
                        }
                        return true
                    }
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    player?.let { p ->
                        p.playWhenReady = true
                        showSeekFeedback("Playing")
                    }
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    player?.let { p ->
                        p.playWhenReady = false
                        showSeekFeedback("Paused")
                    }
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_STOP -> {
                    shutdownPlayback("BACK", goHome = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_PAGE_UP -> {
                    if (isLive) {
                        zapSingleViewChannel(true)
                        return true
                    }
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_PAGE_DOWN -> {
                    if (isLive) {
                        zapSingleViewChannel(false)
                        return true
                    }
                }
                KeyEvent.KEYCODE_CAPTIONS -> {
                    if (event.repeatCount > 0) return true
                    if (!controllerVisible && hasTextTrack(player)) {
                        val enable = !isTextTrackEnabled(player)
                        setLiveCcEnabled(player, enable)
                        updateSubtitleButtonLabel()
                        showSeekFeedback(if (enable) "CC: On" else "CC: Off", 1500L)
                    } else if (binding.btnSubtitles.visibility == View.VISIBLE) {
                        binding.btnSubtitles.performClick()
                    } else {
                        showSeekFeedback("Captions unavailable", 1500L)
                    }
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (!controllerVisible) {
                        openQuickChannelSwitcher()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (!controllerVisible) {
                        zapSingleViewChannel(true)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (!controllerVisible) {
                        zapSingleViewChannel(false)
                        return true
                    }
                }
            }
        }
        if (!isLive && event.action == KeyEvent.ACTION_DOWN) {
            val controllerVisible = binding.playerView.isControllerFullyVisible || isFocusInTopControls()
            val acceleratedFwd = when {
                event.repeatCount >= 8 -> 60_000L
                event.repeatCount >= 4 -> 30_000L
                else -> 30_000L
            }
            val acceleratedBack = when {
                event.repeatCount >= 8 -> 60_000L
                event.repeatCount >= 4 -> 30_000L
                else -> 10_000L
            }
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> {
                    seekForwardMs(acceleratedFwd)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> {
                    seekBackwardMs(acceleratedBack)
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!controllerVisible) {
                        seekForwardMs(acceleratedFwd)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (!controllerVisible) {
                        seekBackwardMs(acceleratedBack)
                        return true
                    }
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (!controllerVisible) {
                        player?.let { p ->
                            val newPlayWhenReady = !p.playWhenReady
                            p.playWhenReady = newPlayWhenReady
                            showSeekFeedback(if (newPlayWhenReady) "Playing" else "Paused")
                        }
                        return true
                    }
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    player?.let { p ->
                        p.playWhenReady = true
                        showSeekFeedback("Playing")
                    }
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    player?.let { p ->
                        p.playWhenReady = false
                        showSeekFeedback("Paused")
                    }
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_STOP -> {
                    shutdownPlayback("BACK", goHome = false)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_PAGE_UP -> {
                    if (isLive) {
                        zapSingleViewChannel(true)
                        return true
                    }
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_PAGE_DOWN -> {
                    if (isLive) {
                        zapSingleViewChannel(false)
                        return true
                    }
                }
                KeyEvent.KEYCODE_CAPTIONS -> {
                    if (event.repeatCount > 0) return true
                    if (!controllerVisible && hasTextTrack(player)) {
                        val enable = !isTextTrackEnabled(player)
                        setLiveCcEnabled(player, enable)
                        updateSubtitleButtonLabel()
                        showSeekFeedback(if (enable) "CC: On" else "CC: Off", 1500L)
                    } else if (binding.btnSubtitles.visibility == View.VISIBLE) {
                        binding.btnSubtitles.performClick()
                    } else {
                        showSeekFeedback("Captions unavailable", 1500L)
                    }
                    return true
                }
                KeyEvent.KEYCODE_INFO -> {
                    val preset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this)
                    if (isLive) {
                        val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(
                            com.frank.cleantvplayer.data.Channel(streamId = streamId, name = videoTitle)
                        )
                        val starPrefix = if (streamId > 0 && com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this).isFavorite("LIVE", streamId.toString())) "★ " else ""
                        val descLine = info.description.takeIf { it.isNotBlank() }?.take(120)?.let { "\n$it" } ?: ""
                        showSeekFeedback("${info.formatBannerLines(videoTitle, starPrefix)}$descLine\nBuffer: $preset", 4000L)
                    } else {
                        showSeekFeedback("$videoTitle\nBuffer: $preset", 3500L)
                    }
                    return true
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
        subtitleFetchJob?.cancel()
        subtitleFetchJob = null
        stopStreamStatsTicker()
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
            if (saveEpisodeIdentity && (current.toDouble() / duration.toDouble()) < 0.10) {
                episodeEndedHandled = false
                nearEndPrefetchTriggered = false
                error90Latched = false
            }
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
            if (saveEpisodeIdentity && !nearEndPrefetchTriggered && !episodeEndedHandled &&
                ((current.toDouble() / duration.toDouble()) >= 0.95 || (duration - current) <= 30_000L)
            ) {
                prefetchNextEpisodeNearEnd()
            }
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

    private fun buildMediaSourceForHeaders(
        streamUrl: String,
        mediaItem: MediaItem,
        customUa: String?,
        customRef: String?,
        untrustedExternal: Boolean
    ): androidx.media3.exoplayer.source.MediaSource {
        val providerConfig = ProviderConfig.load(this)
        val scopedHeaders = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.resolvePlaybackHeaders(
            streamUrl = streamUrl,
            configuredHosts = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.extractConfiguredProviderHosts(providerConfig),
            providerUserAgent = providerConfig.userAgent,
            customUserAgent = customUa,
            customReferrer = customRef,
            isUntrustedExternal = untrustedExternal
        )
        val httpDataSourceFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(
            MediaApiClient.getInstance(this).streamingOkHttpClient
        )
            .setUserAgent(scopedHeaders.userAgent)
            .apply {
                if (scopedHeaders.requestProperties.isNotEmpty()) {
                    setDefaultRequestProperties(scopedHeaders.requestProperties)
                }
            }
        val isCloudDrive = streamUrl.startsWith("${com.frank.cleantvplayer.cloud.CloudDriveDataSource.SCHEME}://", ignoreCase = true)
        val isCloudR2 = streamUrl.startsWith("${com.frank.cleantvplayer.cloud.CloudDriveDataSource.SCHEME_R2}://", ignoreCase = true)
        val dataSourceFactory: androidx.media3.datasource.DataSource.Factory = when {
            isCloudR2 -> com.frank.cleantvplayer.cloud.CloudDriveDataSource.Factory(this, com.frank.cleantvplayer.cloud.CloudflareR2DvrProvider)
            isCloudDrive -> com.frank.cleantvplayer.cloud.CloudDriveDataSource.Factory(this)
            else -> androidx.media3.datasource.DefaultDataSource.Factory(this, httpDataSourceFactory)
        }
        val isAggressive = com.frank.cleantvplayer.util.FallbackPreferences.isAggressiveRetryEnabled(this)
        val maxRetries = if (isAggressive) 6 else 3
        val errorHandlingPolicy = object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(maxRetries) {
            override fun getRetryDelayMsFor(loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                val normalDelay = super.getRetryDelayMsFor(loadErrorInfo)
                return if (normalDelay == androidx.media3.common.C.TIME_UNSET) normalDelay else Math.min(normalDelay, 15000L)
            }
        }
        return androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
            .setDataSourceFactory(dataSourceFactory)
            .setLoadErrorHandlingPolicy(errorHandlingPolicy)
            .createMediaSource(mediaItem)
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
        val savedPosition = if (!isLive && !shouldRestart) {
            val isSeries = mediaType.equals("SERIES", ignoreCase = true)
            if (isSeries && hasKnownEpisodeIdentity && streamId > 0) {
                val candidate = positionRepo.getPositionWithLegacyFallback(
                    canonicalId = mediaId,
                    streamId = streamId,
                    season = seriesSeason,
                    episode = seriesEpisode
                )
                // Tapped episode wins: never let a stale position from a different episode override it.
                candidate?.takeIf {
                    (it.season == null && it.episode == null && it.id == mediaId) ||
                        (it.season == seriesSeason && it.episode == seriesEpisode)
                }
            } else {
                positionRepo.getPosition(mediaId)
            }
        } else null

        val mediaItem = if (isLive) {
            MediaItem.Builder()
                .setUri(mediaUri)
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
        currentExo.setMediaSource(
            buildMediaSourceForHeaders(url, mediaItem, customUserAgent, customReferrer, isUntrustedExternal)
        )
        com.frank.cleantvplayer.util.BufferDiagnosticsTracker.onPrepareStart(mainBufferStats)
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
        resolveStreamJob?.cancel()
        val myGen = epgZapGeneration.incrementAndGet()
        val myStreamId = streamId
        val myMediaType = mediaType
        binding.playerBuffering.visibility = View.VISIBLE
        resolveStreamJob = lifecycleScope.launch(Dispatchers.IO) {
            val apiClient = MediaApiClient.getInstance(this@PlaybackActivity)
            val authRepo = AuthRepository(this@PlaybackActivity)
            var fallbackEpisodeUrl: String? = null
            val streamLinks = if (myMediaType.equals("SERIES", ignoreCase = true)) {
                if (!hasKnownEpisodeIdentity && myStreamId > 0) {
                    val details = com.frank.cleantvplayer.data.SeriesDetailsCache.fetchWithRelogin(
                        context = this@PlaybackActivity,
                        streamId = myStreamId,
                        initialToken = authRepo.token,
                        hasSavedCredentials = authRepo.hasSavedCredentials(),
                        login = {
                            val u = authRepo.getSavedUsername().orEmpty()
                            val p = authRepo.getSavedPassword().orEmpty()
                            if (u.isNotBlank() && p.isNotBlank()) authRepo.login(u, p).token.orEmpty() else ""
                        },
                        fetch = { tok -> apiClient.getSeriesDetails(myStreamId, tok) },
                        allowStaleFallback = true
                    )
                    val posRepo = PlaybackPositionRepository.getInstance(this@PlaybackActivity)
                    val targetEp = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                        .resolveTargetEpisodeForSeries(details, posRepo.getPositionsForSeries(myStreamId))
                    if (targetEp != null) {
                        seriesSeason = targetEp.season
                        seriesEpisode = targetEp.episodeNumber
                        hasKnownEpisodeIdentity = true
                        fallbackEpisodeUrl = targetEp.hd ?: targetEp.sd ?: targetEp.uhd
                        val canonicalId = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                            .canonicalEpisodeMediaId(myStreamId, seriesSeason, seriesEpisode)
                        withContext(Dispatchers.Main) {
                            if (!isFinishing && !isDestroyed && myGen == epgZapGeneration.get()) {
                                mediaId = canonicalId
                                videoTitle = "$baseSeriesTitle - S${seriesSeason}E${seriesEpisode}: ${targetEp.name}"
                            }
                        }
                    }
                }
                if (hasKnownEpisodeIdentity) {
                    apiClient.getSeriesLinks(myStreamId, seriesSeason, seriesEpisode, authRepo.token)
                } else {
                    null
                }
            } else if (myMediaType.equals("LIVE", ignoreCase = true)) {
                apiClient.getLiveLinks(myStreamId, authRepo.token)
            } else {
                apiClient.getMovieLinks(myStreamId, authRepo.token)
            }
            if (myGen != epgZapGeneration.get() || myStreamId != streamId) return@launch
            if (streamLinks != null && myStreamId > 0) {
                com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this@PlaybackActivity).reconcileServerFavoriteFlag(
                    streamId = myStreamId,
                    type = myMediaType,
                    title = if (myMediaType.equals("SERIES", ignoreCase = true)) baseSeriesTitle else videoTitle,
                    isServerFavorite = streamLinks.isFavorite,
                    posterUrl = posterUrl,
                    streamUrl = activeStreamUrl
                )
            }

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed || myGen != epgZapGeneration.get() || myStreamId != streamId) return@withContext
                binding.playerBuffering.visibility = View.GONE
                latestStreamLinks = streamLinks
                if ((streamLinks?.reconnectbufferTime ?: 0) > 0) {
                    liveReconnectBufferMs = streamLinks!!.reconnectbufferTime * 1000L
                }
                val capKey = if (isLive) {
                    com.frank.cleantvplayer.util.FallbackPreferences.getAbrCapLive(this@PlaybackActivity)
                } else {
                    com.frank.cleantvplayer.util.FallbackPreferences.getAbrCapVod(this@PlaybackActivity)
                }
                val orderedCandidates = streamLinks?.let {
                    com.frank.cleantvplayer.playback.AbrQualityCap.fromPrefKey(capKey)
                        .orderedLinks(it.uhdLink, it.hdLink, it.sdLink, it.url)
                } ?: emptyList()
                val link = orderedCandidates.firstOrNull() ?: fallbackEpisodeUrl
                if (!link.isNullOrBlank()) {
                    ensureMainPlayerBuiltWithLatestLinks()
                    playMedia(link)
                } else {
                    Log.w("PlaybackActivity", "No stream URL found in response for $myMediaType id $myStreamId")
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
            if (::binding.isInitialized) {
                bufferingTimeoutRunnable?.let { binding.root.removeCallbacks(it) }
                binding.tvBufferingWeakConnection.visibility = View.GONE
            }
            saveJob?.cancel()
            subtitleFetchJob?.cancel()
            stopStreamStatsTicker()
            subtitleFetchJob = null
            player?.pause()
            player2?.pause()
            updateKeepScreenOnState("onPause", forceOff = true)
        }
    }

    override fun onStop() {
        cancelPendingReconnect()
        super.onStop()
        val inPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode
        saveCurrentPlaybackPosition()
        if (!inPip) {
            // H1: cancel BOTH countdownJob and endedResolveJob when leaving to Home (not in PiP)
            if (nextEpisodeCountdownJob?.isActive == true) {
                nextEpisodeCountdownJob?.cancel()
                nextEpisodeCountdownJob = null
            }
            if (endedResolveJob?.isActive == true) {
                endedResolveJob?.cancel()
                endedResolveJob = null
            }
            com.frank.cleantvplayer.update.AppUpdateChecker.setPlaybackActive(false)
            if (::binding.isInitialized) {
                bufferingTimeoutRunnable?.let { binding.root.removeCallbacks(it) }
                binding.tvBufferingWeakConnection.visibility = View.GONE
            }
            saveJob?.cancel()
        subtitleFetchJob?.cancel()
        subtitleFetchJob = null
        stopStreamStatsTicker()
            player?.pause()
            player2?.pause()
            updateKeepScreenOnState("onStop", forceOff = true)
        }
    }

    override fun onDestroy() {
        runCatching { mediaSession?.release() }
        mediaSession = null
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this).removeChangeListener(favoritesChangeListener)
        updateKeepScreenOnState("onDestroy", forceOff = true)
        super.onDestroy()
        if (isPipReceiverRegistered) {
            try {
                unregisterReceiver(pipActionReceiver)
            } catch (_: Exception) {}
            isPipReceiverRegistered = false
        }
        castListener?.let { com.frank.cleantvplayer.cast.CastManager.removeListener(it) }
        if (::binding.isInitialized) {
            cancelPendingReconnect()
            bufferingTimeoutRunnable?.let { binding.root.removeCallbacks(it) }
            mainFeedbackRunnable?.let { binding.tvSeekFeedback.removeCallbacks(it) }
        }
        multiViewBinding?.let { mv ->
            multiViewFeedbackRunnable?.let { mv.tvMultiViewFeedback.removeCallbacks(it) }
            multiViewControlsHideRunnable?.let { mv.root.removeCallbacks(it) }
        }
        mainFeedbackRunnable = null
        multiViewFeedbackRunnable = null
        multiViewControlsHideRunnable = null
        saveJob?.cancel()
        subtitleFetchJob?.cancel()
        subtitleFetchJob = null
        stopStreamStatsTicker()
        player2?.let { p2 ->
            splitAnalyticsListener?.let { p2.removeAnalyticsListener(it) }
            p2.release()
        }
        splitAnalyticsListener = null
        player2 = null
        player?.let { p ->
            mainAnalyticsListener?.let { p.removeAnalyticsListener(it) }
            p.release()
        }
        mainAnalyticsListener = null
        player = null
    }

    // ==========================================
    // F16: Multi-View (Split Screen) Implementation
    // ==========================================

    private fun loadLiveChannelsList() {
        lifecycleScope.launch(Dispatchers.IO) {
            val rawEntries = mutableListOf<com.frank.cleantvplayer.playback.LiveChannelEntry>()
            val epgMap = HashMap<String, String?>()
            val groupMap = HashMap<String, String?>()
            try {
                val token = AuthRepository(this@PlaybackActivity).token
                if (token.isNotBlank()) {
                    val channels = MediaApiClient.getInstance(this@PlaybackActivity).getLiveChannels(token)
                    for (ch in channels) {
                        rawEntries.add(
                            com.frank.cleantvplayer.playback.LiveChannelEntry(
                                streamUrl = ch.streamUrl.orEmpty(),
                                title = ch.name,
                                streamId = ch.streamId,
                                logoUrl = ch.logoUrl,
                                isImported = false
                            )
                        )
                        epgMap["id:${ch.streamId}"] = ch.programs.firstOrNull()?.title
                    }
                }
            } catch (_: Exception) {}

            try {
                val imported = ImportedChannelRepository.getInstance(this@PlaybackActivity).getChannels()
                for (imp in imported) {
                    val normUrl = imp.streamUrl.trim().lowercase()
                    rawEntries.add(
                        com.frank.cleantvplayer.playback.LiveChannelEntry(
                            streamUrl = imp.streamUrl,
                            title = imp.name,
                            streamId = -1,
                            logoUrl = imp.logoUrl,
                            userAgent = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(imp.userAgent),
                            httpReferrer = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(imp.httpReferrer),
                            isImported = true
                        )
                    )
                    groupMap["url:$normUrl"] = imp.groupTitle.takeIf { !it.isNullOrBlank() } ?: "Imported"
                }
            } catch (_: Exception) {}

            val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(this@PlaybackActivity)
            val hiddenChannelKeys = chanPrefs.getHiddenChannelIds()
            val dedupedRaw = com.frank.cleantvplayer.playback.LiveZapListBuilder.build(
                items = rawEntries,
                hiddenKeys = hiddenChannelKeys,
                dedupe = true
            )
            val deduped = when (chanPrefs.getSortMode()) {
                com.frank.cleantvplayer.data.ChannelSortMode.A_TO_Z ->
                    dedupedRaw.sortedBy { it.title.lowercase() }
                com.frank.cleantvplayer.data.ChannelSortMode.FAVORITES_FIRST -> {
                    val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this@PlaybackActivity)
                    dedupedRaw.sortedWith(
                        compareByDescending<com.frank.cleantvplayer.playback.LiveChannelEntry> {
                            val favKey = if (it.streamId > 0) {
                                it.streamId.toString()
                            } else if (it.streamUrl.isNotBlank()) {
                                com.frank.cleantvplayer.data.ImportedChannel.generateId(it.streamUrl)
                            } else ""
                            favKey.isNotEmpty() && favRepo.isFavorite("LIVE", favKey)
                        }.thenByDescending {
                            val favKey = if (it.streamId > 0) it.streamId.toString()
                            else if (it.streamUrl.isNotBlank()) com.frank.cleantvplayer.data.ImportedChannel.generateId(it.streamUrl) else ""
                            favKey.isNotEmpty() && favRepo.isPinned(favKey)
                        }.thenBy {
                            val favKey = if (it.streamId > 0) it.streamId.toString()
                            else if (it.streamUrl.isNotBlank()) com.frank.cleantvplayer.data.ImportedChannel.generateId(it.streamUrl) else ""
                            if (favKey.isNotEmpty()) favRepo.getSortRank(favKey) else Int.MAX_VALUE
                        }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title.trim() }
                    )
                }
                else -> dedupedRaw
            }
            val list = deduped.map { entry ->
                val normUrl = entry.streamUrl.trim().lowercase()
                MultiViewPickerItem(
                    title = entry.title,
                    streamUrl = entry.streamUrl.takeIf { it.isNotBlank() },
                    streamId = entry.streamId,
                    isImported = entry.isImported,
                    logoUrl = entry.logoUrl,
                    epgNow = if (entry.streamId > 0) epgMap["id:${entry.streamId}"] else groupMap["url:$normUrl"],
                    userAgent = entry.userAgent,
                    httpReferrer = entry.httpReferrer
                )
            }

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

    private fun initPlayer2(
        userAgent2: String? = customUserAgent2,
        referrer2: String? = customReferrer2,
        streamLinks2: com.frank.cleantvplayer.data.StreamLinksResponse? = null
    ) {
        val providerConfig = ProviderConfig.load(this)
        val scopedHeaders = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.resolvePlaybackHeaders(
            streamUrl = activeStreamUrl2,
            configuredHosts = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.extractConfiguredProviderHosts(providerConfig),
            providerUserAgent = providerConfig.userAgent,
            customUserAgent = userAgent2,
            customReferrer = referrer2,
            isUntrustedExternal = false
        )
        val bufferPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this)
        val httpDataSourceFactory = androidx.media3.datasource.okhttp.OkHttpDataSource.Factory(
            com.frank.cleantvplayer.data.MediaApiClient.getInstance(this).streamingOkHttpClient
        )
            .setUserAgent(scopedHeaders.userAgent)
            .apply {
                if (scopedHeaders.requestProperties.isNotEmpty()) {
                    setDefaultRequestProperties(scopedHeaders.requestProperties)
                }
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

        val bufferConfig2 = resolveBufferConfig(bufferPreset, streamLinks2, isImported2)
        activePlayer2BufferConfig = bufferConfig2
        val loadControl = buildSharedLoadControl(bufferConfig2, timeshiftBackBufferMs = 0)
        splitBufferStats = com.frank.cleantvplayer.util.BufferDiagnosticsTracker.startSession(
            playerLabel = "split-screen",
            preset = bufferPreset,
            isImported = isImported2,
            minBufferMs = bufferConfig2.minBufferMs,
            maxBufferMs = bufferConfig2.maxBufferMs,
            playbackMs = bufferConfig2.bufferForPlaybackMs,
            afterRebufferMs = bufferConfig2.bufferForPlaybackAfterRebufferMs,
            liveTargetOffsetMs = null,
            backBufferMs = 0,
            prioritizeTimeOverSize = false,
            targetBufferBytes = -1,
            rawBufTime = streamLinks2?.bufferTime,
            rawMaxBufTime = streamLinks2?.maxbufferTime,
            rawRebufTime = streamLinks2?.rebufferTime,
            rawReconnectBufTime = streamLinks2?.reconnectbufferTime
        )
        val bandwidthMeter = androidx.media3.exoplayer.upstream.DefaultBandwidthMeter.getSingletonInstance(this)
        splitBandwidthMeter = bandwidthMeter

        val mediaAudioAttributes = androidx.media3.common.AudioAttributes.Builder()
            .setUsage(androidx.media3.common.C.USAGE_MEDIA)
            .setContentType(androidx.media3.common.C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        player2 = ExoPlayer.Builder(this, createTextOffsetRenderersFactory())
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setBandwidthMeter(bandwidthMeter)
            .setAudioAttributes(mediaAudioAttributes, false)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(androidx.media3.common.C.WAKE_MODE_NETWORK)
            .build().apply {
                playWhenReady = true
                volume = 0f
                val analytics2 = com.frank.cleantvplayer.util.BufferDiagnosticsTracker.createAnalyticsListener { splitBufferStats }
                splitAnalyticsListener = analytics2
                addAnalyticsListener(analytics2)
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        splitBehindLiveGuard.onPlaybackStateChanged(
                            state,
                            android.os.SystemClock.elapsedRealtime()
                        )
                        com.frank.cleantvplayer.util.BufferDiagnosticsTracker.onPlaybackState(
                            splitBufferStats, state, player2, splitBandwidthMeter
                        )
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
                        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW &&
                            splitBehindLiveGuard.tryRecordRecovery(android.os.SystemClock.elapsedRealtime())
                        ) {
                            Log.w("PlaybackActivity", "Player 2 behind live window (1002); recovering silently")
                            com.frank.cleantvplayer.util.BufferDiagnosticsTracker.onBehindLiveWindowRecovery(splitBufferStats)
                            player2?.let { p2 ->
                                p2.seekToDefaultPosition()
                                p2.prepare()
                                p2.playWhenReady = true
                            }
                            return
                        }
                        com.frank.cleantvplayer.util.BufferDiagnosticsTracker.onPlayerError(splitBufferStats, error)
                        val failedUrl2 = activeStreamUrl2
                        val genSnap2 = pane2ZapGeneration.get()
                        if (!failedUrl2.isNullOrBlank()) {
                            com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.recordRuntimeFailure(failedUrl2)
                            val alts2 = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.getAlternatesFor(
                                this@PlaybackActivity,
                                targetTvgId = null,
                                targetName = videoTitle2,
                                targetUrl = failedUrl2
                            ).filter {
                                it.streamUrl != failedUrl2 &&
                                    !com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.isInCooldown(it.streamUrl)
                            }
                            if (alts2.isNotEmpty() &&
                                consecutiveUrlErrors2 < com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.MAX_ALTERNATE_ATTEMPTS_PER_TUNE
                            ) {
                                val nextAlt2 = alts2.first()
                                consecutiveUrlErrors2++
                                val altUa2 = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(nextAlt2.userAgent) ?: customUserAgent2
                                val altRef2 = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(nextAlt2.httpReferrer) ?: customReferrer2
                                if (pane2ZapGeneration.get() == genSnap2 && isMultiView && !isFinishing && !isDestroyed) {
                                    activeStreamUrl2 = nextAlt2.streamUrl
                                    customUserAgent2 = altUa2
                                    customReferrer2 = altRef2
                                    val altItem2 = androidx.media3.common.MediaItem.fromUri(nextAlt2.streamUrl)
                                    player2?.setMediaSource(buildMediaSourceForHeaders(nextAlt2.streamUrl, altItem2, customUserAgent2, customReferrer2, false))
                                    player2?.prepare()
                                    player2?.playWhenReady = true
                                    return
                                }
                            }
                            binding.root.postDelayed({
                                if (isMultiView && !isFinishing && !isDestroyed &&
                                    pane2ZapGeneration.get() == genSnap2 &&
                                    activeStreamUrl2 == failedUrl2
                                ) {
                                    playMedia2(failedUrl2)
                                }
                            }, 3000L)
                        }
                    }
                })
            }
        applyAbrCapPreference(player2)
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
        if (!com.frank.cleantvplayer.util.DeviceCapabilities.get(this).allowsMultiview) {
            Toast.makeText(
                this,
                "Multi-View is disabled on constrained 1 GB devices to preserve playback stability.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        isMultiView = true
        focusedPane = 1
        videoTitle2 = title2
        activeStreamUrl2 = streamUrl2
        this.streamId2 = streamId2
        this.isImported2 = isImported2
        mediaId2 = if (streamId2 > 0) {
            streamId2.toString()
        } else if (!streamUrl2.isNullOrBlank()) {
            com.frank.cleantvplayer.data.ImportedChannel.generateId(streamUrl2)
        } else {
            title2.replace(Regex("[^a-zA-Z0-9]"), "_")
        }
        posterUrl2 = logoUrl2
        customUserAgent2 = userAgent2
        customReferrer2 = referrer2

        val mv = ActivityPlaybackMultiviewBinding.inflate(layoutInflater)
        multiViewBinding = mv
        setContentView(mv.root)

        // Detach player 1 from single-view playerView and attach to mv.playerView1
        if (player == null) {
            initPlayer()
        }
        binding.playerView.player = null
        mv.playerView1.player = player
        player?.volume = 1.0f

        // Init player 2 and attach to mv.playerView2 (defer if resolving streamId2 links first)
        if (!activeStreamUrl2.isNullOrBlank()) {
            if (player2 == null) {
                initPlayer2(userAgent2, referrer2)
            }
            mv.playerView2.player = player2
            player2?.volume = 0.0f
        }

        // Headers
        mv.tvTitle1.text = videoTitle
        loadLogoInto(posterUrl, mv.ivLogo1)

        mv.tvTitle2.text = videoTitle2
        loadLogoInto(posterUrl2, mv.ivLogo2)

        // Setup touch / click listeners
        mv.layoutPane1.setOnClickListener {
            if (focusedPane != 1) {
                setFocusedPane(1)
                showMultiViewControls(autoFocus = false)
            } else {
                if (isMultiViewControlsVisible) hideMultiViewControls() else showMultiViewControls(autoFocus = false)
            }
        }
        mv.layoutPane2.setOnClickListener {
            if (focusedPane != 2) {
                setFocusedPane(2)
                showMultiViewControls(autoFocus = false)
            } else {
                if (isMultiViewControlsVisible) hideMultiViewControls() else showMultiViewControls(autoFocus = false)
            }
        }
        mv.btnDiagMultiView.setOnClickListener {
            val sb = StringBuilder()
            sb.append("--- Split Screen Multi-View Diagnostics ---\n")
            sb.append("Focused Pane: ").append(focusedPane).append(" (Audio Active)\n\n")
            sb.append("[Pane 1 - ").append(videoTitle).append("]\n")
            sb.append(com.frank.cleantvplayer.util.HlsDiagnosticsHelper.inspectActivePlayer(player, videoTitle))
            sb.append("\n[Pane 2 - ").append(videoTitle2).append("]\n")
            sb.append(com.frank.cleantvplayer.util.HlsDiagnosticsHelper.inspectActivePlayer(player2, videoTitle2))
            val dlg = AlertDialog.Builder(this)
                .setTitle("Multi-View Stream Diagnostics")
                .setMessage(sb.toString())
                .setPositiveButton("OK", null)
                .create()
            trackOverlayDialog(dlg, restoreToMultiView = true)
            dlg.show()
        }
        mv.btnSwapPanes.setOnClickListener { swapPanes() }
        mv.btnExitMultiView.setOnClickListener { exitMultiView() }
        mv.btnSleepMultiView.text = binding.btnSleep.text
        mv.btnSleepMultiView.setOnClickListener { binding.btnSleep.performClick() }

        val mvFocusListener = View.OnFocusChangeListener { v, hasFocus ->
            if (hasFocus) {
                if (v.id != View.NO_ID) {
                    lastFocusedMultiViewControlId = v.id
                }
                if (isMultiViewControlsVisible && activeOverlayDialogCount == 0) {
                    scheduleMultiViewAutoHide()
                }
            }
        }
        for (i in 0 until mv.topControlsMultiView.childCount) {
            mv.topControlsMultiView.getChildAt(i).onFocusChangeListener = mvFocusListener
        }
        mv.btnCcPane1.onFocusChangeListener = mvFocusListener
        mv.btnCcPane2.onFocusChangeListener = mvFocusListener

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
        showMultiViewControls(autoFocus = false)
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
        val mediaItem = MediaItem.Builder()
            .setUri(mediaUri)
            .build()
        multiViewBinding?.btnCcPane2?.visibility = View.GONE
        setLiveCcEnabled(p2, false)
        p2.setMediaSource(
            buildMediaSourceForHeaders(url, mediaItem, customUserAgent2, customReferrer2, false)
        )
        com.frank.cleantvplayer.util.BufferDiagnosticsTracker.onPrepareStart(splitBufferStats)
        p2.prepare()
        p2.play()
    }

    private fun resolveStreamUrlAndPlay2() {
        val sid = streamId2
        if (sid <= 0) return
        resolveStreamJob2?.cancel()
        val myGen = pane2ZapGeneration.incrementAndGet()
        multiViewBinding?.bufferingOverlay2?.visibility = View.VISIBLE
        resolveStreamJob2 = lifecycleScope.launch(Dispatchers.IO) {
            val apiClient = MediaApiClient.getInstance(this@PlaybackActivity)
            val authRepo = AuthRepository(this@PlaybackActivity)
            val streamLinks = apiClient.getLiveLinks(sid, authRepo.token)
            withContext(Dispatchers.Main) {
                if (!isMultiView || isFinishing || isDestroyed || myGen != pane2ZapGeneration.get() || sid != streamId2) return@withContext
                multiViewBinding?.bufferingOverlay2?.visibility = View.GONE
                val capKey = com.frank.cleantvplayer.util.FallbackPreferences.getAbrCapLive(this@PlaybackActivity)
                val link = streamLinks?.let {
                    com.frank.cleantvplayer.playback.AbrQualityCap.fromPrefKey(capKey)
                        .orderedLinks(it.uhdLink, it.hdLink, it.sdLink, it.url)
                        .firstOrNull()
                }
                if (!link.isNullOrBlank()) {
                    val preset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this@PlaybackActivity)
                    val desired2 = resolveBufferConfig(preset, streamLinks, isImported2)
                    val active2 = activePlayer2BufferConfig
                    if (player2 == null || active2 == null ||
                        desired2.minBufferMs > active2.minBufferMs ||
                        desired2.maxBufferMs > active2.maxBufferMs ||
                        desired2.bufferForPlaybackMs > active2.bufferForPlaybackMs ||
                        desired2.bufferForPlaybackAfterRebufferMs > active2.bufferForPlaybackAfterRebufferMs
                    ) {
                        player2?.let { p2 ->
                            splitAnalyticsListener?.let { p2.removeAnalyticsListener(it) }
                            p2.release()
                        }
                        splitAnalyticsListener = null
                        player2 = null
                        initPlayer2(customUserAgent2, customReferrer2, streamLinks)
                        multiViewBinding?.playerView2?.player = player2
                        player2?.volume = if (focusedPane == 2) 1.0f else 0.0f
                    }
                    applyAbrCapPreference(player2)
                    playMedia2(link)
                } else {
                    Toast.makeText(this@PlaybackActivity, "Second stream unavailable", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun cancelMultiViewAutoHide() {
        val mv = multiViewBinding ?: return
        multiViewControlsHideRunnable?.let { mv.root.removeCallbacks(it) }
        multiViewControlsHideRunnable = null
    }

    private fun scheduleMultiViewAutoHide() {
        val mv = multiViewBinding ?: return
        cancelMultiViewAutoHide()
        if (activeOverlayDialogCount > 0) return
        multiViewControlsHideRunnable = Runnable {
            if (isMultiView && activeOverlayDialogCount == 0) {
                hideMultiViewControls()
            }
        }.also {
            mv.root.postDelayed(it, 5000L)
        }
    }

    private fun focusLastOrFirstMultiViewControl(): Boolean {
        val mv = multiViewBinding ?: return false
        val saved = if (lastFocusedMultiViewControlId != View.NO_ID) {
            mv.root.findViewById<View>(lastFocusedMultiViewControlId)
        } else null
        if (saved != null && saved.visibility == View.VISIBLE && saved.isFocusable) {
            return saved.requestFocus()
        }
        for (i in 0 until mv.topControlsMultiView.childCount) {
            val child = mv.topControlsMultiView.getChildAt(i)
            if (child.visibility == View.VISIBLE && child.isFocusable) {
                lastFocusedMultiViewControlId = child.id
                return child.requestFocus()
            }
        }
        return false
    }

    private fun showMultiViewControls(autoFocus: Boolean = false) {
        val mv = multiViewBinding ?: return
        isMultiViewControlsVisible = true
        mv.topControlsMultiView.visibility = View.VISIBLE
        mv.headerOverlay1.visibility = View.VISIBLE
        mv.headerOverlay2.visibility = View.VISIBLE
        mv.borderOverlay1.visibility = if (focusedPane == 1) View.VISIBLE else View.GONE
        mv.borderOverlay2.visibility = if (focusedPane == 2) View.VISIBLE else View.GONE
        mv.btnCcPane1.visibility = if (hasTextTrack(player)) View.VISIBLE else View.GONE
        mv.btnCcPane2.visibility = if (hasTextTrack(player2)) View.VISIBLE else View.GONE
        if (autoFocus) {
            mv.root.post { focusLastOrFirstMultiViewControl() }
        }
        scheduleMultiViewAutoHide()
    }

    private fun hideMultiViewControls() {
        val mv = multiViewBinding ?: return
        cancelMultiViewAutoHide()
        isMultiViewControlsVisible = false
        mv.topControlsMultiView.visibility = View.GONE
        mv.headerOverlay1.visibility = View.GONE
        mv.headerOverlay2.visibility = View.GONE
        mv.borderOverlay1.visibility = View.GONE
        mv.borderOverlay2.visibility = View.GONE
        mv.btnCcPane1.visibility = View.GONE
        mv.btnCcPane2.visibility = View.GONE
        if (isFocusInMultiViewControls()) {
            currentFocus?.clearFocus()
            (if (focusedPane == 1) mv.layoutPane1 else mv.layoutPane2).requestFocus()
        }
    }

    private fun setFocusedPane(pane: Int) {
        focusedPane = pane
        val mv = multiViewBinding ?: return
        if (pane == 1) {
            mv.borderOverlay1.visibility = if (isMultiViewControlsVisible) View.VISIBLE else View.GONE
            mv.borderOverlay2.visibility = View.GONE
            player?.volume = 1.0f
            player2?.volume = 0.0f
            mv.badgeMuted1.visibility = View.GONE
            mv.badgeMuted2.visibility = View.VISIBLE
            showMultiViewFeedback("Focus: $videoTitle (Audio On)")
        } else {
            mv.borderOverlay1.visibility = View.GONE
            mv.borderOverlay2.visibility = if (isMultiViewControlsVisible) View.VISIBLE else View.GONE
            player?.volume = 0.0f
            player2?.volume = 1.0f
            mv.badgeMuted1.visibility = View.VISIBLE
            mv.badgeMuted2.visibility = View.GONE
            showMultiViewFeedback("Focus: $videoTitle2 (Audio On)")
        }
        if (isMultiViewControlsVisible) {
            scheduleMultiViewAutoHide()
        }
    }

    private fun swapPanes() {
        val mv = multiViewBinding ?: return

        resolveStreamJob?.cancel()
        resolveStreamJob = null
        resolveStreamJob2?.cancel()
        resolveStreamJob2 = null
        epgZapGeneration.incrementAndGet()
        pane2ZapGeneration.incrementAndGet()

        val tempTitle = videoTitle
        val tempUrl = activeStreamUrl
        val tempId = streamId
        val tempMediaId = mediaId
        val tempImported = isImported
        val tempPoster = posterUrl
        val tempUa = customUserAgent
        val tempRef = customReferrer

        videoTitle = videoTitle2
        activeStreamUrl = activeStreamUrl2
        streamId = streamId2
        mediaId = mediaId2
        isImported = isImported2
        posterUrl = posterUrl2
        customUserAgent = customUserAgent2
        customReferrer = customReferrer2
        latestStreamLinks = null

        videoTitle2 = tempTitle
        activeStreamUrl2 = tempUrl
        streamId2 = tempId
        mediaId2 = tempMediaId
        isImported2 = tempImported
        posterUrl2 = tempPoster
        customUserAgent2 = tempUa
        customReferrer2 = tempRef

        mv.tvTitle1.text = videoTitle
        loadLogoInto(posterUrl, mv.ivLogo1)

        mv.tvTitle2.text = videoTitle2
        loadLogoInto(posterUrl2, mv.ivLogo2)
        setupFavoriteButton()
        if (!tempUrl.isNullOrBlank() && !activeStreamUrl.isNullOrBlank()) {
            liveChannelRingBuffer.transition(
                oldEntry = com.frank.cleantvplayer.playback.LiveChannelEntry(tempUrl, tempTitle, tempId, tempPoster, tempUa, tempRef, tempImported),
                newEntry = com.frank.cleantvplayer.playback.LiveChannelEntry(activeStreamUrl!!, videoTitle, streamId, posterUrl, customUserAgent, customReferrer, isImported)
            )
        }

        if (!activeStreamUrl.isNullOrBlank()) {
            // M1: cancel any in-flight provider resolve before direct-URL zap so it cannot hijack playback.
            resolveStreamJob?.cancel()
            resolveStreamJob = null
            epgZapGeneration.incrementAndGet()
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

        resolveStreamJob2?.cancel()
        resolveStreamJob2 = null
        pane2ZapGeneration.incrementAndGet()

        player2?.let { p2 ->
            p2.stop()
            splitAnalyticsListener?.let { p2.removeAnalyticsListener(it) }
            p2.release()
        }
        splitAnalyticsListener = null
        player2 = null

        val mv = multiViewBinding
        if (mv != null) {
            multiViewControlsHideRunnable?.let { mv.root.removeCallbacks(it) }
            multiViewFeedbackRunnable?.let { mv.tvMultiViewFeedback.removeCallbacks(it) }
            mv.playerView1.player = null
            mv.playerView2.player = null
        }
        multiViewControlsHideRunnable = null
        multiViewFeedbackRunnable = null
        isMultiViewControlsVisible = false
        multiViewBinding = null

        val wasFocusedPane2 = focusedPane == 2
        if (wasFocusedPane2) {
            videoTitle = videoTitle2
            activeStreamUrl = activeStreamUrl2
            streamId = streamId2
            mediaId = mediaId2
            isImported = isImported2
            posterUrl = posterUrl2
            customUserAgent = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(customUserAgent2)
            customReferrer = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(customReferrer2)
            latestStreamLinks = null
        }
        if (!activeStreamUrl.isNullOrBlank()) {
            liveChannelRingBuffer.record(
                com.frank.cleantvplayer.playback.LiveChannelEntry(
                    streamUrl = activeStreamUrl.orEmpty(),
                    title = videoTitle,
                    streamId = streamId,
                    logoUrl = posterUrl,
                    userAgent = customUserAgent,
                    httpReferrer = customReferrer,
                    isImported = isImported
                )
            )
        }

        setContentView(binding.root)
        binding.playerView.player = player
        player?.volume = 1.0f

        setupTopControls()

        if (wasFocusedPane2 || player == null) {
            if (!activeStreamUrl.isNullOrBlank()) {
                playMedia(activeStreamUrl!!)
            } else if (streamId > 0) {
                resolveStreamUrlAndPlay()
            }
        }

        showSeekFeedback("Single View: $videoTitle")
    }

    private fun changeFocusedChannel(next: Boolean) {
        if (liveChannelsList.isEmpty()) return
        val currentId = if (focusedPane == 1) streamId else streamId2
        val currentUrl = if (focusedPane == 1) activeStreamUrl else activeStreamUrl2
        val otherId = if (focusedPane == 1) streamId2 else streamId
        val otherUrl = if (focusedPane == 1) activeStreamUrl2 else activeStreamUrl

        val curIdx = liveChannelsList.indexOfFirst {
            (currentId > 0 && it.streamId == currentId) || (!currentUrl.isNullOrBlank() && it.streamUrl == currentUrl)
        }

        var newIdx = if (curIdx < 0) {
            if (next) 0 else liveChannelsList.lastIndex
        } else if (next) {
            (curIdx + 1) % liveChannelsList.size
        } else {
            (curIdx - 1 + liveChannelsList.size) % liveChannelsList.size
        }

        var target = liveChannelsList[newIdx]
        if (liveChannelsList.size > 1 &&
            ((otherId > 0 && target.streamId == otherId) || (!otherUrl.isNullOrBlank() && target.streamUrl == otherUrl))
        ) {
            newIdx = if (next) {
                (newIdx + 1) % liveChannelsList.size
            } else {
                (newIdx - 1 + liveChannelsList.size) % liveChannelsList.size
            }
            target = liveChannelsList[newIdx]
        }

        if (focusedPane == 1) {
            resolveStreamJob?.cancel()
            resolveStreamJob = null
            epgZapGeneration.incrementAndGet()
            val old1 = if (!activeStreamUrl.isNullOrBlank()) {
                com.frank.cleantvplayer.playback.LiveChannelEntry(
                    streamUrl = activeStreamUrl!!,
                    title = videoTitle,
                    streamId = streamId,
                    logoUrl = posterUrl,
                    userAgent = customUserAgent,
                    httpReferrer = customReferrer,
                    isImported = isImported
                )
            } else null
            videoTitle = target.title
            activeStreamUrl = target.streamUrl
            streamId = target.streamId
            isImported = target.isImported
            posterUrl = target.logoUrl
            customUserAgent = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(target.userAgent)
            customReferrer = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(target.httpReferrer)
            if (!target.streamUrl.isNullOrBlank()) {
                liveChannelRingBuffer.transition(
                    oldEntry = old1,
                    newEntry = com.frank.cleantvplayer.playback.LiveChannelEntry(
                        streamUrl = target.streamUrl,
                        title = target.title,
                        streamId = target.streamId,
                        logoUrl = target.logoUrl,
                        userAgent = customUserAgent,
                        httpReferrer = customReferrer,
                        isImported = target.isImported
                    )
                )
            }
            mediaId = if (target.streamId > 0) {
                target.streamId.toString()
            } else if (!target.streamUrl.isNullOrBlank()) {
                com.frank.cleantvplayer.data.ImportedChannel.generateId(target.streamUrl)
            } else {
                target.title.replace(Regex("[^a-zA-Z0-9]"), "_")
            }
            mediaType = "LIVE"
            transientNetworkRetriesUsed = 0
            consecutiveUrlErrors = 0
            multiViewBinding?.tvTitle1?.text = videoTitle
            loadLogoInto(posterUrl, multiViewBinding?.ivLogo1)
            setupFavoriteButton()
            if (!activeStreamUrl.isNullOrBlank()) {
                playMedia(activeStreamUrl!!)
            } else if (streamId > 0) {
                resolveStreamUrlAndPlay()
            }
            showMultiViewFeedback("Pane 1: $videoTitle")
        } else {
            resolveStreamJob2?.cancel()
            resolveStreamJob2 = null
            pane2ZapGeneration.incrementAndGet()
            val old2 = if (!activeStreamUrl2.isNullOrBlank()) {
                com.frank.cleantvplayer.playback.LiveChannelEntry(
                    streamUrl = activeStreamUrl2!!,
                    title = videoTitle2,
                    streamId = streamId2,
                    logoUrl = posterUrl2,
                    userAgent = customUserAgent2,
                    httpReferrer = customReferrer2,
                    isImported = isImported2
                )
            } else null
            videoTitle2 = target.title
            activeStreamUrl2 = target.streamUrl
            streamId2 = target.streamId
            isImported2 = target.isImported
            posterUrl2 = target.logoUrl
            customUserAgent2 = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(target.userAgent)
            customReferrer2 = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(target.httpReferrer)
            if (!target.streamUrl.isNullOrBlank()) {
                liveChannelRingBuffer.transition(
                    oldEntry = old2,
                    newEntry = com.frank.cleantvplayer.playback.LiveChannelEntry(
                        streamUrl = target.streamUrl,
                        title = target.title,
                        streamId = target.streamId,
                        logoUrl = target.logoUrl,
                        userAgent = customUserAgent2,
                        httpReferrer = customReferrer2,
                        isImported = target.isImported
                    )
                )
            }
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
                    .override(256, 256)
                    .placeholder(R.drawable.ic_launcher)
                    .error(R.drawable.ic_launcher)
                    .into(imageView)
            } else {
                Glide.with(this)
                    .load(url)
                    .override(256, 256)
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
        multiViewFeedbackRunnable?.let { mv.tvMultiViewFeedback.removeCallbacks(it) }
        multiViewFeedbackRunnable = Runnable {
            mv.tvMultiViewFeedback.visibility = View.GONE
        }.also {
            mv.tvMultiViewFeedback.postDelayed(it, 2000L)
        }
    }

    private var streamStatsHudView: android.widget.TextView? = null
    private var streamStatsJob: kotlinx.coroutines.Job? = null
    private var streamStatsVisible: Boolean = false

    private fun setupAspectButton() {
        val savedMode = com.frank.cleantvplayer.util.FallbackPreferences.getPlayerAspectMode(this)
        applyAspectMode(savedMode, showToast = false)
        // Apply persisted per-channel relative volume offset on tune (VOD stays at 1.0f)
        com.frank.cleantvplayer.util.PlayerUxPreferences.applyChannelVolumeScale(
            this, player, mediaId.ifBlank { videoTitle }, isLive
        )
        // Apply TV overscan padding to HUD controls bar safely (never shrinks video surface)
        com.frank.cleantvplayer.util.PlayerUxPreferences.applyOverscanPadding(
            this, binding.btnAspect.parent as? View
        )
        binding.btnAspect.setOnClickListener {
            val current = com.frank.cleantvplayer.util.FallbackPreferences.getPlayerAspectMode(this)
            val next = (current + 1) % 3
            com.frank.cleantvplayer.util.FallbackPreferences.setPlayerAspectMode(this, next)
            applyAspectMode(next, showToast = true)
        }
        binding.btnAspect.setOnLongClickListener {
            showPlayerToolsDialog()
            true
        }
    }

    private fun showPlayerToolsDialog() {
        val chKey = mediaId.ifBlank { videoTitle }
        val volPct = (com.frank.cleantvplayer.util.PlayerUxPreferences.getChannelVolumeScale(this, chKey) * 100).toInt()
        val statsState = if (streamStatsVisible) "ON" else "OFF"
        val items = mutableListOf(
            "Stream Stats Overlay: $statsState",
            "Channel Volume Offset: $volPct%"
        )
        if (isLive) {
            items.add("Alternate Streams / Other Versions")
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Player Tools")
            .setItems(items.toTypedArray()) { _, which ->
                when (which) {
                    0 -> toggleStreamStatsHud()
                    1 -> showChannelVolumeOffsetDialog(chKey)
                    2 -> showAlternateStreamsPicker()
                }
            }
            .setNegativeButton("Close", null)
            .create()
        trackOverlayDialog(dlg)
        dlg.show()
    }

    private fun toggleStreamStatsHud() {
        streamStatsVisible = !streamStatsVisible
        if (!streamStatsVisible) {
            stopStreamStatsTicker()
            streamStatsHudView?.visibility = View.GONE
            return
        }
        val hud = streamStatsHudView ?: android.widget.TextView(this).apply {
            setBackgroundColor(android.graphics.Color.argb(180, 0, 0, 0))
            setTextColor(android.graphics.Color.WHITE)
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            val pad = (8 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            val lp = android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP or android.view.Gravity.END
            ).apply {
                val m = (16 * resources.displayMetrics.density).toInt()
                topMargin = m * 4
                rightMargin = m
            }
            (binding.root as? android.view.ViewGroup)?.addView(this, lp)
            streamStatsHudView = this
        }
        hud.visibility = View.VISIBLE
        streamStatsJob?.cancel()
        streamStatsJob = lifecycleScope.launch(Dispatchers.Main) {
            while (streamStatsVisible && !isFinishing && !isDestroyed) {
                hud.text = com.frank.cleantvplayer.playback.StreamStatsFormatter.format(player)
                delay(1000L)
            }
        }
    }

    private fun stopStreamStatsTicker() {
        streamStatsJob?.cancel()
        streamStatsJob = null
    }

    private fun showChannelVolumeOffsetDialog(channelKey: String) {
        if (!isLive) {
            Toast.makeText(this, "Per-channel volume offset applies to Live TV only", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = arrayOf("100% (Default)", "85%", "70%", "50%")
        val scales = floatArrayOf(1.0f, 0.85f, 0.70f, 0.50f)
        val cur = com.frank.cleantvplayer.util.PlayerUxPreferences.getChannelVolumeScale(this, channelKey)
        val checked = scales.indices.minByOrNull { kotlin.math.abs(scales[it] - cur) } ?: 0
        val dlg = AlertDialog.Builder(this)
            .setTitle("Channel Volume Offset")
            .setSingleChoiceItems(labels, checked) { d, which ->
                val picked = scales[which]
                com.frank.cleantvplayer.util.PlayerUxPreferences.setChannelVolumeScale(this, channelKey, picked)
                com.frank.cleantvplayer.util.PlayerUxPreferences.applyChannelVolumeScale(this, player, channelKey, isLive)
                showSeekFeedback("Volume offset: ${labels[which]}")
                d.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .create()
        trackOverlayDialog(dlg)
        dlg.show()
    }

    private fun showAlternateStreamsPicker() {
        val curUrl = activeStreamUrl.orEmpty()
        val alts = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.getAlternatesFor(
            context = this,
            targetTvgId = mediaId.takeIf { it.isNotBlank() },
            targetName = videoTitle,
            targetUrl = curUrl
        )
        val options = mutableListOf<Pair<String, String>>()
        if (curUrl.isNotBlank()) {
            options.add("Current: $videoTitle" to curUrl)
        }
        alts.filter { it.streamUrl != curUrl }.forEach { alt ->
            options.add("Alt: ${alt.name} (${alt.groupTitle})" to alt.streamUrl)
        }
        if (options.isEmpty()) {
            Toast.makeText(this, "No alternate streams found", Toast.LENGTH_SHORT).show()
            return
        }
        val dlg = AlertDialog.Builder(this)
            .setTitle("Alternate Streams / Versions")
            .setItems(options.map { it.first }.toTypedArray()) { _, idx ->
                val targetUrl = options[idx].second
                if (targetUrl != curUrl && targetUrl.isNotBlank()) {
                    activeStreamUrl = targetUrl
                    player?.setMediaItem(androidx.media3.common.MediaItem.fromUri(targetUrl))
                    player?.prepare()
                    player?.play()
                    showSeekFeedback("Switched: ${options[idx].first}")
                }
            }
            .setNegativeButton("Cancel", null)
            .create()
        trackOverlayDialog(dlg)
        dlg.show()
    }

    private fun applyAspectMode(mode: Int, showToast: Boolean) {
        val (resizeMode, label) = when (mode) {
            1 -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL to "Aspect: Fill"
            2 -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Aspect: Zoom"
            else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT to "Aspect: Fit"
        }
        binding.playerView.resizeMode = resizeMode
        binding.btnAspect.text = label
        if (showToast) {
            showSeekFeedback(label)
        }
    }

    private fun setupJumpToLiveButton() {
        binding.btnJumpToLive.setOnClickListener {
            val exo = player ?: return@setOnClickListener
            exo.seekToDefaultPosition()
            exo.play()
            binding.btnJumpToLive.visibility = View.GONE
            showSeekFeedback("● LIVE")
        }
        updateJumpToLiveVisibility()
    }

    private fun updateJumpToLiveVisibility() {
        val exo = player
        val behindLive = isLive && !isMultiView && exo != null &&
            exo.isCurrentWindowLive &&
            exo.duration > 0L &&
            (exo.duration - exo.currentPosition) > 15_000L
        binding.btnJumpToLive.visibility = if (behindLive) View.VISIBLE else View.GONE
    }

    private fun setupChannelsButton() {
        if (isLive && !isMultiView) {
            binding.btnChannels.visibility = View.VISIBLE
            binding.btnChannels.setOnClickListener { openQuickChannelSwitcher() }
        } else {
            binding.btnChannels.visibility = View.GONE
        }
    }

    private fun openQuickChannelSwitcher() {
        if (liveChannelsList.isEmpty()) {
            Toast.makeText(this, "Loading channels...", Toast.LENGTH_SHORT).show()
            loadLiveChannelsList()
            return
        }
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        val favChannels = favRepo.getFavoriteLiveChannels()
        val favIds = favChannels.map { it.streamId }.filter { it > 0 }.toSet()
        val favUrls = favChannels.mapNotNull { it.streamUrl?.trim()?.takeIf { u -> u.isNotEmpty() } }.toSet()
        val favGeneratedIds = favChannels.mapNotNull { ch ->
            ch.streamUrl?.takeIf { it.isNotBlank() }?.let { com.frank.cleantvplayer.data.ImportedChannel.generateId(it) }
        }.toSet()
        var favoritesOnly = false
        var filterQuery = ""

        fun isFavoriteItem(ch: MultiViewPickerItem): Boolean {
            if (ch.streamId > 0 && ch.streamId in favIds) return true
            val url = ch.streamUrl?.trim()
            if (!url.isNullOrEmpty()) {
                if (url in favUrls) return true
                if (com.frank.cleantvplayer.data.ImportedChannel.generateId(url) in favGeneratedIds) return true
                if (favRepo.isFavorite("LIVE", com.frank.cleantvplayer.data.ImportedChannel.generateId(url))) return true
            }
            return false
        }

        val root = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (16 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, pad)
            setBackgroundColor(android.graphics.Color.parseColor("#0B162C"))
        }

        val topRow = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        val etFilter = android.widget.EditText(this).apply {
            hint = "Filter channels..."
            setHintTextColor(android.graphics.Color.parseColor("#90A4AE"))
            setTextColor(android.graphics.Color.WHITE)
            isSingleLine = true
            layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnFavToggle = android.widget.Button(this).apply {
            text = "★ Favs"
            setTextColor(android.graphics.Color.WHITE)
            setBackgroundColor(android.graphics.Color.parseColor("#1B2B4B"))
            isFocusable = true
        }
        topRow.addView(etFilter)
        topRow.addView(btnFavToggle)
        root.addView(topRow)

        val listView = android.widget.ListView(this).apply {
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                (340 * resources.displayMetrics.density).toInt()
            )
            isFocusable = true
        }
        root.addView(listView)

        var displayed = emptyList<MultiViewPickerItem>()
        fun refreshList() {
            displayed = liveChannelsList.filter { ch ->
                val matchesFav = !favoritesOnly || isFavoriteItem(ch)
                val matchesText = filterQuery.isBlank() || ch.title.contains(filterQuery, ignoreCase = true)
                matchesFav && matchesText
            }
            val labels = displayed.map { ch ->
                val activeMark = if ((ch.streamId > 0 && ch.streamId == streamId) || (!ch.streamUrl.isNullOrBlank() && ch.streamUrl == activeStreamUrl)) "▶ " else ""
                val favMark = if (isFavoriteItem(ch)) "★ " else ""
                "$activeMark$favMark${ch.title}"
            }
            listView.adapter = android.widget.ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
            val currentIdx = displayed.indexOfFirst {
                (it.streamId > 0 && it.streamId == streamId) || (!it.streamUrl.isNullOrBlank() && it.streamUrl == activeStreamUrl)
            }.coerceAtLeast(0)
            if (displayed.isNotEmpty()) {
                listView.setSelection(currentIdx)
            }
        }
        refreshList()

        btnFavToggle.setOnClickListener {
            favoritesOnly = !favoritesOnly
            btnFavToggle.setTextColor(
                if (favoritesOnly) ContextCompat.getColor(this, R.color.accent_gold) else android.graphics.Color.WHITE
            )
            refreshList()
        }
        etFilter.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filterQuery = s?.toString().orEmpty()
                refreshList()
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })

        val dialog = AlertDialog.Builder(this)
            .setTitle("Quick Channel Switcher")
            .setView(root)
            .setNegativeButton("Close", null)
            .create()
        trackOverlayDialog(dialog, restoreToMultiView = false)

        listView.setOnItemClickListener { _, _, position, _ ->
            val target = displayed.getOrNull(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            switchSingleViewChannel(target)
        }
        dialog.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        dialog.show()
        listView.post { listView.requestFocus() }
    }

    private fun zapSingleViewChannel(next: Boolean) {
        if (liveChannelsList.isEmpty()) return
        var curIdx = liveChannelsList.indexOfFirst {
            (streamId > 0 && it.streamId == streamId) || (!activeStreamUrl.isNullOrBlank() && it.streamUrl == activeStreamUrl)
        }
        if (curIdx < 0) curIdx = 0
        val newIdx = if (next) {
            (curIdx + 1) % liveChannelsList.size
        } else {
            (curIdx - 1 + liveChannelsList.size) % liveChannelsList.size
        }
        switchSingleViewChannel(liveChannelsList[newIdx])
    }

    private fun switchToPreviousChannel() {
        if (!flipToPreviousLiveChannel()) {
            showSeekFeedback("No previous channel", 1500L)
        }
    }

    private fun switchSingleViewChannel(target: MultiViewPickerItem) {
        val cleanTargetUa = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(target.userAgent)
        val cleanTargetRef = com.frank.cleantvplayer.util.DeepLinkSecurityHelper.sanitizeHeaderValue(target.httpReferrer)
        val oldEntry = if (!activeStreamUrl.isNullOrBlank()) {
            com.frank.cleantvplayer.playback.LiveChannelEntry(
                streamUrl = activeStreamUrl!!,
                title = videoTitle,
                streamId = streamId,
                logoUrl = posterUrl,
                userAgent = customUserAgent,
                httpReferrer = customReferrer,
                isImported = isImported
            )
        } else null
        if (streamId != target.streamId || activeStreamUrl != target.streamUrl) {
            if (!target.streamUrl.isNullOrBlank()) {
                liveChannelRingBuffer.transition(
                    oldEntry = oldEntry,
                    newEntry = com.frank.cleantvplayer.playback.LiveChannelEntry(
                        streamUrl = target.streamUrl,
                        title = target.title,
                        streamId = target.streamId,
                        logoUrl = target.logoUrl,
                        userAgent = cleanTargetUa,
                        httpReferrer = cleanTargetRef,
                        isImported = target.isImported
                    )
                )
            }
        }
        if (::binding.isInitialized) {
            bufferingTimeoutRunnable?.let { binding.root.removeCallbacks(it) }
            binding.tvBufferingWeakConnection.visibility = View.GONE
        }
        videoTitle = target.title
        activeStreamUrl = target.streamUrl
        streamId = target.streamId
        isImported = target.isImported
        posterUrl = target.logoUrl
        customUserAgent = cleanTargetUa
        customReferrer = cleanTargetRef
        mediaType = "LIVE"
        mediaId = if (target.streamId > 0) {
            target.streamId.toString()
        } else if (!target.streamUrl.isNullOrBlank()) {
            com.frank.cleantvplayer.data.ImportedChannel.generateId(target.streamUrl)
        } else {
            target.title.replace(Regex("[^a-zA-Z0-9]"), "_")
        }
        latestStreamLinks = null
        com.frank.cleantvplayer.data.JumpBackInStore.save(
            context = this,
            streamId = target.streamId,
            title = target.title,
            streamUrl = target.streamUrl,
            logoUrl = target.logoUrl,
            isImported = target.isImported,
            userAgent = cleanTargetUa,
            httpReferrer = cleanTargetRef
        )
        setupFavoriteButton()
        updateRecordLiveButtonState()

        if (!activeStreamUrl.isNullOrBlank()) {
            // M1: cancel any in-flight provider resolve before direct-URL zap so it cannot hijack playback.
            resolveStreamJob?.cancel()
            resolveStreamJob = null
            epgZapGeneration.incrementAndGet()
            playMedia(activeStreamUrl!!)
        } else if (streamId > 0) {
            resolveStreamUrlAndPlay()
        }
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        val favKey = if (streamId > 0) streamId.toString() else mediaId
        val starPrefix = if (favKey.isNotBlank() && favRepo.isFavorite("LIVE", favKey)) "★ " else ""
        val bannerGen = epgBannerGeneration.incrementAndGet()
        val quickInfo = com.frank.cleantvplayer.data.StationInfoResolver.resolve(
            com.frank.cleantvplayer.data.Channel(streamId = streamId, name = target.title)
        )
        showSeekFeedback(quickInfo.formatBannerLines(target.title, starPrefix), 3500L)

        if (streamId > 0 && quickInfo.nowProgram == null && quickInfo.nextProgram == null) {
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val token = AuthRepository(this@PlaybackActivity).token
                    com.frank.cleantvplayer.data.EpgCategoryHelper.loadGroupedChannels(
                        this@PlaybackActivity,
                        MediaApiClient.getInstance(this@PlaybackActivity),
                        token
                    )
                    if (epgBannerGeneration.get() != bannerGen) return@launch
                    val refreshed = com.frank.cleantvplayer.data.StationInfoResolver.resolve(
                        com.frank.cleantvplayer.data.Channel(streamId = streamId, name = target.title)
                    )
                    if (refreshed.nowProgram != null || refreshed.nextProgram != null) {
                        withContext(Dispatchers.Main) {
                            if (epgBannerGeneration.get() == bannerGen) {
                                showSeekFeedback(refreshed.formatBannerLines(target.title, starPrefix), 3500L)
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
        }
    }

    private fun setupRecordLiveButton() {
        if (isLive && !isMultiView) {
            binding.btnRecordLive.visibility = View.VISIBLE
            updateRecordLiveButtonState()
            binding.btnRecordLive.setOnClickListener { handleRecordLiveClick() }
        } else {
            binding.btnRecordLive.visibility = View.GONE
        }
    }

    private fun updateRecordLiveButtonState() {
        if (!isLive || isMultiView) return
        val active = com.frank.cleantvplayer.dvr.DvrServiceState.findMatchingActive(videoTitle, streamId)
        if (active != null && !active.isDownload) {
            binding.btnRecordLive.text = "■ Stop Rec"
            binding.btnRecordLive.setTextColor(android.graphics.Color.WHITE)
        } else {
            binding.btnRecordLive.text = "● Rec"
            binding.btnRecordLive.setTextColor(android.graphics.Color.parseColor("#FF6B6B"))
        }
    }

    private fun handleRecordLiveClick() {
        val active = com.frank.cleantvplayer.dvr.DvrServiceState.findMatchingActive(videoTitle, streamId)
        if (active != null && !active.isDownload) {
            AlertDialog.Builder(this)
                .setTitle("Recording in Progress")
                .setMessage("Stop recording \"$videoTitle\"?")
                .setPositiveButton("Stop & Save Partial") { _, _ ->
                    com.frank.cleantvplayer.dvr.DvrScheduler.stopActiveRecording(this, active.recordingKey, keepPartial = true)
                    updateRecordLiveButtonState()
                }
                .setNeutralButton("Discard") { _, _ ->
                    com.frank.cleantvplayer.dvr.DvrScheduler.stopActiveRecording(this, active.recordingKey, keepPartial = false)
                    updateRecordLiveButtonState()
                }
                .setNegativeButton("Keep Recording", null)
                .show()
            return
        }

        lifecycleScope.launch(Dispatchers.IO) {
            var durationMs = 60L * 60L * 1000L
            var recTitle = videoTitle
            if (streamId > 0) {
                try {
                    val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(
                        com.frank.cleantvplayer.data.Channel(streamId = streamId, name = videoTitle)
                    )
                    val currentProg = info.nowProgram
                    val nowMs = System.currentTimeMillis()
                    if (currentProg != null) {
                        val remaining = (currentProg.endEpochMs - nowMs).coerceAtLeast(15L * 60L * 1000L)
                        val postPad = com.frank.cleantvplayer.dvr.DvrScheduler.getDefaultPostPaddingMs(this@PlaybackActivity)
                        durationMs = remaining + postPad
                        recTitle = "${videoTitle} - ${currentProg.title}"
                    }
                } catch (_: Exception) {}
            }
            withContext(Dispatchers.Main) {
                val conflict = com.frank.cleantvplayer.dvr.DvrScheduler.checkImmediateRecordingConflict(this@PlaybackActivity, durationMs)
                if (conflict.hasConflict) {
                    val msg = buildString {
                        append("Max concurrent tuners (${com.frank.cleantvplayer.dvr.DvrScheduler.getMaxConcurrentTuners(this@PlaybackActivity)}) reached.\n")
                        if (conflict.conflictingJobs.isNotEmpty()) {
                            append("Overlapping scheduled: ${conflict.conflictingJobs.joinToString { it.title }}\n")
                        }
                        if (conflict.conflictingActive.isNotEmpty()) {
                            append("Active: ${conflict.conflictingActive.joinToString { it.title }}")
                        }
                    }
                    AlertDialog.Builder(this@PlaybackActivity)
                        .setTitle("Tuner Conflict")
                        .setMessage(msg)
                        .setPositiveButton("Proceed Anyway") { _, _ ->
                            com.frank.cleantvplayer.dvr.DvrScheduler.startImmediateRecording(
                                this@PlaybackActivity, recTitle, activeStreamUrl, streamId, true, durationMs, channelName = videoTitle
                            )
                            binding.root.postDelayed({ updateRecordLiveButtonState() }, 400L)
                        }
                        .setNeutralButton(
                            if (conflict.conflictingJobs.isNotEmpty()) "Cancel Conflicting Timer" else "Close"
                        ) { _, _ ->
                            if (conflict.conflictingJobs.isNotEmpty()) {
                                conflict.conflictingJobs.forEach {
                                    com.frank.cleantvplayer.dvr.DvrScheduler.cancelScheduledJob(this@PlaybackActivity, it.recordingKey)
                                }
                                com.frank.cleantvplayer.dvr.DvrScheduler.startImmediateRecording(
                                    this@PlaybackActivity, recTitle, activeStreamUrl, streamId, true, durationMs, channelName = videoTitle
                                )
                                binding.root.postDelayed({ updateRecordLiveButtonState() }, 400L)
                            }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    com.frank.cleantvplayer.dvr.DvrScheduler.startImmediateRecording(
                        this@PlaybackActivity, recTitle, activeStreamUrl, streamId, true, durationMs, channelName = videoTitle
                    )
                    binding.root.postDelayed({ updateRecordLiveButtonState() }, 400L)
                }
            }
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupPhoneTouchGestures() {
        if (com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)) return

        // Step 3: single source of truth for tap-to-show/hide on phone touch
        binding.playerView.controllerHideOnTouch = false

        val audioManager = getSystemService(AUDIO_SERVICE) as android.media.AudioManager
        val maxVol = audioManager.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        var startBrightness = window.attributes.screenBrightness.let { if (it < 0f) 0.5f else it }
        var startVolume = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat()
        var isVerticalDragging = false

        val gestureDetector = android.view.GestureDetector(
            this,
            object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: android.view.MotionEvent): Boolean {
                    if (binding.playerView.isControllerFullyVisible) {
                        binding.playerView.hideController()
                    } else {
                        binding.playerView.showController()
                    }
                    return true
                }

                override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                    if (isLive || isMultiView || isInPictureInPictureMode) return false
                    val w = binding.playerView.width.coerceAtLeast(1)
                    when {
                        e.x < w / 3f -> {
                            seekBackward10()
                            return true
                        }
                        e.x > (w * 2f) / 3f -> {
                            seekForward30()
                            return true
                        }
                    }
                    return false
                }

                override fun onScroll(
                    e1: android.view.MotionEvent?,
                    e2: android.view.MotionEvent,
                    distanceX: Float,
                    distanceY: Float
                ): Boolean {
                    if (e1 == null || isMultiView || isInPictureInPictureMode) return false
                    val dy = e1.y - e2.y
                    val dx = e2.x - e1.x
                    if (!isVerticalDragging && kotlin.math.abs(dy) < kotlin.math.abs(dx)) return false
                    if (kotlin.math.abs(dy) < 20f && !isVerticalDragging) return false

                    isVerticalDragging = true
                    val h = binding.playerView.height.coerceAtLeast(1).toFloat()
                    val deltaFraction = dy / (h * 0.7f)
                    val isLeftHalf = e1.x < (binding.playerView.width / 2f)

                    if (isLeftHalf) {
                        val newBright = (startBrightness + deltaFraction).coerceIn(0.05f, 1.0f)
                        val lp = window.attributes
                        lp.screenBrightness = newBright
                        window.attributes = lp
                        val pct = (newBright * 100).toInt().coerceIn(5, 100)
                        showSeekFeedback("Brightness: $pct%")
                    } else {
                        val newVol = Math.round(startVolume + deltaFraction * maxVol).coerceIn(0, maxVol)
                        audioManager.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, newVol, 0)
                        val pct = ((newVol * 100f) / maxVol).toInt().coerceIn(0, 100)
                        showSeekFeedback("Volume: $pct%")
                    }
                    return true
                }
            }
        )

        binding.playerView.setOnTouchListener { _, event ->
            if (isMultiView || isInPictureInPictureMode) return@setOnTouchListener false
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
                isVerticalDragging = false
                startBrightness = window.attributes.screenBrightness.let { if (it < 0f) 0.5f else it }
                startVolume = audioManager.getStreamVolume(android.media.AudioManager.STREAM_MUSIC).toFloat()
            }
            gestureDetector.onTouchEvent(event)
            isVerticalDragging
        }
    }
}
