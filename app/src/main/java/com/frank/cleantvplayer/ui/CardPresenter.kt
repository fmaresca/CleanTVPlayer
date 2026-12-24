package com.frank.cleantvplayer.ui

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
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
import com.frank.cleantvplayer.util.DeviceModeManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class CardPresenter(
    private val onLongClick: ((Any?) -> Boolean)? = null,
    private val onFavoriteToggle: ((Any?, android.view.View) -> Boolean)? = null
) : Presenter() {

    private class CardViewHolder(view: ImageCardView) : ViewHolder(view) {
        var longPressFired: Boolean = false
    }

    override fun onCreateViewHolder(parent: ViewGroup): ViewHolder {
        val density = parent.resources.displayMetrics.density
        val cardView = object : ImageCardView(parent.context) {
            override fun setSelected(selected: Boolean) {
                super.setSelected(selected)
                val color = if (selected) {
                    ContextCompat.getColor(context, R.color.accent_gold)
                } else {
                    ContextCompat.getColor(context, R.color.card_background)
                }
                setInfoAreaBackgroundColor(color)
                val strokeColor = if (selected) {
                    ContextCompat.getColor(context, R.color.accent_gold)
                } else {
                    0x00000000
                }
                foreground = if (selected) {
                    android.graphics.drawable.GradientDrawable().apply {
                        setColor(0x00000000)
                        setStroke((3 * density).toInt(), strokeColor)
                        cornerRadius = 4 * density
                    }
                } else {
                    null
                }
            }
        }
        val isTv = DeviceModeManager.isTv(parent.context)
        cardView.isFocusable = true
        cardView.isFocusableInTouchMode = isTv
        cardView.setMainImageDimensions(313, 176)
        cardView.setInfoAreaBackgroundColor(ContextCompat.getColor(parent.context, R.color.card_background))
        return CardViewHolder(cardView)
    }

    private fun setCardPlaceholder(context: Context, cardView: ImageCardView) {
        Glide.with(context).clear(cardView.mainImageView)
        cardView.mainImageView.setImageDrawable(
            ColorDrawable(ContextCompat.getColor(context, R.color.card_background))
        )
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
        val cardHolder = viewHolder as? CardViewHolder
        cardHolder?.longPressFired = false
        val cardView = viewHolder.view as ImageCardView
        val context = viewHolder.view.context

        val isFavTarget = item is MediaItem || item is Channel || item is com.frank.cleantvplayer.data.ImportedChannel || item is EpisodeDetail
        val canDirectFav = isFavTarget && onFavoriteToggle != null
        val canContextMenu = when (item) {
            is DvrRecording, is MediaItem, is Channel, is com.frank.cleantvplayer.data.ImportedChannel, is PlaybackPosition -> onLongClick != null
            else -> false
        }

        if (canDirectFav) {
            cardView.setOnLongClickListener { view ->
                if (cardHolder?.longPressFired == true) return@setOnLongClickListener true
                cardHolder?.longPressFired = true
                onFavoriteToggle!!.invoke(item, view)
            }
        } else if (canContextMenu) {
            cardView.setOnLongClickListener { view ->
                view.isHapticFeedbackEnabled = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onLongClick!!.invoke(item)
            }
        } else {
            cardView.setOnLongClickListener(null)
        }

        if (canDirectFav || canContextMenu) {
            cardView.setOnKeyListener { view, keyCode, event ->
                if (canDirectFav && (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER)) {
                    when (event.action) {
                        KeyEvent.ACTION_DOWN -> {
                            if (event.repeatCount == 0) {
                                cardHolder?.longPressFired = false
                                event.startTracking()
                                false
                            } else if (event.isLongPress || (event.flags and KeyEvent.FLAG_LONG_PRESS) != 0 || event.repeatCount > 0) {
                                if (cardHolder?.longPressFired != true) {
                                    cardHolder?.longPressFired = true
                                    onFavoriteToggle!!.invoke(item, view)
                                }
                                true
                            } else {
                                cardHolder?.longPressFired == true
                            }
                        }
                        KeyEvent.ACTION_UP -> {
                            if (cardHolder?.longPressFired == true) {
                                cardHolder.longPressFired = false
                                true
                            } else {
                                false
                            }
                        }
                        else -> false
                    }
                } else if (canContextMenu && keyCode == KeyEvent.KEYCODE_MENU && event.action == KeyEvent.ACTION_DOWN) {
                    view.isHapticFeedbackEnabled = true
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    onLongClick!!.invoke(item)
                } else {
                    false
                }
            }
        } else {
            cardView.setOnKeyListener(null)
        }

        com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(cardView, false)

        when (item) {
            is MediaItem -> {
                val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(context)
                val isFav = favRepo.isFavorite(item.type, item.id)
                cardView.titleText = item.title
                val meta = item.formatMetadataText()
                cardView.contentText = if (meta != null) "${item.type} • $meta" else item.type
                com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(cardView, isFav)
                com.frank.cleantvplayer.util.FavoriteToggleHelper.applyAccessibility(cardView, item.title, isFav) {
                    onFavoriteToggle?.invoke(item, cardView)
                }
                val imageUrl = item.posterUrl ?: item.backdropUrl
                if (!imageUrl.isNullOrBlank()) {
                    Glide.with(context)
                        .load(toGlideModel(context, imageUrl))
                        .centerCrop()
                        .override(626, 352)
                        .placeholder(R.color.card_background)
                        .error(R.color.card_background)
                        .into(cardView.mainImageView)
                } else {
                    setCardPlaceholder(context, cardView)
                }
            }
            is Channel -> {
                val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(context)
                val isFav = favRepo.isFavorite("LIVE", item.id)
                val displayName = com.frank.cleantvplayer.data.EpgSanitizer.displayChannelName(item)
                val healthBadge = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.formatHealthBadge(item.streamUrl, item.name)
                cardView.titleText = displayName
                val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(item)
                val nowTitle = info.nowProgram?.title
                    ?: info.nextProgram?.let { "Next: ${it.title}" }
                    ?: "Guide unavailable"
                cardView.contentText = "$nowTitle$healthBadge"
                com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(cardView, isFav)
                com.frank.cleantvplayer.util.FavoriteToggleHelper.applyAccessibility(cardView, displayName, isFav) {
                    onFavoriteToggle?.invoke(item, cardView)
                }
                com.frank.cleantvplayer.util.ChannelLogoHelper.loadChannelLogo(
                    cardView.mainImageView,
                    item.logoUrl,
                    displayName
                )
            }
            is com.frank.cleantvplayer.data.ImportedChannel -> {
                val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(context)
                val isFav = favRepo.isFavorite("LIVE", item.id)
                val healthBadge = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.formatHealthBadge(item.streamUrl, item.name)
                cardView.titleText = item.name
                cardView.contentText = "Imported (${item.groupTitle})$healthBadge"
                com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(cardView, isFav)
                com.frank.cleantvplayer.util.FavoriteToggleHelper.applyAccessibility(cardView, item.name, isFav) {
                    onFavoriteToggle?.invoke(item, cardView)
                }
                com.frank.cleantvplayer.util.ChannelLogoHelper.loadChannelLogo(
                    cardView.mainImageView,
                    item.logoUrl,
                    item.name
                )
            }
            is EpisodeDetail -> {
                cardView.titleText = item.displayTitle
                cardView.contentText = item.runtime ?: "Episode ${item.episodeNumber}"
                val imageUrl = item.cover ?: item.backdrop
                if (!imageUrl.isNullOrBlank()) {
                    Glide.with(context)
                        .load(toGlideModel(context, imageUrl))
                        .centerCrop()
                        .override(626, 352)
                        .placeholder(R.color.card_background)
                        .error(R.color.card_background)
                        .into(cardView.mainImageView)
                } else {
                    setCardPlaceholder(context, cardView)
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
                cardView.mainImageView.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                cardView.mainImageView.setImageDrawable(
                    ContextCompat.getDrawable(context, R.drawable.ic_tv_recording)
                )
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
                        .override(626, 352)
                        .placeholder(R.color.card_background)
                        .error(R.color.card_background)
                        .into(cardView.mainImageView)
                } else {
                    setCardPlaceholder(context, cardView)
                }
            }
            is com.frank.cleantvplayer.data.LiveSearchResult -> {
                cardView.titleText = item.name
                cardView.contentText = if (item.isImported) "LIVE • IMPORTED (${item.category})" else "LIVE • ${item.category}"
                val logoUrl = item.channel?.logoUrl ?: item.importedChannel?.logoUrl
                com.frank.cleantvplayer.util.ChannelLogoHelper.loadChannelLogo(
                    cardView.mainImageView,
                    logoUrl,
                    item.name
                )
            }
            is RetryActionItem -> {
                cardView.titleText = "Retry"
                cardView.contentText = item.message
                cardView.mainImageView.setImageDrawable(null)
            }
            is com.frank.cleantvplayer.data.DvrSchedulerActionItem -> {
                cardView.titleText = "DVR Scheduler & Manager"
                cardView.contentText = "${item.activeCount} active • ${item.scheduledCount} scheduled • ${item.recordedCount} saved"
                cardView.mainImageView.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                cardView.mainImageView.setImageDrawable(
                    ContextCompat.getDrawable(context, R.drawable.ic_tv_dvr)
                )
            }
            is com.frank.cleantvplayer.data.FavoriteLiveManageActionItem -> {
                cardView.titleText = "+ Manage Favorite Channels"
                cardView.contentText = "${item.favoriteCount} favorite channel(s)"
                cardView.mainImageView.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                cardView.mainImageView.setImageDrawable(
                    ContextCompat.getDrawable(context, R.drawable.ic_tv_star)
                )
            }
            is com.frank.cleantvplayer.data.AllChannelsActionItem -> {
                cardView.titleText = item.label
                cardView.contentText = item.subtitle
                cardView.mainImageView.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                cardView.mainImageView.setImageDrawable(
                    ContextCompat.getDrawable(context, R.drawable.ic_all_channels_banner)
                )
            }
            is com.frank.cleantvplayer.data.CategorySearchActionItem -> {
                cardView.titleText = "🔍 Search ${item.label}"
                cardView.contentText = "Voice + Text"
                cardView.mainImageView.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                cardView.mainImageView.setImageDrawable(
                    ContextCompat.getDrawable(context, R.drawable.ic_tv_search)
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
        (viewHolder as? CardViewHolder)?.longPressFired = false
        val cardView = viewHolder.view as ImageCardView
        cardView.setOnLongClickListener(null)
        cardView.setOnKeyListener(null)
        com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(cardView, false)
        cardView.badgeImage = null
        cardView.mainImage = null
    }
}
