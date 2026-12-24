package com.frank.cleantvplayer.ui.phone

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ItemPhoneEpisodeBinding

class PhoneEpisodeAdapter(
    private val episodes: MutableList<EpisodeDetail> = mutableListOf(),
    private val onDownloadClick: ((EpisodeDetail) -> Unit)? = null,
    private val onEpisodeClick: (EpisodeDetail) -> Unit
) : RecyclerView.Adapter<PhoneEpisodeAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemPhoneEpisodeBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemPhoneEpisodeBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val episode = episodes[position]
        holder.binding.tvEpisodeNumberBadge.text = "E${episode.episodeNumber}"
        holder.binding.tvEpisodeTitle.text = episode.displayTitle

        if (!episode.description.isNullOrBlank()) {
            holder.binding.tvEpisodeOverview.text = episode.description
            holder.binding.tvEpisodeOverview.visibility = View.VISIBLE
        } else {
            holder.binding.tvEpisodeOverview.visibility = View.GONE
        }

        val thumbUrl = episode.cover ?: episode.backdrop
        if (!thumbUrl.isNullOrBlank()) {
            val userAgent = ProviderConfig.load(holder.itemView.context).userAgent
            val model: Any = if (thumbUrl.startsWith("http://", ignoreCase = true) || thumbUrl.startsWith("https://", ignoreCase = true)) {
                GlideUrl(thumbUrl, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
            } else {
                thumbUrl
            }
            Glide.with(holder.itemView.context)
                .load(model)
                .override(480, 270)
                .diskCacheStrategy(com.bumptech.glide.load.engine.DiskCacheStrategy.AUTOMATIC)
                .placeholder(R.color.card_background)
                .error(R.color.card_background)
                .into(holder.binding.ivEpisodeThumb)
        } else {
            holder.binding.ivEpisodeThumb.setImageResource(R.color.card_background)
        }

        holder.itemView.setOnClickListener {
            onEpisodeClick(episode)
        }

        holder.binding.btnDownloadEpisode.visibility = if (onDownloadClick != null) View.VISIBLE else View.GONE
        holder.binding.btnDownloadEpisode.setOnClickListener {
            onDownloadClick?.invoke(episode)
        }
    }

    override fun getItemCount(): Int = episodes.size

    fun updateEpisodes(newEpisodes: List<EpisodeDetail>) {
        val oldList = episodes.toList()
        val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newEpisodes.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition].episodeNumber == newEpisodes[newItemPosition].episodeNumber &&
                    oldList[oldItemPosition].displayTitle == newEpisodes[newItemPosition].displayTitle
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition] == newEpisodes[newItemPosition]
        })
        episodes.clear()
        episodes.addAll(newEpisodes)
        diff.dispatchUpdatesTo(this)
    }
}
