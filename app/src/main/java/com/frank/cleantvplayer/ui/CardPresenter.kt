package com.frank.cleantvplayer.ui

import android.content.Context
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.leanback.widget.ImageCardView
import androidx.leanback.widget.Presenter
import com.bumptech.glide.Glide
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.MediaItem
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

    override fun onBindViewHolder(viewHolder: ViewHolder, item: Any?) {
        val cardView = viewHolder.view as ImageCardView
        when (item) {
            is MediaItem -> {
                cardView.titleText = item.title
                cardView.contentText = item.type
                val imageUrl = item.posterUrl ?: item.backdropUrl
                if (!imageUrl.isNullOrBlank()) {
                    Glide.with(viewHolder.view.context)
                        .load(imageUrl)
                        .centerCrop()
                        .into(cardView.mainImageView)
                }
            }
            is Channel -> {
                cardView.titleText = item.name
                cardView.contentText = "Live TV Channel"
                if (!item.logoUrl.isNullOrBlank()) {
                    Glide.with(viewHolder.view.context)
                        .load(item.logoUrl)
                        .fitCenter()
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
                cardView.contentText = "$dateStr • $sizeStr"
            }
        }
    }

    override fun onUnbindViewHolder(viewHolder: ViewHolder) {
        val cardView = viewHolder.view as ImageCardView
        cardView.badgeImage = null
        cardView.mainImage = null
    }
}
