package com.frank.cleantvplayer.ui.phone

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.LiveSearchResult
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ItemPhoneChannelBinding

class PhoneLiveSearchAdapter(
    private val items: MutableList<LiveSearchResult> = mutableListOf(),
    private val onChannelClick: (LiveSearchResult) -> Unit
) : RecyclerView.Adapter<PhoneLiveSearchAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemPhoneChannelBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemPhoneChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        holder.binding.tvLiveIndicator.text = if (item.isImported) "LIVE • IMPORTED" else "LIVE"
        holder.binding.tvChannelTitle.text = item.name
        holder.binding.tvProgramName.text = item.category

        val logoUrl = item.channel?.logoUrl ?: item.importedChannel?.logoUrl
        if (!logoUrl.isNullOrBlank()) {
            val userAgent = ProviderConfig.load(holder.itemView.context).userAgent
            val model: Any = if (logoUrl.startsWith("http://", true) || logoUrl.startsWith("https://", true)) {
                GlideUrl(logoUrl, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
            } else {
                logoUrl
            }
            Glide.with(holder.itemView.context)
                .load(model)
                .placeholder(R.color.card_background)
                .error(R.color.card_background)
                .into(holder.binding.ivChannelLogo)
        } else {
            holder.binding.ivChannelLogo.setImageResource(R.color.card_background)
        }

        holder.itemView.setOnClickListener { onChannelClick(item) }
    }

    override fun getItemCount(): Int = items.size

    fun updateItems(newItems: List<LiveSearchResult>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }
}
