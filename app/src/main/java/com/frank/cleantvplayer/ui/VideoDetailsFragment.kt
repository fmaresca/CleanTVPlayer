package com.frank.cleantvplayer.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.View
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
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.dvr.DvrScheduler

class VideoDetailsFragment : DetailsSupportFragment() {
    private var mediaItem: MediaItem? = null
    private lateinit var rowsAdapter: ArrayObjectAdapter
    private lateinit var detailsOverview: DetailsOverviewRow

    companion object {
        private const val ACTION_PLAY = 1L
        private const val ACTION_RECORD = 2L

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

        val actionsAdapter = ArrayObjectAdapter().apply {
            add(Action(ACTION_PLAY, "Play Now"))
            add(Action(ACTION_RECORD, "Record / Schedule DVR"))
        }
        detailsOverview.actionsAdapter = actionsAdapter

        val posterUrl = item.posterUrl ?: item.backdropUrl
        if (!posterUrl.isNullOrBlank()) {
            Glide.with(this)
                .asBitmap()
                .load(posterUrl)
                .centerCrop()
                .into(object : CustomTarget<Bitmap>() {
                    override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                        detailsOverview.setImageBitmap(requireContext(), resource)
                        rowsAdapter.notifyArrayItemRangeChanged(0, rowsAdapter.size())
                    }
                    override fun onLoadCleared(placeholder: Drawable?) {}
                })
        }

        rowsAdapter.add(detailsOverview)

        rowPresenter.onActionClickedListener = androidx.leanback.widget.OnActionClickedListener { action ->
            when (action.id) {
                ACTION_PLAY -> {
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId ?: -1)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, item.type.equals("LIVE", ignoreCase = true))
                    }
                    startActivity(intent)
                }
                ACTION_RECORD -> {
                    DvrScheduler.showScheduleDialog(
                        requireActivity(),
                        item.title,
                        item.streamUrl,
                        item.streamId ?: -1,
                        item.type.equals("LIVE", ignoreCase = true),
                        System.currentTimeMillis(),
                        item.durationMs ?: 3600000L
                    )
                }
            }
        }
    }

    class DetailsDescriptionPresenter : androidx.leanback.widget.AbstractDetailsDescriptionPresenter() {
        override fun onBindDescription(viewHolder: ViewHolder, item: Any) {
            val media = item as MediaItem
            viewHolder.title.text = media.title
            viewHolder.subtitle.text = media.type
            viewHolder.body.text = media.description ?: "No description available."
        }
    }
}
