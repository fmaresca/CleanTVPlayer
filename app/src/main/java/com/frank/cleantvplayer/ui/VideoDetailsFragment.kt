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
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.dvr.DvrScheduler

class VideoDetailsFragment : DetailsSupportFragment() {
    private var mediaItem: MediaItem? = null
    private lateinit var rowsAdapter: ArrayObjectAdapter
    private lateinit var detailsOverview: DetailsOverviewRow
    private lateinit var actionsAdapter: ArrayObjectAdapter

    companion object {
        private const val ACTION_PLAY = 1L
        private const val ACTION_RECORD = 2L
        private const val ACTION_RESTART = 3L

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
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId ?: -1)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, itemId)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, item.type == "LIVE")
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl ?: item.backdropUrl)
                    }
                    startActivity(intent)
                }
                ACTION_RESTART -> {
                    repo.clearPosition(itemId)
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId ?: -1)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, itemId)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, item.type == "LIVE")
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl ?: item.backdropUrl)
                        putExtra(PlaybackActivity.EXTRA_RESTART, true)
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
            }
        }

        rowsAdapter.add(detailsOverview)
    }

    private class DetailsDescriptionPresenter : androidx.leanback.widget.AbstractDetailsDescriptionPresenter() {
        override fun onBindDescription(viewHolder: ViewHolder, item: Any) {
            val media = item as? MediaItem ?: return
            viewHolder.title.text = media.title
            viewHolder.subtitle.text = "Type: ${media.type}"
            viewHolder.body.text = media.description ?: "No description available."
        }
    }
}
