package com.frank.cleantvplayer.ui

import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.databinding.ActivityPlaybackBinding
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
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
    private var streamId: Int = -1
    private var isLive: Boolean = false
    private var mediaType: String = "MOVIE"
    private var mediaId: String = ""
    private var posterUrl: String? = null
    private var saveJob: Job? = null
    private var feedbackRunnable: Runnable? = null

    companion object {
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_STREAM_ID = "extra_stream_id"
        const val EXTRA_IS_LIVE = "extra_is_live"
        const val EXTRA_MEDIA_TYPE = "extra_media_type"
        const val EXTRA_MEDIA_ID = "extra_media_id"
        const val EXTRA_POSTER_URL = "extra_poster_url"
        const val EXTRA_RESTART = "extra_restart"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlaybackBinding.inflate(layoutInflater)
        setContentView(binding.root)

        activeStreamUrl = intent.getStringExtra(EXTRA_STREAM_URL)
        videoTitle = intent.getStringExtra(EXTRA_TITLE) ?: "Video"
        streamId = intent.getIntExtra(EXTRA_STREAM_ID, -1)
        isLive = intent.getBooleanExtra(EXTRA_IS_LIVE, false)
        mediaType = intent.getStringExtra(EXTRA_MEDIA_TYPE) ?: if (isLive) "LIVE" else "MOVIE"
        posterUrl = intent.getStringExtra(EXTRA_POSTER_URL)

        mediaId = intent.getStringExtra(EXTRA_MEDIA_ID) ?: run {
            if (streamId > 0) {
                streamId.toString()
            } else if (!activeStreamUrl.isNullOrBlank() && activeStreamUrl!!.contains("dvr_")) {
                File(activeStreamUrl!!).nameWithoutExtension
            } else {
                videoTitle.replace(Regex("[^a-zA-Z0-9]"), "_")
            }
        }

        initPlayer()
        setupSubtitleButton()
        setupSkipButtons()

        if (activeStreamUrl.isNullOrBlank() && streamId > 0) {
            resolveStreamUrlAndPlay()
        } else if (!activeStreamUrl.isNullOrBlank()) {
            playMedia(activeStreamUrl!!)
        }
    }

    private fun initPlayer() {
        val userAgent = com.frank.cleantvplayer.data.ProviderConfig.load(this).userAgent
        val httpDataSourceFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setUserAgent(userAgent)
            .setAllowCrossProtocolRedirects(true)
        val dataSourceFactory = androidx.media3.datasource.DefaultDataSource.Factory(this, httpDataSourceFactory)
        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this)
            .setDataSourceFactory(dataSourceFactory)

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .build().apply {
            playWhenReady = true
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    binding.playerBuffering.visibility =
                        if (playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE

                    if (playbackState == Player.STATE_READY) {
                        startPeriodicSave()
                    } else if (playbackState == Player.STATE_ENDED) {
                        saveJob?.cancel()
                        if (!isLive && mediaId.isNotBlank()) {
                            val exo = player
                            val duration = exo?.duration ?: 0L
                            val type = if (activeStreamUrl?.startsWith("/") == true || activeStreamUrl?.startsWith("file://") == true) "RECORDING" else "MOVIE"
                            PlaybackPositionRepository.getInstance(this@PlaybackActivity).savePosition(
                                id = mediaId,
                                title = videoTitle,
                                type = type,
                                positionMs = duration,
                                durationMs = duration,
                                streamUrl = activeStreamUrl,
                                streamId = streamId,
                                posterUrl = posterUrl,
                                isLive = false
                            )
                        }
                    }
                }

                override fun onPlayerError(error: PlaybackException) {
                    Log.e("PlaybackActivity", "Playback Error: ${error.message}", error)
                    Toast.makeText(this@PlaybackActivity, "Playback Error: ${error.message}", Toast.LENGTH_LONG).show()
                }
            })
        }
        binding.playerView.player = player
    }

    private fun setupSubtitleButton() {
        binding.btnSubtitles.setOnClickListener {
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
                }
            )
        }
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
        if (!isLive && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT,
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD,
                KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> {
                    seekForward30()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> {
                    seekBackward10()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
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
        if (isLive || mediaId.isBlank()) return
        val currentExo = player ?: return
        val current = currentExo.currentPosition
        val duration = currentExo.duration
        if (current > 0 && duration > 0) {
            val type = if (activeStreamUrl?.startsWith("/") == true || activeStreamUrl?.startsWith("file://") == true) "RECORDING" else "MOVIE"
            PlaybackPositionRepository.getInstance(this).savePosition(
                id = mediaId,
                title = videoTitle,
                type = type,
                positionMs = current,
                durationMs = duration,
                streamUrl = activeStreamUrl,
                streamId = streamId,
                posterUrl = posterUrl,
                isLive = isLive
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

        val mediaUri = if (url.startsWith("/") || url.startsWith("file://")) {
            val cleanPath = url.removePrefix("file://")
            Uri.fromFile(File(cleanPath))
        } else {
            Uri.parse(url)
        }

        val positionRepo = PlaybackPositionRepository.getInstance(this)
        val shouldRestart = intent.getBooleanExtra(EXTRA_RESTART, false)
        val savedPosition = if (!isLive && !shouldRestart) positionRepo.getPosition(mediaId) else null

        val mediaItem = MediaItem.fromUri(mediaUri)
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
            val streamLinks = apiClient.getStreamLinks(mediaType, streamId, authRepo.token)
            Log.d("PlaybackActivity", "Resolved stream links for $mediaType id $streamId: $streamLinks")

            withContext(Dispatchers.Main) {
                binding.playerBuffering.visibility = View.GONE
                val link = streamLinks?.let { it.hdLink ?: it.sdLink ?: it.uhdLink ?: it.url }
                if (!link.isNullOrBlank()) {
                    Log.d("PlaybackActivity", "Selected stream url: $link")
                    playMedia(link)
                } else {
                    Log.w("PlaybackActivity", "No stream URL found in response for $mediaType id $streamId")
                    Toast.makeText(this@PlaybackActivity, "No stream URL found", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        saveCurrentPlaybackPosition()
        saveJob?.cancel()
        player?.pause()
    }

    override fun onStop() {
        super.onStop()
        saveCurrentPlaybackPosition()
        saveJob?.cancel()
    }

    override fun onDestroy() {
        super.onDestroy()
        feedbackRunnable?.let { binding.tvSeekFeedback.removeCallbacks(it) }
        saveJob?.cancel()
        player?.release()
        player = null
    }
}
