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
        val ch = item.channel
        if (ch != null) {
            val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(ch)
            val nowProg = info.nowProgram
            val nextProg = info.nextProgram
            val descHint = info.description.trim().take(80).takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
            when {
                nowProg != null -> {
                    holder.binding.tvProgramName.text = "${nowProg.title}$descHint"
                    holder.binding.tvProgramName.setTextColor(
                        androidx.core.content.ContextCompat.getColor(holder.itemView.context, R.color.text_white)
                    )
                }
                nextProg != null -> {
                    holder.binding.tvProgramName.text = "Next: ${nextProg.title}$descHint"
                    holder.binding.tvProgramName.setTextColor(
                        androidx.core.content.ContextCompat.getColor(holder.itemView.context, R.color.accent_gold)
                    )
                }
                else -> {
                    holder.binding.tvProgramName.text = item.category.ifBlank { "Guide unavailable" }
                    holder.binding.tvProgramName.setTextColor(
                        androidx.core.content.ContextCompat.getColor(holder.itemView.context, R.color.text_muted)
                    )
                }
            }
        } else {
            holder.binding.tvProgramName.text = item.category
        }

        val logoUrl = item.channel?.logoUrl ?: item.importedChannel?.logoUrl
        com.frank.cleantvplayer.util.ChannelLogoHelper.loadChannelLogo(
            holder.binding.ivChannelLogo,
            logoUrl,
            item.name
        )

        holder.itemView.setOnClickListener { onChannelClick(item) }
    }

    override fun getItemCount(): Int = items.size

    fun updateItems(newItems: List<LiveSearchResult>) {
        val oldList = items.toList()
        val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val o = oldList[oldItemPosition]
                val n = newItems[newItemPosition]
                return o.isImported == n.isImported && o.name == n.name &&
                    (o.channel?.id ?: o.importedChannel?.id) == (n.channel?.id ?: n.importedChannel?.id)
            }
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition] == newItems[newItemPosition]
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
    }
}
