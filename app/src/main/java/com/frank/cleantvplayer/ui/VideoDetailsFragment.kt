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
    }

    override fun onResume() {
        super.onResume()
        updateActions()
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
        val pos = repo.getPosition(itemId)
        val hasResume = pos != null && pos.positionMs > 0 && !pos.isWatched

        if (hasResume) {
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
        val isFav = favRepo.isFavorite(itemId)
        actionsAdapter.add(Action(ACTION_FAVORITE, if (isFav) "★ Remove Favorite" else "☆ Add to Favorites"))
        if (!mediaItem?.type.equals("LIVE", ignoreCase = true)) {
            val wlRepo = com.frank.cleantvplayer.data.WatchLaterRepository.getInstance(requireContext())
            val isWl = wlRepo.isWatchLater(itemId)
            actionsAdapter.add(Action(ACTION_WATCH_LATER, if (isWl) "✓ In Watch Later" else "+ Watch Later"))
        }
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
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        if (!isSeries) {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        }
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId ?: -1)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, itemId)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, item.type == "LIVE")
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl ?: item.backdropUrl)
                        if (isSeries && item.seasonNumber != null && item.episodeNumber != null) {
                            putExtra(PlaybackActivity.EXTRA_SEASON, item.seasonNumber)
                            putExtra(PlaybackActivity.EXTRA_EPISODE, item.episodeNumber)
                        }
                    }
                    startActivity(intent)
                }
                ACTION_RESTART -> {
                    repo.clearPosition(itemId)
                    val isSeries = item.type.equals("SERIES", ignoreCase = true)
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        if (!isSeries) {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        }
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId ?: -1)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, itemId)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, item.type == "LIVE")
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl ?: item.backdropUrl)
                        putExtra(PlaybackActivity.EXTRA_RESTART, true)
                        if (isSeries && item.seasonNumber != null && item.episodeNumber != null) {
                            putExtra(PlaybackActivity.EXTRA_SEASON, item.seasonNumber)
                            putExtra(PlaybackActivity.EXTRA_EPISODE, item.episodeNumber)
                        }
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
                ACTION_WATCH_LATER -> {
                    val wlRepo = com.frank.cleantvplayer.data.WatchLaterRepository.getInstance(requireContext())
                    val nowAdded = wlRepo.toggle(item)
                    android.widget.Toast.makeText(
                        requireContext(),
                        if (nowAdded) "Added to Watch Later" else "Removed from Watch Later",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                    updateActions()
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
                            val epMediaId = if (clickedItem.episodeId > 0) clickedItem.episodeId.toString() else "${item.id}_s${clickedItem.season}e${clickedItem.episodeNumber}"
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId ?: -1)
                                putExtra(PlaybackActivity.EXTRA_SEASON, clickedItem.season)
                                putExtra(PlaybackActivity.EXTRA_EPISODE, clickedItem.episodeNumber)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_ID, epMediaId)
                                putExtra(PlaybackActivity.EXTRA_TITLE, "${item.title} - S${clickedItem.season}E${clickedItem.episodeNumber}: ${clickedItem.name}")
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "SERIES")
                                putExtra(PlaybackActivity.EXTRA_POSTER_URL, clickedItem.cover ?: clickedItem.backdrop ?: item.posterUrl)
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
                                description = detail.description?.takeIf { it.isNotBlank() } ?: current.description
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
                    val tUrl = listSeason?.trailer.toPlayableTrailerUrl()
                    if (tUrl != null) {
                        playableTrailerUrl = tUrl
                        updateActions()
                    }
                    val seasons = listSeason?.seasons ?: emptyList()
                    val cardPresenter = CardPresenter()

                    seasons.sortedBy { it.seasonNumber }.forEach { season ->
                        val seasonAdapter = ArrayObjectAdapter(cardPresenter)
                        season.episodes.sortedBy { it.episodeNumber }.forEach { episode ->
                            seasonAdapter.add(episode.copy(season = season.seasonNumber))
                        }
                        if (seasonAdapter.size() > 0) {
                            val header = HeaderItem(season.seasonNumber.toLong(), "Season ${season.seasonNumber}")
                            rowsAdapter.add(ListRow(header, seasonAdapter))
                        }
                    }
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
                val links = client.getStreamLinks(
                    item.type,
                    sId,
                    token,
                    item.seasonNumber ?: 1,
                    item.episodeNumber ?: 1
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
