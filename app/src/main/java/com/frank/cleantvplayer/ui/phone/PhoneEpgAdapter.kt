package com.frank.cleantvplayer.ui.phone

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgListItem
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ItemEpgHeaderBinding
import com.frank.cleantvplayer.databinding.ItemPhoneEpgRowBinding
import com.frank.cleantvplayer.ui.StickyHeaderItemDecoration
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhoneEpgAdapter(
    private val items: MutableList<EpgListItem> = mutableListOf(),
    private val onHeaderClick: (String) -> Unit,
    private val onWatchClick: (Channel) -> Unit,
    private val onRecordClick: (Channel) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>(), StickyHeaderItemDecoration.StickyHeaderAdapter {

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_CHANNEL = 1
    }

    class HeaderViewHolder(val binding: ItemEpgHeaderBinding) : RecyclerView.ViewHolder(binding.root)
    class ChannelViewHolder(val binding: ItemPhoneEpgRowBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemViewType(position: Int): Int = when (items[position]) {
        is EpgListItem.Header -> VIEW_TYPE_HEADER
        is EpgListItem.ChannelItem -> VIEW_TYPE_CHANNEL
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return if (viewType == VIEW_TYPE_HEADER) {
            HeaderViewHolder(ItemEpgHeaderBinding.inflate(inflater, parent, false))
        } else {
            ChannelViewHolder(ItemPhoneEpgRowBinding.inflate(inflater, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = items[position]) {
            is EpgListItem.Header -> {
                val h = holder as HeaderViewHolder
                h.binding.tvHeaderTitle.text = item.title
                h.binding.tvHeaderCount.text = "${item.count}"
                h.binding.tvHeaderChevron.text = if (item.isCollapsed) "▶" else "▼"
                h.itemView.setOnClickListener { onHeaderClick(item.title) }
            }
            is EpgListItem.ChannelItem -> {
                val h = holder as ChannelViewHolder
                val channel = item.channel
                h.binding.tvChannelName.text = channel.name

                val currentProgram = channel.programs.firstOrNull()
                if (currentProgram != null) {
                    val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
                    val start = sdf.format(Date(currentProgram.startEpochMs))
                    val end = sdf.format(Date(currentProgram.endEpochMs))
                    h.binding.tvProgramTitle.text = currentProgram.title
                    h.binding.tvProgramTime.text = "$start - $end"
                } else {
                    h.binding.tvProgramTitle.text = "Live Stream"
                    h.binding.tvProgramTime.text = "Now Airing"
                }

                val logoUrl = channel.logoUrl
                if (!logoUrl.isNullOrBlank()) {
                    val userAgent = ProviderConfig.load(h.itemView.context).userAgent
                    val model: Any = if (logoUrl.startsWith("http://", ignoreCase = true) || logoUrl.startsWith("https://", ignoreCase = true)) {
                        GlideUrl(logoUrl, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
                    } else {
                        logoUrl
                    }
                    Glide.with(h.itemView.context)
                        .load(model)
                        .placeholder(R.color.card_background)
                        .error(R.color.card_background)
                        .into(h.binding.ivChannelLogo)
                } else {
                    h.binding.ivChannelLogo.setImageResource(R.color.card_background)
                }

                h.binding.btnWatch.setOnClickListener { onWatchClick(channel) }
                h.binding.btnRecord.setOnClickListener { onRecordClick(channel) }
                h.itemView.setOnClickListener { onWatchClick(channel) }
            }
        }
    }

    override fun getItemCount(): Int = items.size

    fun updateItems(newItems: List<EpgListItem>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun isHeader(position: Int): Boolean {
        return position in items.indices && items[position] is EpgListItem.Header
    }

    override fun getHeaderPositionForItem(itemPosition: Int): Int {
        for (i in itemPosition downTo 0) {
            if (isHeader(i)) return i
        }
        return RecyclerView.NO_POSITION
    }

    override fun bindHeaderData(headerView: View, headerPosition: Int) {
        val item = items.getOrNull(headerPosition) as? EpgListItem.Header ?: return
        headerView.findViewById<TextView>(R.id.tvHeaderTitle)?.text = item.title
        headerView.findViewById<TextView>(R.id.tvHeaderCount)?.text = "${item.count}"
        headerView.findViewById<TextView>(R.id.tvHeaderChevron)?.text = if (item.isCollapsed) "▶" else "▼"
    }
}
