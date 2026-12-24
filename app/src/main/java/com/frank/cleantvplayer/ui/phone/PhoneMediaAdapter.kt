package com.frank.cleantvplayer.ui.phone

import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ItemPhoneCardBinding

class PhoneMediaAdapter(
    private val items: MutableList<MediaItem> = mutableListOf(),
    private val isWide: Boolean = false,
    private val onItemLongClick: ((MediaItem) -> Boolean)? = null,
    private val onItemClick: (MediaItem) -> Unit
) : RecyclerView.Adapter<PhoneMediaAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemPhoneCardBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemPhoneCardBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val density = holder.itemView.context.resources.displayMetrics.density

        // Adjust dimensions for wide vs portrait
        val widthPx = ((if (isWide) 180 else 120) * density).toInt()
        val heightPx = ((if (isWide) 105 else 175) * density).toInt()

        val rootLp = holder.binding.root.layoutParams
        if (rootLp != null && (rootLp.width != widthPx || rootLp.height != heightPx)) {
            rootLp.width = widthPx
            rootLp.height = heightPx
            holder.binding.root.layoutParams = rootLp
        }

        // Title overlaid in white at top of poster
        holder.binding.tvCardTitle.text = item.title

        // Blue episode strip at bottom (e.g. S13E8)
        if (item.episodeNumber != null) {
            val sNum = item.seasonNumber ?: 1
            holder.binding.tvEpisodeStrip.text = "S${sNum}E${item.episodeNumber}"
            holder.binding.tvEpisodeStrip.visibility = View.VISIBLE
        } else {
            holder.binding.tvEpisodeStrip.visibility = View.GONE
        }

        // Black recency pill at top (real publishedAt timestamp), or year/rating metadata if present
        val recency = formatRecency(item.publishedAt)
        val meta = if (recency == null) item.formatMetadataText() else null
        if (recency != null) {
            holder.binding.tvBadge.text = recency
            holder.binding.tvBadge.visibility = View.VISIBLE
        } else if (meta != null) {
            holder.binding.tvBadge.text = meta
            holder.binding.tvBadge.visibility = View.VISIBLE
        } else {
            holder.binding.tvBadge.visibility = View.GONE
        }

        // Resume progress if duration and playback position available
        val duration = item.durationMs ?: 0L
        val resumePos = item.resumePositionMs ?: 0L
        if (duration > 0 && resumePos > 0) {
            holder.binding.pbResumeProgress.visibility = View.VISIBLE
            holder.binding.pbResumeProgress.max = 100
            holder.binding.pbResumeProgress.progress = ((resumePos * 100) / duration).toInt().coerceIn(1, 99)
        } else {
            holder.binding.pbResumeProgress.visibility = View.GONE
        }

        // Load image with User-Agent header (prefer backdrop for wide cards)
        val imageUrl = if (isWide) (item.backdropUrl ?: item.posterUrl) else (item.posterUrl ?: item.backdropUrl)
        if (!imageUrl.isNullOrBlank()) {
            val userAgent = ProviderConfig.load(holder.itemView.context).userAgent
            val model: Any = if (imageUrl.startsWith("http://", ignoreCase = true) || imageUrl.startsWith("https://", ignoreCase = true)) {
                GlideUrl(imageUrl, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
            } else {
                imageUrl
            }
            Glide.with(holder.itemView.context)
                .load(model)
                .override(if (isWide) 640 else 360, if (isWide) 360 else 540)
                .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.AUTOMATIC)
                .placeholder(R.color.card_background)
                .error(R.color.card_background)
                .into(holder.binding.ivPoster)
        } else {
            holder.binding.ivPoster.setImageResource(R.color.card_background)
        }

        holder.itemView.setOnClickListener {
            onItemClick(item)
        }
        if (onItemLongClick != null) {
            holder.itemView.setOnLongClickListener { view ->
                view.isHapticFeedbackEnabled = true
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                onItemLongClick.invoke(item)
            }
        } else {
            holder.itemView.setOnLongClickListener(null)
        }
    }

    override fun getItemCount(): Int = items.size

    fun updateItems(newItems: List<MediaItem>) {
        val oldList = items.toList()
        val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition].id == newItems[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition] == newItems[newItemPosition]
            override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int): Any? =
                if (oldList[oldItemPosition].id == newItems[newItemPosition].id) PAYLOAD_REFRESH else null
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }

    fun removeItemById(id: String): Int {
        val idx = items.indexOfFirst { it.id == id }
        if (idx >= 0) {
            items.removeAt(idx)
            notifyItemRemoved(idx)
        }
        return items.size
    }

    companion object {
        private val PAYLOAD_REFRESH = Any()
        private val isoFormatThreadLocal = object : ThreadLocal<java.text.SimpleDateFormat>() {
            override fun initialValue(): java.text.SimpleDateFormat =
                java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US).apply {
                    timeZone = java.util.TimeZone.getTimeZone("UTC")
                }
        }

        fun formatRecency(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            try {
                val now = System.currentTimeMillis()
                val epochMs = when {
                    raw.all { it.isDigit() } -> {
                        val num = raw.toLong()
                        if (num < 10000000000L) num * 1000L else num
                    }
                    else -> {
                        isoFormatThreadLocal.get()?.parse(raw)?.time ?: return null
                    }
                }
                val diffSec = (now - epochMs) / 1000
                if (diffSec < 0) return "JUST NOW"
                val diffMin = diffSec / 60
                val diffHours = diffMin / 60
                val diffDays = diffHours / 24
                return when {
                    diffMin < 60 -> "${diffMin.coerceAtLeast(1)} MIN AGO"
                    diffHours < 24 -> "$diffHours HOUR${if (diffHours > 1) "S" else ""} AGO"
                    diffDays < 7 -> "$diffDays DAY${if (diffDays > 1) "S" else ""} AGO"
                    else -> "${diffDays / 7} WEEK${if (diffDays / 7 > 1) "S" else ""} AGO"
                }
            } catch (_: Exception) {
                return null
            }
        }
    }
}
