package com.frank.cleantvplayer.ui

import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.leanback.app.DetailsSupportFragment
import androidx.leanback.widget.Action
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.ClassPresenterSelector
import androidx.leanback.widget.DetailsOverviewRow
import androidx.leanback.widget.FullWidthDetailsOverviewRowPresenter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.data.toPlayableTrailerUrl
import com.frank.cleantvplayer.dvr.DvrScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class VideoDetailsFragment : DetailsSupportFragment() {
    private var mediaItem: MediaItem? = null
    private lateinit var rowsAdapter: ArrayObjectAdapter
    private lateinit var detailsOverview: DetailsOverviewRow
    private lateinit var actionsAdapter: ArrayObjectAdapter
    private var playableTrailerUrl: String? = null
    private var userMovedDpadFocus: Boolean = false
    private var lastDetailsRowPos: Int = 0
    private var lastDetailsCardPos: Int = 0
    private var pendingRestoreDetailsFocus: Boolean = false

    companion object {
        private const val ACTION_PLAY = 1L
        private const val ACTION_RECORD = 2L
        private const val ACTION_RESTART = 3L
        private const val ACTION_FAVORITE = 4L
        private const val ACTION_PLAY_EXTERNAL = 5L
        private const val ACTION_DOWNLOAD = 6L
        private const val ACTION_WATCH_LATER = 7L
        private const val ACTION_AUTOPLAY = 8L
        private const val ACTION_CLEAR_CACHE = 9L
        private const val ACTION_TRAILER = 10L

        fun newInstance(item: MediaItem?): VideoDetailsFragment {
            return VideoDetailsFragment().apply {
                arguments = Bundle().apply {
                    putSerializable(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mediaItem = arguments?.getSerializable(VideoDetailsActivity.EXTRA_MEDIA_ITEM) as? MediaItem
        setupAdapter()
        setOnItemViewSelectedListener { _, _, _, _ ->
            if (isResumed && rowsSupportFragment?.verticalGridView?.hasFocus() == true) {
                userMovedDpadFocus = true
            }
        }
    }

    override fun onPause() {
        pendingRestoreDetailsFocus = false
        val vGrid = rowsSupportFragment?.verticalGridView
        if (vGrid != null && vGrid.hasFocus()) {
            val rowPos = vGrid.selectedPosition
            if (rowPos >= 0) {
                lastDetailsRowPos = rowPos
                val rowVh = vGrid.findViewHolderForAdapterPosition(rowPos)
                val hGrid = findHorizontalGrid(rowVh?.itemView)
                lastDetailsCardPos = (hGrid?.selectedPosition ?: 0).coerceAtLeast(0)
                pendingRestoreDetailsFocus = true
            }
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        updateActions()
        if (pendingRestoreDetailsFocus && ::rowsAdapter.isInitialized && rowsAdapter.size() > 0) {
            pendingRestoreDetailsFocus = false
            val targetRow = lastDetailsRowPos.coerceIn(0, rowsAdapter.size() - 1)
            val vGrid = rowsSupportFragment?.verticalGridView ?: return
            val targetCard = lastDetailsCardPos
            vGrid.post {
                if (!isAdded || isDetached) return@post
                vGrid.selectedPosition = targetRow
                val rowVh = vGrid.findViewHolderForAdapterPosition(targetRow)
                val hGrid = findHorizontalGrid(rowVh?.itemView)
                if (hGrid != null) {
                    val count = hGrid.adapter?.itemCount ?: 0
                    if (count > 0) {
                        val clamped = targetCard.coerceIn(0, count - 1)
                        hGrid.selectedPosition = clamped
                        hGrid.findViewHolderForAdapterPosition(clamped)?.itemView?.requestFocus()
                            ?: hGrid.requestFocus()
                    }
                }
            }
        }
    }

    private fun findHorizontalGrid(root: android.view.View?): androidx.leanback.widget.HorizontalGridView? {
        if (root == null) return null
        if (root is androidx.leanback.widget.HorizontalGridView) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findHorizontalGrid(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun getItemId(): String {
        val item = mediaItem ?: return ""
        return item.id.ifBlank { item.streamId?.toString() ?: "" }
    }

    private fun updateActions() {
        if (!::actionsAdapter.isInitialized || mediaItem == null) return
        actionsAdapter.clear()

        val repo = PlaybackPositionRepository.getInstance(requireContext())
        val itemId = getItemId()
        val currentItem = mediaItem!!
        val isSeries = currentItem.type.equals("SERIES", ignoreCase = true)
        val sId = currentItem.streamId ?: -1
        val pos = if (isSeries && sId > 0) {
            repo.getLatestSeriesPosition(sId)?.let { repo.healPoisonedEntryIfNeeded(it) }
        } else {
            repo.getPosition(itemId)
        }
        val hasResume = pos != null && pos.positionMs > 0 && !pos.isWatched

        if (isSeries) {
            val cachedDetails = if (sId > 0) {
                com.frank.cleantvplayer.data.SeriesDetailsCache.getAllowStale(requireContext(), sId)
            } else null
            val positions = if (sId > 0) repo.getPositionsForSeries(sId) else emptyList()
            val resolved = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                .resolveSeriesActionTarget(
                    details = cachedDetails,
                    positionsForSeries = positions,
                    explicitSeason = currentItem.seasonNumber,
                    explicitEpisode = currentItem.episodeNumber
                )
            actionsAdapter.add(Action(ACTION_PLAY, resolved.label.removePrefix("▶ ")))
            if (hasResume || pos?.isUpNext == true) {
                actionsAdapter.add(Action(ACTION_RESTART, "Restart from beginning"))
            }
        } else if (hasResume) {
            val sec = (pos!!.positionMs / 1000) % 60
            val min = (pos.positionMs / (1000 * 60)) % 60
            val hr = pos.positionMs / (1000 * 60 * 60)
            val timeStr = if (hr > 0) String.format("%02d:%02d:%02d", hr, min, sec) else String.format("%02d:%02d", min, sec)
            actionsAdapter.add(Action(ACTION_PLAY, "Resume ($timeStr)"))
            actionsAdapter.add(Action(ACTION_RESTART, "Restart from beginning"))
        } else {
            actionsAdapter.add(Action(ACTION_PLAY, "Play Now"))
        }
        actionsAdapter.add(Action(ACTION_RECORD, "Record / Schedule DVR"))
        if (mediaItem?.type.equals("MOVIE", ignoreCase = true)) {
            actionsAdapter.add(Action(ACTION_DOWNLOAD, "Download"))
        }

        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext())
        val isFav = favRepo.isFavorite(mediaItem?.type ?: "MOVIE", itemId)
        actionsAdapter.add(Action(ACTION_FAVORITE, if (isFav) "★ Remove Favorite" else "☆ Add to Favorites"))
        if (mediaItem?.isSeries == true) {
            val seriesKey = mediaItem?.streamId?.takeIf { it > 0 }?.toString() ?: itemId
            val autoplayOn = com.frank.cleantvplayer.util.AutoplayPreferences.isAutoplayEnabled(requireContext(), seriesKey)
            actionsAdapter.add(Action(ACTION_AUTOPLAY, if (autoplayOn) "Autoplay Episodes: ON" else "Autoplay Episodes: OFF"))
        }
        actionsAdapter.add(Action(ACTION_PLAY_EXTERNAL, "Play with External Player"))
        if (!playableTrailerUrl.isNullOrBlank()) {
            actionsAdapter.add(Action(ACTION_TRAILER, "▶ Watch Trailer"))
        }
        if (com.frank.cleantvplayer.util.CacheClearHelper.hasTitleCache(requireContext())) {
            val cacheStr = com.frank.cleantvplayer.util.CacheClearHelper.formatBytes(
                com.frank.cleantvplayer.util.CacheClearHelper.getCacheSizeBytes(requireContext())
            )
            actionsAdapter.add(Action(ACTION_CLEAR_CACHE, "Clear Cache ($cacheStr)"))
        }

        if (::detailsOverview.isInitialized) {
            detailsOverview.actionsAdapter = actionsAdapter
        }
    }

    private fun setupAdapter() {
        val rowPresenter = FullWidthDetailsOverviewRowPresenter(DetailsDescriptionPresenter())
        rowPresenter.backgroundColor = ContextCompat.getColor(requireContext(), R.color.card_background)
        rowPresenter.actionsBackgroundColor = ContextCompat.getColor(requireContext(), R.color.primary_dark)

        val presenterSelector = ClassPresenterSelector().apply {
            addClassPresenter(DetailsOverviewRow::class.java, rowPresenter)
            addClassPresenter(ListRow::class.java, ListRowPresenter())
        }

        rowsAdapter = ArrayObjectAdapter(presenterSelector)
        adapter = rowsAdapter

        val item = mediaItem ?: return
        detailsOverview = DetailsOverviewRow(item)
        actionsAdapter = ArrayObjectAdapter()
        updateActions()

        if (item.description.isNullOrBlank()) {
            val ctx = requireContext().applicationContext
            lifecycleScope.launch(Dispatchers.IO) {
                val tvMaze = com.frank.cleantvplayer.data.TvMazeEnricher.fetchGapFill(
                    ctx,
                    item.title,
                    item.description,
                    item.posterUrl
                )
                val lang = if (com.frank.cleantvplayer.util.FallbackPreferences.isThaiSubtitlesEnabled(ctx)) "th-TH" else "en-US"
                val tmdb = if (tvMaze?.summary.isNullOrBlank()) {
                    com.frank.cleantvplayer.data.TmdbByokEnricher.fetchGapFill(
                        ctx,
                        item.title,
                        language = lang,
                        providerOverview = item.description,
                        providerPosterUrl = item.posterUrl
                    )
                } else null
                val summary = tvMaze?.summary ?: tmdb?.overview
                val fallbackPoster = if (item.posterUrl.isNullOrBlank() && item.backdropUrl.isNullOrBlank()) {
                    tmdb?.posterUrl ?: tvMaze?.imageUrl
                } else null
                if (!summary.isNullOrBlank() || !fallbackPoster.isNullOrBlank()) {
                    withContext(Dispatchers.Main) {
                        if (isAdded && !isDetached) {
                            if (!summary.isNullOrBlank() && item.description.isNullOrBlank()) {
                                detailsOverview.item = item.copy(description = summary)
                                rowsAdapter.notifyArrayItemRangeChanged(0, 1)
                            }
                            if (!fallbackPoster.isNullOrBlank()) {
                                Glide.with(this@VideoDetailsFragment)
                                    .asBitmap()
                                    .load(fallbackPoster)
                                    .override(548, 822)
                                    .centerCrop()
                                    .into(object : CustomTarget<Bitmap>() {
                                        override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                                            if (isAdded && !isDetached) {
                                                detailsOverview.setImageBitmap(requireContext(), resource)
                                                rowsAdapter.notifyArrayItemRangeChanged(0, 1)
                                            }
                                        }
                                        override fun onLoadCleared(placeholder: android.graphics.drawable.Drawable?) {}
                                    })
                            }
                        }
                    }
                }
            }
        }

        val posterUrl = item.posterUrl ?: item.backdropUrl
        if (!posterUrl.isNullOrBlank()) {
            val userAgent = ProviderConfig.load(requireContext()).userAgent
            val model: Any = if (posterUrl.startsWith("http://", ignoreCase = true) || posterUrl.startsWith("https://", ignoreCase = true)) {
                GlideUrl(posterUrl, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
            } else {
                posterUrl
            }
            Glide.with(this)
                .asBitmap()
                .load(model)
                .override(548, 822)
                .centerCrop()
                .into(object : CustomTarget<Bitmap>() {
                    override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                        detailsOverview.setImageBitmap(requireContext(), resource)
                        rowsAdapter.notifyArrayItemRangeChanged(0, rowsAdapter.size())
                    }

                    override fun onLoadCleared(placeholder: android.graphics.drawable.Drawable?) {}
                })
        }

        rowPresenter.onActionClickedListener = androidx.leanback.widget.OnActionClickedListener { action ->
            val itemId = getItemId()
            val repo = PlaybackPositionRepository.getInstance(requireContext())
            when (action.id) {
                ACTION_PLAY -> {
                    val isSeries = item.type.equals("SERIES", ignoreCase = true)
                    val sId = item.streamId ?: -1
                    val (targetSeason, targetEpisode) = if (isSeries && sId > 0) {
                        val cachedDetails = com.frank.cleantvplayer.data.SeriesDetailsCache.getAllowStale(requireContext(), sId)
                        val resolved = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                            .resolveSeriesActionTarget(
                                details = cachedDetails,
                                positionsForSeries = repo.getPositionsForSeries(sId),
                                explicitSeason = item.seasonNumber,
                                explicitEpisode = item.episodeNumber
                            )
                        resolved.season to resolved.episode
                    } else item.seasonNumber to item.episodeNumber
                    val targetMediaId = if (isSeries && sId > 0 && targetSeason != null && targetEpisode != null &&
                        targetSeason >= 0 && targetEpisode >= 0 &&
                        !com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.isSuspectDefaultS1E1(
                            item.title, targetSeason, targetEpisode
                        )
                    ) {
                        com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                            sId, targetSeason, targetEpisode
                        )
                    } else itemId
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        if (!isSeries) {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        }
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, sId)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, targetMediaId)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, item.type == "LIVE")
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl ?: item.backdropUrl)
                        putExtra(PlaybackActivity.EXTRA_TMDB_ID, item.tmdbId)
                        putExtra(PlaybackActivity.EXTRA_IMDB_ID, item.imdbId)
                        com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                            this, item.type, item.title, targetSeason, targetEpisode
                        )
                    }
                    startActivity(intent)
                }
                ACTION_RESTART -> {
                    val isSeries = item.type.equals("SERIES", ignoreCase = true)
                    val sId = item.streamId ?: -1
                    val (targetSeason, targetEpisode, shouldClearSavedPosition) = if (isSeries && sId > 0) {
                        val cachedDetails = com.frank.cleantvplayer.data.SeriesDetailsCache.getAllowStale(requireContext(), sId)
                        val resolved = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                            .resolveSeriesActionTarget(
                                details = cachedDetails,
                                positionsForSeries = repo.getPositionsForSeries(sId),
                                explicitSeason = item.seasonNumber,
                                explicitEpisode = item.episodeNumber
                            )
                        val canClear = !resolved.isReplay && (
                            resolved.label.startsWith("▶ Resume") ||
                                resolved.label.startsWith("▶ Play Next")
                            )
                        Triple(resolved.season, resolved.episode, canClear)
                    } else if (isSeries) {
                        Triple(item.seasonNumber, item.episodeNumber, true)
                    } else Triple(null, null, true)
                    val targetMediaId = if (isSeries && sId > 0 && targetSeason != null && targetEpisode != null &&
                        targetSeason >= 0 && targetEpisode >= 0 &&
                        !com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.isSuspectDefaultS1E1(
                            item.title, targetSeason, targetEpisode
                        )
                    ) {
                        com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                            sId, targetSeason, targetEpisode
                        )
                    } else itemId
                    if (shouldClearSavedPosition) {
                        repo.clearCanonicalAndLegacy(sId, targetMediaId)
                    }
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        if (!isSeries) {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        }
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, sId)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, targetMediaId)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, item.type == "LIVE")
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl ?: item.backdropUrl)
                        putExtra(PlaybackActivity.EXTRA_RESTART, true)
                        putExtra(PlaybackActivity.EXTRA_TMDB_ID, item.tmdbId)
                        putExtra(PlaybackActivity.EXTRA_IMDB_ID, item.imdbId)
                        com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                            this, item.type, item.title, targetSeason, targetEpisode
                        )
                    }
                    startActivity(intent)
                }
                ACTION_RECORD -> {
                    DvrScheduler.showScheduleDialog(
                        requireActivity(),
                        item.title,
                        item.streamUrl,
                        item.streamId ?: -1,
                        item.type == "LIVE"
                    )
                }
                ACTION_FAVORITE -> {
                    val token = AuthRepository(requireContext()).token
                    val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext())
                    val nowFav = favRepo.toggleFavorite(item, token)
                    android.widget.Toast.makeText(
                        requireContext(),
                        if (nowFav) "Added to Favorites" else "Removed from Favorites",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    updateActions()
                }
                ACTION_PLAY_EXTERNAL -> {
                    launchExternalPlayer(item)
                }
                ACTION_TRAILER -> {
                    val tUrl = playableTrailerUrl
                    if (!tUrl.isNullOrBlank()) {
                        val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, tUrl)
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
                ACTION_DOWNLOAD -> {
                    startVodDownload(
                        title = item.title,
                        streamId = item.streamId ?: -1,
                        mediaType = "MOVIE",
                        season = 1,
                        episode = 1,
                        fallbackUrl = item.streamUrl
                    )
                }
                ACTION_AUTOPLAY -> {
                    val seriesKey = item.streamId?.takeIf { it > 0 }?.toString()
                        ?: itemId.takeIf { it.isNotBlank() }
                    if (seriesKey != null) {
                        val nowOn = com.frank.cleantvplayer.util.AutoplayPreferences.toggleAutoplay(requireContext(), seriesKey)
                        android.widget.Toast.makeText(
                            requireContext(),
                            if (nowOn) "Autoplay Episodes: ON" else "Autoplay Episodes: OFF",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        updateActions()
                    }
                }
                ACTION_CLEAR_CACHE -> {
                    val ctx = requireContext()
                    lifecycleScope.launch {
                        val freed = com.frank.cleantvplayer.util.CacheClearHelper.clearTitleCache(ctx)
                        val freedStr = com.frank.cleantvplayer.util.CacheClearHelper.formatBytes(freed)
                        android.widget.Toast.makeText(ctx, "Cleared cache: $freedStr freed", android.widget.Toast.LENGTH_SHORT).show()
                        updateActions()
                    }
                }
            }
        }

        rowsAdapter.add(detailsOverview)

        // Item click handler for Episode cards in seasons rows
        onItemViewClickedListener = androidx.leanback.widget.OnItemViewClickedListener { _, clickedItem, _, _ ->
            if (clickedItem is EpisodeDetail) {
                val options = arrayOf("Play Episode", "Download Episode")
                android.app.AlertDialog.Builder(requireContext())
                    .setTitle(clickedItem.displayTitle)
                    .setItems(options) { _, which ->
                        if (which == 0) {
                            val sId = item.streamId ?: -1
                            val epMediaId = if (sId > 0) {
                                com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                                    sId, clickedItem.season, clickedItem.episodeNumber
                                )
                            } else {
                                com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                                    item.id, clickedItem.season, clickedItem.episodeNumber
                                )
                            }
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, sId)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_ID, epMediaId)
                                val epTitle = "${item.title} - S${clickedItem.season}E${clickedItem.episodeNumber}: ${clickedItem.name}"
                                putExtra(PlaybackActivity.EXTRA_TITLE, epTitle)
                                putExtra(PlaybackActivity.EXTRA_BASE_TITLE, item.title)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "SERIES")
                                putExtra(PlaybackActivity.EXTRA_POSTER_URL, clickedItem.cover ?: clickedItem.backdrop ?: item.posterUrl)
                                putExtra(PlaybackActivity.EXTRA_TMDB_ID, item.tmdbId)
                                putExtra(PlaybackActivity.EXTRA_IMDB_ID, item.imdbId)
                                com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                                    this, "SERIES", epTitle, clickedItem.season, clickedItem.episodeNumber
                                )
                                if (!clickedItem.hd.isNullOrBlank()) {
                                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, clickedItem.hd)
                                } else if (!clickedItem.sd.isNullOrBlank()) {
                                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, clickedItem.sd)
                                } else if (!clickedItem.uhd.isNullOrBlank()) {
                                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, clickedItem.uhd)
                                }
                            }
                            startActivity(intent)
                        } else {
                            startVodDownload(
                                title = "${item.title} - S${clickedItem.season}E${clickedItem.episodeNumber}",
                                streamId = item.streamId ?: -1,
                                mediaType = "SERIES",
                                season = clickedItem.season,
                                episode = clickedItem.episodeNumber,
                                fallbackUrl = clickedItem.hd ?: clickedItem.sd ?: clickedItem.uhd
                            )
                        }
                    }
                    .show()
            }
        }

        if (item.type.equals("SERIES", ignoreCase = true)) {
            loadSeriesSeasonsAndEpisodes(item)
        } else if (!item.isLive && (item.streamId ?: 0) > 0) {
            loadMovieTrailer(item.streamId!!)
        }
    }

    private fun loadMovieTrailer(movieId: Int) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val authRepo = AuthRepository(requireContext())
                val apiClient = MediaApiClient.getInstance(requireContext())
                val detail = apiClient.getMovieDetail(movieId, authRepo.token)
                val tUrl = detail?.trailer.toPlayableTrailerUrl()
                if (detail != null) {
                    withContext(Dispatchers.Main) {
                        if (isDetached || !isAdded) return@withContext
                        if (tUrl != null) {
                            playableTrailerUrl = tUrl
                            updateActions()
                        }
                        val current = mediaItem
                        if (current != null && ::detailsOverview.isInitialized) {
                            val updated = current.copy(
                                year = detail.releaseYear?.takeIf { it.isNotBlank() } ?: current.year,
                                imdb = detail.bestRating() ?: current.imdb,
                                description = detail.description?.takeIf { it.isNotBlank() } ?: current.description,
                                tmdbId = detail.tmdbId?.takeIf { it.isNotBlank() } ?: current.tmdbId,
                                imdbId = detail.imdbId?.takeIf { it.isNotBlank() } ?: current.imdbId
                            )
                            mediaItem = updated
                            detailsOverview.item = updated
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun loadSeriesSeasonsAndEpisodes(seriesItem: MediaItem) {
        val seriesCode = seriesItem.streamId ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val authRepo = AuthRepository(requireContext())
                val apiClient = MediaApiClient.getInstance(requireContext())
                val listSeason = apiClient.getSeriesDetails(seriesCode, authRepo.token)

                withContext(Dispatchers.Main) {
                    if (isDetached || !isAdded) return@withContext
                    if (listSeason != null && ::detailsOverview.isInitialized) {
                        val current = mediaItem ?: seriesItem
                        val resolvedOverview = listSeason.resolveOverview(current.description)
                        val updated = current.copy(
                            description = resolvedOverview,
                            tmdbId = listSeason.tmdbId?.takeIf { it.isNotBlank() } ?: current.tmdbId,
                            imdbId = listSeason.imdbId?.takeIf { it.isNotBlank() } ?: current.imdbId
                        )
                        mediaItem = updated
                        detailsOverview.item = updated
                        rowsAdapter.notifyArrayItemRangeChanged(0, 1)
                    } else if (::detailsOverview.isInitialized) {
                        val current = mediaItem ?: seriesItem
                        val resolvedOverview = com.frank.cleantvplayer.data.ListSeason().resolveOverview(current.description)
                        val updated = current.copy(description = resolvedOverview)
                        mediaItem = updated
                        detailsOverview.item = updated
                        rowsAdapter.notifyArrayItemRangeChanged(0, 1)
                    }
                    val tUrl = listSeason?.trailer.toPlayableTrailerUrl()
                    if (tUrl != null) {
                        playableTrailerUrl = tUrl
                        updateActions()
                    }
                    val seasons = listSeason?.seasons ?: emptyList()
                    val cardPresenter = CardPresenter(
                        onFavoriteToggle = { clicked, triggerView ->
                            if (clicked is EpisodeDetail) {
                                com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleMedia(
                                    context = requireContext(),
                                    item = seriesItem,
                                    labelOverride = "${seriesItem.title} (Series)",
                                    triggerView = triggerView
                                ) {
                                    updateActions()
                                }
                                true
                            } else {
                                false
                            }
                        }
                    )

                    val resolvedSeriesId = seriesItem.streamId ?: -1
                    val sorted = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                        .sortedSeasons(listSeason)
                    if (listSeason != null && resolvedSeriesId > 0) {
                        com.frank.cleantvplayer.data.SeriesDetailsCache.put(requireContext(), resolvedSeriesId, listSeason)
                    }
                    val cwSeason = if (resolvedSeriesId > 0) {
                        val posList = PlaybackPositionRepository.getInstance(requireContext())
                            .getPositionsForSeries(resolvedSeriesId)
                        com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                            .resolveSeriesActionTarget(
                                details = listSeason,
                                positionsForSeries = posList,
                                explicitSeason = seriesItem.seasonNumber,
                                explicitEpisode = seriesItem.episodeNumber
                            ).season
                    } else null
                    var cwRowIndex = -1
                    sorted.forEach { season ->
                        val seasonAdapter = ArrayObjectAdapter(cardPresenter)
                        season.episodes.forEach { episode ->
                            seasonAdapter.add(episode)
                        }
                        if (seasonAdapter.size() > 0) {
                            val headerTitle = if (season.seasonNumber == 0) "Specials" else "Season ${season.seasonNumber}"
                            val header = HeaderItem(season.seasonNumber.toLong(), headerTitle)
                            if (cwSeason != null && season.seasonNumber == cwSeason && cwRowIndex < 0) {
                                cwRowIndex = rowsAdapter.size()
                            }
                            rowsAdapter.add(ListRow(header, seasonAdapter))
                        }
                    }
                    if (cwRowIndex >= 0 && !userMovedDpadFocus) {
                        setSelectedPosition(cwRowIndex, true)
                    }
                    updateActions()
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    private fun launchExternalPlayer(item: MediaItem) {
        val sId = item.streamId
        if (!item.streamUrl.isNullOrBlank()) {
            startExternalIntent(item.streamUrl!!)
        } else if (sId != null && sId > 0) {
            val token = AuthRepository(requireContext()).token
            lifecycleScope.launch(Dispatchers.IO) {
                val client = MediaApiClient.getInstance(requireContext())
                val isSeries = item.type.equals("SERIES", ignoreCase = true)
                val (resolvedSeason, resolvedEpisode) = if (isSeries) {
                    val posRepo = PlaybackPositionRepository.getInstance(requireContext())
                    val authRepo = AuthRepository(requireContext())
                    val details = com.frank.cleantvplayer.data.SeriesDetailsCache.fetchWithRelogin(
                        context = requireContext(),
                        streamId = sId,
                        initialToken = token,
                        hasSavedCredentials = authRepo.hasSavedCredentials(),
                        login = {
                            val u = authRepo.getSavedUsername().orEmpty()
                            val p = authRepo.getSavedPassword().orEmpty()
                            if (u.isNotBlank() && p.isNotBlank()) authRepo.login(u, p).token.orEmpty() else ""
                        },
                        fetch = { tok -> client.getSeriesDetails(sId, tok) },
                        allowStaleFallback = true
                    )
                    val target = com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
                        .resolveSeriesActionTarget(
                            details = details,
                            positionsForSeries = posRepo.getPositionsForSeries(sId),
                            explicitSeason = item.seasonNumber,
                            explicitEpisode = item.episodeNumber
                        )
                    target.season to target.episode
                } else {
                    (item.seasonNumber ?: 1) to (item.episodeNumber ?: 1)
                }
                val links = client.getStreamLinks(
                    item.type,
                    sId,
                    token,
                    resolvedSeason,
                    resolvedEpisode
                )
                val resolvedUrl = links?.url ?: links?.hdLink ?: links?.sdLink ?: links?.uhdLink
                withContext(Dispatchers.Main) {
                    if (!resolvedUrl.isNullOrBlank()) {
                        startExternalIntent(resolvedUrl)
                    } else {
                        android.widget.Toast.makeText(requireContext(), "Unable to resolve stream URL", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else {
            android.widget.Toast.makeText(requireContext(), "Stream URL not available", android.widget.Toast.LENGTH_SHORT).show()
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
            android.widget.Toast.makeText(requireContext(), "No external video player installed", android.widget.Toast.LENGTH_SHORT).show()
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
            android.widget.Toast.makeText(requireContext(), "No downloadable stream available", android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val ctx = requireContext()
        val intent = Intent(ctx, com.frank.cleantvplayer.dvr.DvrRecorderService::class.java).apply {
            action = com.frank.cleantvplayer.dvr.DvrRecorderService.ACTION_START_DOWNLOAD
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_TITLE, title)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_STREAM_URL, fallbackUrl)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_STREAM_ID, streamId)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_MEDIA_TYPE, mediaType)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_SEASON, season)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_EPISODE, episode)
            putExtra(com.frank.cleantvplayer.dvr.DvrRecorderService.EXTRA_TOKEN, AuthRepository(ctx).token)
        }
        ContextCompat.startForegroundService(ctx, intent)
        android.widget.Toast.makeText(ctx, "Downloading starting…", android.widget.Toast.LENGTH_SHORT).show()
    }

    private class DetailsDescriptionPresenter : androidx.leanback.widget.AbstractDetailsDescriptionPresenter() {
        override fun onBindDescription(viewHolder: ViewHolder, item: Any) {
            val media = item as? MediaItem ?: return
            viewHolder.title.text = media.title
            val meta = media.formatMetadataText()
            viewHolder.subtitle.text = if (meta != null) "${media.type} • $meta" else "Type: ${media.type}"
            viewHolder.body.text = media.description ?: "No description available."
        }
    }
}
