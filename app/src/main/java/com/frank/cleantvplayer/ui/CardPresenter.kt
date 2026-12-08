package com.frank.cleantvplayer.ui

import android.content.Context
import android.content.res.Configuration
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.leanback.widget.ImageCardView
import androidx.leanback.widget.Presenter
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.data.RetryActionItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CardPresenter(
    private val onLongClick: ((Any?) -> Boolean)? = null
) : Presenter() {
    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val cardView = object : ImageCardView(parent.context) {
            override fun setSelected(selected: Boolean) {
                super.setSelected(selected)
                val color = if (selected) {
                    ContextCompat.getColor(context, R.color.accent_gold)
                } else {
                    ContextCompat.getColor(context, R.color.card_background)
                }
                setInfoAreaBackgroundColor(color)
            }
        }
        val isTv = (parent.context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        cardView.isFocusable = true
        cardView.isFocusableInTouchMode = isTv
        cardView.setMainImageDimensions(313, 176)
        cardView.setInfoAreaBackgroundColor(ContextCompat.getColor(parent.context, R.color.card_background))
        return ViewHolder(cardView)
    }

    private fun toGlideModel(context: Context, url: String): Any {
        val userAgent = ProviderConfig.load(context).userAgent
        return if (url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)) {
            GlideUrl(url, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
        } else {
            url
        }
    }

    override fun onBindViewHolder(viewHolder: ViewHolder, item: Any?) {
        val cardView = viewHolder.view as ImageCardView
        val context = viewHolder.view.context

        val canLongClick = when (item) {
            is DvrRecording, is MediaItem, is Channel, is com.frank.cleantvplayer.data.ImportedChannel, is PlaybackPosition -> onLongClick != null
            else -> false
        }
        if (canLongClick) {
            cardView.setOnLongClickListener { onLongClick!!.invoke(item) }
        } else {
            cardView.setOnLongClickListener(null)
        }

        when (item) {
            is MediaItem -> {
                val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(context)
                val isFav = favRepo.isFavorite(item.id)
                cardView.titleText = if (isFav) "★ ${item.title}" else item.title
                val meta = item.formatMetadataText()
                cardView.contentText = if (meta != null) "${item.type} • $meta" else item.type
                val imageUrl = item.posterUrl ?: item.backdropUrl
                if (!imageUrl.isNullOrBlank()) {
                    Glide.with(context)
                        .load(toGlideModel(context, imageUrl))
                        .centerCrop()
                        .placeholder(R.color.card_background)
                        .error(R.color.card_background)
                        .into(cardView.mainImageView)
                }
            }
            is Channel -> {
                val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(context)
                val isFav = favRepo.isFavorite(item.id)
                cardView.titleText = if (isFav) "★ ${item.name}" else item.name
                cardView.contentText = "Live TV Channel"
                if (!item.logoUrl.isNullOrBlank()) {
                    Glide.with(context)
                        .load(toGlideModel(context, item.logoUrl))
                        .fitCenter()
                        .placeholder(R.color.card_background)
                        .error(R.color.card_background)
                        .into(cardView.mainImageView)
                }
            }
            is com.frank.cleantvplayer.data.ImportedChannel -> {
                cardView.titleText = item.name
                cardView.contentText = "Imported (${item.groupTitle})"
                if (!item.logoUrl.isNullOrBlank()) {
                    Glide.with(context)
                        .load(toGlideModel(context, item.logoUrl))
                        .fitCenter()
                        .placeholder(R.color.card_background)
                        .error(R.color.card_background)
                        .into(cardView.mainImageView)
                } else {
                    cardView.mainImageView.setImageDrawable(null)
                }
            }
            is EpisodeDetail -> {
                cardView.titleText = item.displayTitle
                cardView.contentText = item.runtime ?: "Episode ${item.episodeNumber}"
                val imageUrl = item.cover ?: item.backdrop
                if (!imageUrl.isNullOrBlank()) {
                    Glide.with(context)
                        .load(toGlideModel(context, imageUrl))
                        .centerCrop()
                        .placeholder(R.color.card_background)
                        .error(R.color.card_background)
                        .into(cardView.mainImageView)
                }
            }
            is DvrRecording -> {
                cardView.titleText = item.title
                val dateStr = SimpleDateFormat("MMM dd, yyyy HH:mm", Locale.getDefault()).format(Date(item.timestamp))
                val file = java.io.File(item.filePath)
                val sizeStr = if (file.exists()) {
                    val bytes = file.length()
                    when {
                        bytes >= 1024 * 1024 * 1024 -> String.format(Locale.US, "%.1f GB", bytes.toDouble() / (1024 * 1024 * 1024))
                        bytes >= 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1024 * 1024))
                        bytes >= 1024 -> "${bytes / 1024} KB"
                        else -> "$bytes B"
                    }
                } else {
                    "File pending"
                }
                val repo = PlaybackPositionRepository.getInstance(viewHolder.view.context)
                val pos = repo.getPosition(item.id)
                val statusPrefix = when {
                    pos?.isWatched == true -> "✓ Watched • "
                    pos != null && pos.positionMs > 0 && pos.durationMs > 0 -> {
                        val pct = (pos.positionMs * 100 / pos.durationMs).coerceIn(1, 99)
                        "$pct% • "
                    }
                    else -> ""
                }
                val sourcePrefix = if (item.source == "DOWNLOADED") {
                    "Downloaded${item.quality?.let { " ($it)" } ?: ""} • "
                } else ""
                cardView.contentText = "$sourcePrefix$statusPrefix$dateStr • $sizeStr"
            }
            is PlaybackPosition -> {
                cardView.titleText = item.title
                val remainingMins = if (item.durationMs > item.positionMs) {
                    ((item.durationMs - item.positionMs) / 60000).coerceAtLeast(1)
                } else {
                    1
                }
                val pct = if (item.durationMs > 0) {
                    (item.positionMs * 100 / item.durationMs).coerceIn(1, 99)
                } else {
                    0
                }
                cardView.contentText = if (pct > 0) {
                    "$pct% • ${remainingMins}m remaining"
                } else {
                    "${item.type} • ${remainingMins}m remaining"
                }
                if (!item.posterUrl.isNullOrBlank()) {
                    Glide.with(context)
                        .load(toGlideModel(context, item.posterUrl))
                        .centerCrop()
                        .placeholder(R.color.card_background)
                        .error(R.color.card_background)
                        .into(cardView.mainImageView)
                }
            }
            is com.frank.cleantvplayer.data.LiveSearchResult -> {
                cardView.titleText = item.name
                cardView.contentText = if (item.isImported) "LIVE • IMPORTED (${item.category})" else "LIVE • ${item.category}"
                val logoUrl = item.channel?.logoUrl ?: item.importedChannel?.logoUrl
                if (!logoUrl.isNullOrBlank()) {
                    Glide.with(context)
                        .load(toGlideModel(context, logoUrl))
                        .fitCenter()
                        .placeholder(R.color.card_background)
                        .error(R.color.card_background)
                        .into(cardView.mainImageView)
                } else {
                    cardView.mainImageView.setImageDrawable(null)
                }
            }
            is RetryActionItem -> {
                cardView.titleText = "Retry"
                cardView.contentText = item.message
                cardView.mainImageView.setImageDrawable(null)
            }
            is com.frank.cleantvplayer.data.DvrSchedulerActionItem -> {
                cardView.titleText = "DVR Scheduler & Manager"
                cardView.contentText = "${item.activeCount} active • ${item.scheduledCount} scheduled • ${item.recordedCount} saved"
                cardView.mainImageView.setImageDrawable(
                    ContextCompat.getDrawable(context, android.R.drawable.ic_menu_my_calendar)
                )
            }
            is String -> {
                cardView.titleText = item
                cardView.contentText = ""
                cardView.mainImageView.setImageDrawable(null)
            }
        }
    }

    override fun onUnbindViewHolder(viewHolder: ViewHolder) {
        val cardView = viewHolder.view as ImageCardView
        cardView.badgeImage = null
        cardView.mainImage = null
    }
}
