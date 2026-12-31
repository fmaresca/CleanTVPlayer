package com.frank.cleantvplayer.ui.phone

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.data.SeriesSeason
import com.frank.cleantvplayer.data.toPlayableTrailerUrl
import com.frank.cleantvplayer.databinding.ActivityPhoneDetailsBinding
import com.frank.cleantvplayer.dvr.DvrScheduler
import com.frank.cleantvplayer.ui.PlaybackActivity
import com.frank.cleantvplayer.ui.VideoDetailsActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhoneDetailsActivity : FragmentActivity() {
    private lateinit var binding: ActivityPhoneDetailsBinding
    private var mediaItem: MediaItem? = null
    private lateinit var apiClient: MediaApiClient
    private lateinit var authRepository: AuthRepository
    private lateinit var positionRepo: PlaybackPositionRepository
    private val seasonsList = mutableListOf<SeriesSeason>()
    private lateinit var episodeAdapter: PhoneEpisodeAdapter
    private var selectedSeasonIdx: Int = -1
    private var pendingRestoreScrollY: Int = 0

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        binding = ActivityPhoneDetailsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.frank.cleantvplayer.util.WindowInsetsHelper.applyEdgeToEdge(this, binding.root)

        if (savedInstanceState != null) {
            selectedSeasonIdx = savedInstanceState.getInt("state_selected_season", -1)
            pendingRestoreScrollY = savedInstanceState.getInt("state_scroll_y", 0)
            if (pendingRestoreScrollY > 0) {
                binding.root.post { binding.root.scrollTo(0, pendingRestoreScrollY) }
            }
        }

        mediaItem = IntentCompat.getSerializableExtra(intent, VideoDetailsActivity.EXTRA_MEDIA_ITEM, MediaItem::class.java)
        if (mediaItem == null) {
            val fallbackTitle = intent.getStringExtra(PlaybackActivity.EXTRA_TITLE)
            val fallbackStreamId = intent.getIntExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
            if (!fallbackTitle.isNullOrBlank() || fallbackStreamId > 0) {
                mediaItem = MediaItem(
                    title = fallbackTitle ?: "Title",
                    explicitType = intent.getStringExtra(PlaybackActivity.EXTRA_MEDIA_TYPE) ?: "MOVIE",
                    code = if (fallbackStreamId > 0) fallbackStreamId else null,
                    cover = intent.getStringExtra(PlaybackActivity.EXTRA_POSTER_URL),
                    streamUrl = intent.getStringExtra(PlaybackActivity.EXTRA_STREAM_URL)
                )
            }
        }
        apiClient = MediaApiClient.getInstance(this)
        authRepository = AuthRepository(this)
        positionRepo = PlaybackPositionRepository.getInstance(this)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnSearchDetails.setOnClickListener {
            startActivity(Intent(this, PhoneSearchActivity::class.java))
        }

        try {
            com.google.android.gms.cast.framework.CastButtonFactory.setUpMediaRouteButton(
                applicationContext,
                binding.mediaRouteButton
            )
        } catch (_: Exception) {
            binding.mediaRouteButton.visibility = View.GONE
        }

        setupViews()
    }

    override fun onResume() {
        super.onResume()
        updatePlayButtons()
        val current = mediaItem
        if (current != null) {
            val isFav = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
                .isFavorite(current.type, getItemId())
            updateFavoriteButton(isFav)
        }
    }

    private fun getItemId(): String {
        val item = mediaItem ?: return ""
        return item.id.ifBlank { item.streamId?.toString() ?: "" }
    }

    private fun setupViews() {
        val item = mediaItem ?: run {
            Toast.makeText(this, "Title details unavailable", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        binding.tvTitle.text = item.title
        if (!item.description.isNullOrBlank()) {
            binding.tvOverview.text = item.description
            binding.tvOverview.visibility = View.VISIBLE
        } else {
            binding.tvOverview.text = ""
            binding.tvOverview.visibility = View.GONE
            lifecycleScope.launch(Dispatchers.IO) {
                val tvMaze = com.frank.cleantvplayer.data.TvMazeEnricher.fetchGapFill(
                    this@PhoneDetailsActivity,
                    item.title,
                    item.description,
                    item.posterUrl
                )
                val lang = if (com.frank.cleantvplayer.util.FallbackPreferences.isThaiSubtitlesEnabled(this@PhoneDetailsActivity)) "th-TH" else "en-US"
                val tmdb = com.frank.cleantvplayer.data.TmdbByokEnricher.fetchGapFill(
                    this@PhoneDetailsActivity,
                    item.title,
                    language = lang,
                    providerOverview = item.description,
                    providerPosterUrl = item.posterUrl
                )
                val summary = tvMaze?.summary ?: tmdb?.overview
                val fallbackPoster = if (item.posterUrl.isNullOrBlank() && item.backdropUrl.isNullOrBlank()) {
                    tmdb?.posterUrl ?: tvMaze?.imageUrl
                } else null
                if (!summary.isNullOrBlank() || !fallbackPoster.isNullOrBlank()) {
                    withContext(Dispatchers.Main) {
                        if (!isFinishing && !isDestroyed) {
                            if (!summary.isNullOrBlank() && binding.tvOverview.text.isNullOrBlank()) {
                                binding.tvOverview.text = summary
                                binding.tvOverview.visibility = View.VISIBLE
                            }
                            if (!fallbackPoster.isNullOrBlank()) {
                                Glide.with(this@PhoneDetailsActivity)
                                    .load(fallbackPoster)
                                    .override(960, 540)
                                    .placeholder(R.color.card_background)
                                    .into(binding.ivBackdrop)
                            }
                        }
                    }
                }
            }
        }
        binding.tvBadgeType.text = item.type

        val duration = item.durationMs ?: 0L
        val durationStr = if (duration > 0) "${duration / (1000 * 60)} mins" else null
        val metaText = item.formatMetadataText(durationStr)
        if (metaText != null) {
            binding.tvDuration.text = metaText
            binding.tvDuration.visibility = View.VISIBLE
        } else {
            binding.tvDuration.visibility = View.GONE
        }

        val userAgent = ProviderConfig.load(this).userAgent

        // Poster
        val poster = item.posterUrl
        if (!poster.isNullOrBlank()) {
            val model = if (poster.startsWith("http://", true) || poster.startsWith("https://", true)) {
                GlideUrl(poster, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
            } else poster
            Glide.with(this).load(model).override(480, 720).placeholder(R.color.card_background).into(binding.ivPoster)
        }

        // Backdrop
        val backdrop = item.backdropUrl ?: poster
        if (!backdrop.isNullOrBlank()) {
            val model = if (backdrop.startsWith("http://", true) || backdrop.startsWith("https://", true)) {
                GlideUrl(backdrop, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
            } else backdrop
            Glide.with(this).load(model).override(960, 540).placeholder(R.color.card_background).into(binding.ivBackdrop)
        }

        updatePlayButtons()

        // Favorite & External Player Buttons
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
        val isFav = favRepo.isFavorite(item.type, getItemId())
        updateFavoriteButton(isFav)
        favRepo.addChangeListener(favoritesChangeListener)

        binding.btnFavorite.setOnClickListener {
            val nowFav = favRepo.toggleFavorite(item, authRepository.token)
            updateFavoriteButton(nowFav)
            Toast.makeText(this, if (nowFav) "Added to Favorites" else "Removed from Favorites", Toast.LENGTH_SHORT).show()
        }

        // Watch Later Button removed on Phone (stored WatchLaterRepository data preserved)
        binding.btnWatchLater.visibility = View.GONE
        binding.btnWatchLater.isFocusable = false

        binding.btnExternalPlayer.setOnClickListener {
            launchExternalPlayer(item)
        }

        updateClearCacheButton()
        binding.btnClearCache.setOnClickListener {
            lifecycleScope.launch {
                val freed = com.frank.cleantvplayer.util.CacheClearHelper.clearTitleCache(this@PhoneDetailsActivity)
                val freedStr = com.frank.cleantvplayer.util.CacheClearHelper.formatBytes(freed)
                Toast.makeText(this@PhoneDetailsActivity, "Cleared cache: $freedStr freed", Toast.LENGTH_SHORT).show()
                updateClearCacheButton()
            }
        }

        // DVR Record Button
        if (item.isLive) {
            binding.btnRecord.visibility = View.VISIBLE
            binding.btnRecord.setOnClickListener {
                DvrScheduler.showScheduleDialog(
                    this,
                    item.title,
                    item.streamUrl,
                    item.streamId ?: 0,
                    true,
                    System.currentTimeMillis(),
                    3600000L
                )
            }
        } else {
            binding.btnRecord.visibility = View.GONE
        }

        // Series Seasons & Episodes vs Movie Details
        if (item.isSeries) {
            binding.btnDownload.visibility = View.GONE
            binding.layoutSeriesSeasons.visibility = View.VISIBLE
            val seriesKey = item.streamId?.takeIf { it > 0 }?.toString() ?: getItemId()
            binding.switchAutoplay.setOnCheckedChangeListener(null)
            binding.switchAutoplay.isChecked = com.frank.cleantvplayer.util.AutoplayPreferences.isAutoplayEnabled(this, seriesKey)
            binding.switchAutoplay.setOnCheckedChangeListener { _, isChecked ->
                com.frank.cleantvplayer.util.AutoplayPreferences.setAutoplayEnabled(this, seriesKey, isChecked)
                Toast.makeText(this, if (isChecked) "Autoplay Episodes: ON" else "Autoplay Episodes: OFF", Toast.LENGTH_SHORT).show()
            }
            episodeAdapter = PhoneEpisodeAdapter(
                onDownloadClick = { episode ->
                    startVodDownload(
                        title = "${item.title} - S${episode.season}E${episode.episodeNumber}",
                        streamId = item.streamId ?: -1,
                        mediaType = "SERIES",
                        season = episode.season,
                        episode = episode.episodeNumber,
                        fallbackUrl = episode.hd ?: episode.sd ?: episode.uhd
                    )
                },
                onEpisodeClick = { episode ->
                    launchEpisodePlayback(episode.season, episode.episodeNumber, episode.displayTitle)
                }
            )
            binding.rvEpisodes.layoutManager = LinearLayoutManager(this)
            binding.rvEpisodes.adapter = episodeAdapter
            loadSeriesData(item.streamId ?: 0)
        } else {
            binding.layoutSeriesSeasons.visibility = View.GONE
            if (!item.isLive) {
                binding.btnDownload.visibility = View.VISIBLE
                binding.btnDownload.setOnClickListener {
                    startVodDownload(
                        title = item.title,
                        streamId = item.streamId ?: -1,
                        mediaType = "MOVIE",
                        season = 1,
                        episode = 1,
                        fallbackUrl = item.streamUrl
                    )
                }
                val movieId = item.streamId ?: 0
                if (movieId > 0) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        val detail = apiClient.getMovieDetail(movieId, authRepository.token)
                        withContext(Dispatchers.Main) {
                            if (detail != null) {
                                if (!detail.description.isNullOrBlank()) {
                                    binding.tvOverview.text = detail.description
                                    binding.tvOverview.visibility = View.VISIBLE
                                }
                                val merged = item.copy(
                                    year = detail.releaseYear?.takeIf { it.isNotBlank() } ?: item.year,
                                    imdb = detail.bestRating() ?: item.imdb,
                                    tmdbId = detail.tmdbId?.takeIf { it.isNotBlank() } ?: item.tmdbId,
                                    imdbId = detail.imdbId?.takeIf { it.isNotBlank() } ?: item.imdbId
                                )
                                mediaItem = merged
                                val detailDuration = detail.duration?.takeIf { it.isNotBlank() }
                                    ?: (item.durationMs?.takeIf { it > 0 }?.let { "${it / (1000 * 60)} mins" })
                                val detailMeta = merged.formatMetadataText(detailDuration)
                                if (detailMeta != null) {
                                    binding.tvDuration.text = detailMeta
                                    binding.tvDuration.visibility = View.VISIBLE
                                }
                                bindTrailerButton(detail.trailer.toPlayableTrailerUrl())
                            }
                        }
                    }
                }
            }
        }
    }

    private fun bindTrailerButton(trailerUrl: String?) {
        if (trailerUrl == null) {
            binding.btnWatchTrailer.visibility = View.GONE
            binding.btnWatchTrailer.setOnClickListener(null)
            return
        }
        binding.btnWatchTrailer.visibility = View.VISIBLE
        binding.btnWatchTrailer.setOnClickListener {
            val item = mediaItem ?: return@setOnClickListener
            val intent = Intent(this, PlaybackActivity::class.java).apply {
                putExtra(PlaybackActivity.EXTRA_STREAM_URL, trailerUrl)
                putExtra(PlaybackActivity.EXTRA_TITLE, "${item.title} (Trailer)")
                putExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
                putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "TRAILER")
                putExtra(PlaybackActivity.EXTRA_MEDIA_ID, "")
                putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl)
            }
            startActivity(intent)
        }
    }

    private fun updatePlayButtons() {
        val id = getItemId()
        val item = mediaItem
        val isSeries = item?.type.equals("SERIES", ignoreCase = true)
        val sId = item?.streamId ?: -1
        val pos = if (isSeries && sId > 0) {
            positionRepo.getLatestSeriesPosition(sId)?.let { positionRepo.healPoisonedEntryIfNeeded(it) }
        } else if (id.isNotEmpty()) {
            positionRepo.getPosition(id)
        } else null

        if (isSeries) {
            val cachedDetails = if (sId > 0) {
                com.frank.cleantvplayer.data.SeriesDetailsCache.getAllowStale(this, sId)
            } else null
            val positions = if (sId > 0) positionRepo.getPositionsForSeries(sId) else emptyList()
            val resolved = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                .resolveSeriesActionTarget(
                    details = cachedDetails,
                    positionsForSeries = positions,
                    explicitSeason = item?.seasonNumber,
                    explicitEpisode = item?.episodeNumber
                )
            binding.btnPlay.text = resolved.label
            val showRestart = pos != null && (!pos.isWatched && (pos.positionMs > 0L || pos.isUpNext))
            binding.btnRestart.visibility = if (showRestart) View.VISIBLE else View.GONE
            if (showRestart) {
                binding.btnRestart.setOnClickListener { launchPlayback(restart = true) }
            }
        } else if (pos != null && pos.positionMs > 10000L && (pos.durationMs == 0L || pos.positionMs < pos.durationMs - 30000L)) {
            val sec = (pos.positionMs / 1000) % 60
            val min = (pos.positionMs / (1000 * 60)) % 60
            val timeStr = String.format("%02d:%02d", min, sec)
            binding.btnPlay.text = "▶ Resume from $timeStr"
            binding.btnRestart.visibility = View.VISIBLE
            binding.btnRestart.setOnClickListener { launchPlayback(restart = true) }
        } else {
            binding.btnPlay.text = "▶ Play"
            binding.btnRestart.visibility = View.GONE
        }

        binding.btnPlay.setOnClickListener { launchPlayback(restart = false) }
    }

    private fun launchPlayback(restart: Boolean) {
        val item = mediaItem ?: return
        val isSeries = item.type.equals("SERIES", ignoreCase = true)
        val sId = item.streamId ?: -1
        val (targetSeason, targetEpisode, shouldClearSavedPosition) = if (isSeries && sId > 0) {
            val cachedDetails = com.frank.cleantvplayer.data.SeriesDetailsCache.getAllowStale(this, sId)
            val resolved = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                .resolveSeriesActionTarget(
                    details = cachedDetails,
                    positionsForSeries = positionRepo.getPositionsForSeries(sId),
                    explicitSeason = item.seasonNumber,
                    explicitEpisode = item.episodeNumber
                )
            Triple(resolved.season, resolved.episode, resolved.isClearableForRestart)
        } else Triple(item.seasonNumber, item.episodeNumber, true)
        val targetMediaId = if (isSeries && sId > 0 && targetSeason != null && targetEpisode != null &&
            targetSeason >= 0 && targetEpisode >= 0 &&
            !com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.isSuspectDefaultS1E1(
                item.title, targetSeason, targetEpisode
            )
        ) {
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                sId, targetSeason, targetEpisode
            )
        } else getItemId()
        if (restart && shouldClearSavedPosition && targetMediaId.isNotBlank()) {
            positionRepo.clearCanonicalAndLegacy(sId, targetMediaId)
        }
        val intent = Intent(this, PlaybackActivity::class.java).apply {
            if (!isSeries) {
                putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
            }
            putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
            putExtra(PlaybackActivity.EXTRA_STREAM_ID, sId)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, item.isLive)
            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, targetMediaId)
            putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl)
            putExtra(PlaybackActivity.EXTRA_RESTART, restart)
            putExtra(PlaybackActivity.EXTRA_TMDB_ID, item.tmdbId)
            putExtra(PlaybackActivity.EXTRA_IMDB_ID, item.imdbId)
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                this, item.type, item.title, targetSeason, targetEpisode
            )
        }
        startActivity(intent)
    }

    private fun launchEpisodePlayback(season: Int, episode: Int, episodeTitle: String) {
        val item = mediaItem ?: return
        val sId = item.streamId ?: -1
        val canonicalId = if (sId > 0) {
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(sId, season, episode)
        } else {
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(getItemId(), season, episode)
        }
        val fullTitle = "${item.title} - S${season}E${episode}: $episodeTitle"
        val intent = Intent(this, PlaybackActivity::class.java).apply {
            putExtra(PlaybackActivity.EXTRA_TITLE, fullTitle)
            putExtra(PlaybackActivity.EXTRA_BASE_TITLE, item.title)
            putExtra(PlaybackActivity.EXTRA_STREAM_ID, sId)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "SERIES")
            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, canonicalId)
            putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl)
            putExtra(PlaybackActivity.EXTRA_TMDB_ID, item.tmdbId)
            putExtra(PlaybackActivity.EXTRA_IMDB_ID, item.imdbId)
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                this, "SERIES", fullTitle, season, episode
            )
        }
        startActivity(intent)
    }

    private fun loadSeriesData(seriesId: Int) {
        if (seriesId <= 0) return
        binding.pbEpisodesLoading.visibility = View.VISIBLE

        lifecycleScope.launch(Dispatchers.IO) {
            val details = apiClient.getSeriesDetails(seriesId, authRepository.token)
            withContext(Dispatchers.Main) {
                binding.pbEpisodesLoading.visibility = View.GONE
        val trailerUrl = details?.trailer.toPlayableTrailerUrl()
        bindTrailerButton(trailerUrl)
                val resolvedOverview = if (details != null) {
                    details.resolveOverview(mediaItem?.description)
                } else {
                    com.frank.cleantvplayer.data.ListSeason().resolveOverview(mediaItem?.description)
                }
                binding.tvOverview.text = resolvedOverview
                binding.tvOverview.visibility = View.VISIBLE
                if (details != null) {
                    mediaItem = mediaItem?.let { current ->
                        current.copy(
                            description = resolvedOverview,
                            tmdbId = details.tmdbId?.takeIf { it.isNotBlank() } ?: current.tmdbId,
                            imdbId = details.imdbId?.takeIf { it.isNotBlank() } ?: current.imdbId
                        )
                    }
                }
                if (details != null && details.seasons.isNotEmpty()) {
                    com.frank.cleantvplayer.data.SeriesDetailsCache.put(this@PhoneDetailsActivity, seriesId, details)
                    seasonsList.clear()
                    seasonsList.addAll(com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.sortedSeasons(details))
                    renderSeasonChips()
                    updatePlayButtons()
                } else {
                    Toast.makeText(this@PhoneDetailsActivity, "Episodes unavailable", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("state_selected_season", selectedSeasonIdx)
        outState.putInt("state_scroll_y", binding.root.scrollY)
    }

    private fun renderSeasonChips() {
        binding.seasonChipsContainer.removeAllViews()
        val goldColor = ContextCompat.getColor(this, R.color.accent_gold)
        val cardColor = ContextCompat.getColor(this, R.color.card_background)
        val navyColor = ContextCompat.getColor(this, R.color.primary_dark)
        val whiteColor = ContextCompat.getColor(this, R.color.text_white)

        val sId = mediaItem?.streamId ?: -1
        val latestCwSeason = if (sId > 0) {
            positionRepo.getLatestSeriesPosition(sId)?.let { positionRepo.healPoisonedEntryIfNeeded(it) }?.season
        } else null
        val targetSeason = mediaItem?.seasonNumber ?: latestCwSeason
        val matchedIdx = if (targetSeason != null) seasonsList.indexOfFirst { it.seasonNumber == targetSeason } else -1
        val defaultIdx = if (selectedSeasonIdx in seasonsList.indices) {
            selectedSeasonIdx
        } else if (matchedIdx >= 0) {
            matchedIdx
        } else {
            0
        }
        selectedSeasonIdx = defaultIdx
        seasonsList.forEachIndexed { index, season ->
            val button = Button(this).apply {
                text = if (season.seasonNumber == 0) "Specials" else "Season ${season.seasonNumber}"
                textSize = 12f
                minHeight = 0
                minWidth = 0
                setPadding(32, 16, 32, 16)
                val params = android.widget.LinearLayout.LayoutParams(
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT,
                    android.widget.LinearLayout.LayoutParams.WRAP_CONTENT
                )
                params.setMargins(0, 0, 16, 0)
                layoutParams = params

                if (index == defaultIdx) {
                    backgroundTintList = ColorStateList.valueOf(goldColor)
                    setTextColor(navyColor)
                    episodeAdapter.updateEpisodes(season.episodes.map { it.copy(season = season.seasonNumber) })
                } else {
                    backgroundTintList = ColorStateList.valueOf(cardColor)
                    setTextColor(whiteColor)
                }

                setOnClickListener {
                    selectedSeasonIdx = index
                    for (i in 0 until binding.seasonChipsContainer.childCount) {
                        val child = binding.seasonChipsContainer.getChildAt(i) as? Button
                        child?.backgroundTintList = ColorStateList.valueOf(cardColor)
                        child?.setTextColor(whiteColor)
                    }
                    backgroundTintList = ColorStateList.valueOf(goldColor)
                    setTextColor(navyColor)
                    episodeAdapter.updateEpisodes(season.episodes.map { it.copy(season = season.seasonNumber) })
                }
            }
            binding.seasonChipsContainer.addView(button)
        }
    }

    private fun updateFavoriteButton(isFav: Boolean) {
        if (isFav) {
            binding.btnFavorite.text = "★ Favorited"
            binding.btnFavorite.setTextColor(androidx.core.content.ContextCompat.getColor(this, com.frank.cleantvplayer.R.color.accent_gold))
        } else {
            binding.btnFavorite.text = "☆ Add Favorite"
            binding.btnFavorite.setTextColor(androidx.core.content.ContextCompat.getColor(this, com.frank.cleantvplayer.R.color.text_white))
        }
    }

    private fun updateWatchLaterButton(isWatchLater: Boolean) {
        if (isWatchLater) {
            binding.btnWatchLater.text = "✓ Watch Later"
            binding.btnWatchLater.setTextColor(androidx.core.content.ContextCompat.getColor(this, com.frank.cleantvplayer.R.color.accent_gold))
        } else {
            binding.btnWatchLater.text = "+ Watch later"
            binding.btnWatchLater.setTextColor(androidx.core.content.ContextCompat.getColor(this, com.frank.cleantvplayer.R.color.text_white))
        }
    }

    private fun launchExternalPlayer(item: com.frank.cleantvplayer.data.MediaItem) {
        val sId = item.streamId
        if (!item.streamUrl.isNullOrBlank()) {
            startExternalIntent(item.streamUrl)
        } else if (sId != null && sId > 0) {
            lifecycleScope.launch(Dispatchers.IO) {
                val isSeries = item.type.equals("SERIES", ignoreCase = true)
                val (resolvedSeason, resolvedEpisode) = if (isSeries) {
                    val details = com.frank.cleantvplayer.data.SeriesDetailsCache.fetchWithRelogin(
                        context = this@PhoneDetailsActivity,
                        streamId = sId,
                        initialToken = authRepository.token,
                        hasSavedCredentials = authRepository.hasSavedCredentials(),
                        login = {
                            val u = authRepository.getSavedUsername().orEmpty()
                            val p = authRepository.getSavedPassword().orEmpty()
                            if (u.isNotBlank() && p.isNotBlank()) authRepository.login(u, p).token.orEmpty() else ""
                        },
                        fetch = { tok -> apiClient.getSeriesDetails(sId, tok) },
                        allowStaleFallback = true
                    )
                    val target = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                        .resolveSeriesActionTarget(
                            details = details,
                            positionsForSeries = positionRepo.getPositionsForSeries(sId),
                            explicitSeason = item.seasonNumber,
                            explicitEpisode = item.episodeNumber
                        )
                    target.season to target.episode
                } else {
                    (item.seasonNumber ?: 1) to (item.episodeNumber ?: 1)
                }
                val links = apiClient.getStreamLinks(
                    item.type,
                    sId,
                    authRepository.token,
                    resolvedSeason,
                    resolvedEpisode
                )
                val resolvedUrl = links?.url ?: links?.hdLink ?: links?.sdLink ?: links?.uhdLink
                withContext(Dispatchers.Main) {
                    if (!resolvedUrl.isNullOrBlank()) {
                        startExternalIntent(resolvedUrl)
                    } else {
                        Toast.makeText(this@PhoneDetailsActivity, "Unable to resolve stream URL", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else {
            Toast.makeText(this, "Stream URL not available", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startExternalIntent(url: String) {
        val uri = if (url.startsWith("/") || url.startsWith("file://")) {
            android.net.Uri.fromFile(java.io.File(url.removePrefix("file://")))
        } else {
            android.net.Uri.parse(url)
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

    private fun startVodDownload(
        title: String,
        streamId: Int,
        mediaType: String,
        season: Int,
        episode: Int,
        fallbackUrl: String?
    ) {
        if (streamId <= 0 && fallbackUrl.isNullOrBlank()) {
            Toast.makeText(this, "No downloadable stream available", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(this, com.frank.cleantvplayer.dvr.DvrRecorderService::class.java).apply {
            action = com.frank.cleantvplayer.dvr.DvrRecorderService.ACTION_START_DOWNLOAD
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_TITLE, title)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_STREAM_URL, fallbackUrl)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_STREAM_ID, streamId)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_MEDIA_TYPE, mediaType)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_SEASON, season)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_EPISODE, episode)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_TOKEN, authRepository.token)
        }
        androidx.core.content.ContextCompat.startForegroundService(this, intent)
        Toast.makeText(this, "Downloading starting…", Toast.LENGTH_SHORT).show()
    }

    private val favoritesChangeListener: () -> Unit = {
        runOnUiThread {
            val current = mediaItem
            if (!isFinishing && !isDestroyed && current != null) {
                val isFav = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
                    .isFavorite(current.type, getItemId())
                updateFavoriteButton(isFav)
            }
        }
    }

    override fun onDestroy() {
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
            .removeChangeListener(favoritesChangeListener)
        super.onDestroy()
    }

    private fun updateClearCacheButton() {
        val hasCache = com.frank.cleantvplayer.util.CacheClearHelper.hasTitleCache(this)
        if (hasCache) {
            val sizeStr = com.frank.cleantvplayer.util.CacheClearHelper.formatBytes(
                com.frank.cleantvplayer.util.CacheClearHelper.getCacheSizeBytes(this)
            )
            binding.btnClearCache.text = "Clear Cache ($sizeStr)"
            binding.btnClearCache.visibility = View.VISIBLE
        } else {
            binding.btnClearCache.visibility = View.GONE
        }
    }
}
