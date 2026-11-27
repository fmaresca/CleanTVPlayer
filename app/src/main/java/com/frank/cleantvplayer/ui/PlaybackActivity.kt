package com.frank.cleantvplayer.ui

import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.databinding.ActivityPlaybackBinding
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class PlaybackActivity : AppCompatActivity() {
    private lateinit var binding: ActivityPlaybackBinding
    private var player: ExoPlayer? = null
    private var activeStreamUrl: String? = null
    private var videoTitle: String = "Video"
    private var streamId: Int = -1
    private var isLive: Boolean = false

    companion object {
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_STREAM_ID = "extra_stream_id"
        const val EXTRA_IS_LIVE = "extra_is_live"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlaybackBinding.inflate(layoutInflater)
        setContentView(binding.root)

        activeStreamUrl = intent.getStringExtra(EXTRA_STREAM_URL)
        videoTitle = intent.getStringExtra(EXTRA_TITLE) ?: "Video"
        streamId = intent.getIntExtra(EXTRA_STREAM_ID, -1)
        isLive = intent.getBooleanExtra(EXTRA_IS_LIVE, false)

        initPlayer()
        setupSubtitleButton()

        if (activeStreamUrl.isNullOrBlank() && streamId > 0) {
            resolveStreamUrlAndPlay()
        } else if (!activeStreamUrl.isNullOrBlank()) {
            playMedia(activeStreamUrl!!)
        }
    }

    private fun initPlayer() {
        player = ExoPlayer.Builder(this).build().apply {
            playWhenReady = true
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    binding.playerBuffering.visibility =
                        if (playbackState == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                }

                override fun onPlayerError(error: PlaybackException) {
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

        val mediaItem = MediaItem.fromUri(mediaUri)
        currentExo.setMediaItem(mediaItem)
        currentExo.prepare()
        currentExo.play()
    }

    private fun resolveStreamUrlAndPlay() {
        binding.playerBuffering.visibility = View.VISIBLE
        lifecycleScope.launch(Dispatchers.IO) {
            val apiClient = MediaApiClient.getInstance(this@PlaybackActivity)
            val authRepo = AuthRepository(this@PlaybackActivity)
            val streamLinks = apiClient.getStreamLinks(if (isLive) "LIVE" else "MOVIE", streamId, authRepo.token)

            withContext(Dispatchers.Main) {
                binding.playerBuffering.visibility = View.GONE
                val link = streamLinks?.let { it.uhdLink ?: it.hdLink ?: it.sdLink ?: it.url }
                if (!link.isNullOrBlank()) {
                    playMedia(link)
                } else {
                    Toast.makeText(this@PlaybackActivity, "No stream URL found", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    override fun onPause() {
        super.onPause()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
        player = null
    }
}
