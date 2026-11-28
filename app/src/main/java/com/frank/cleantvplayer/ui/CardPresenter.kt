package com.frank.cleantvplayer.ui

import android.content.Context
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
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.ProviderConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CardPresenter : Presenter() {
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
        cardView.isFocusable = true
        cardView.isFocusableInTouchMode = true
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
        when (item) {
            is MediaItem -> {
                cardView.titleText = item.title
                cardView.contentText = item.type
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
                cardView.titleText = item.name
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
                cardView.contentText = "$statusPrefix$dateStr • $sizeStr"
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
        }
    }

    override fun onUnbindViewHolder(viewHolder: ViewHolder) {
        val cardView = viewHolder.view as ImageCardView
        cardView.badgeImage = null
        cardView.mainImage = null
    }
}
