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
        private val PAYLOAD_REFRESH = Any()
        private val timeFormatThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
        }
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
                val showCounts = com.frank.cleantvplayer.util.PlayerUxPreferences.isShowGroupCounts(h.itemView.context)
                h.binding.tvHeaderTitle.text = item.title
                h.binding.tvHeaderCount.text = if (showCounts) "${item.count}" else ""
                h.binding.tvHeaderCount.visibility = if (showCounts) View.VISIBLE else View.GONE
                h.binding.tvHeaderChevron.text = if (item.isCollapsed) "▶" else "▼"
                h.itemView.setOnClickListener { onHeaderClick(item.title) }
            }
            is EpgListItem.ChannelItem -> {
                val h = holder as ChannelViewHolder
                val channel = item.channel
                val ctx = h.itemView.context
                val isFav = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(ctx).isFavorite("LIVE", channel.id)
                val displayName = com.frank.cleantvplayer.data.EpgSanitizer.displayChannelName(channel)
                h.binding.tvChannelName.text = if (isFav) "★ $displayName" else displayName

                val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(channel)
                val currentProgram = info.nowProgram
                val descHint = info.description.trim().take(90).takeIf { it.isNotBlank() }?.let { " — $it" }.orEmpty()
                if (currentProgram != null) {
                    h.binding.tvProgramTitle.text = "${currentProgram.title}$descHint"
                    h.binding.tvProgramTitle.setTextColor(android.graphics.Color.WHITE)
                    h.binding.tvProgramTitle.setTypeface(null, android.graphics.Typeface.BOLD)
                    if (currentProgram.startEpochMs <= 0L ||
                        currentProgram.endEpochMs <= 0L ||
                        currentProgram.endEpochMs <= currentProgram.startEpochMs
                    ) {
                        if (currentProgram.title.trimStart().startsWith("Live", ignoreCase = true)) {
                            h.binding.tvProgramTime.visibility = View.GONE
                        } else {
                            h.binding.tvProgramTime.text = "Live"
                            h.binding.tvProgramTime.visibility = View.VISIBLE
                        }
                    } else {
                        val sdf = timeFormatThreadLocal.get()!!
                        sdf.timeZone = java.util.TimeZone.getDefault()
                        val start = sdf.format(Date(currentProgram.startEpochMs))
                        val end = sdf.format(Date(currentProgram.endEpochMs))
                        h.binding.tvProgramTime.text = "$start - $end"
                        h.binding.tvProgramTime.visibility = View.VISIBLE
                    }
                } else if (info.nextProgram != null) {
                    val next = info.nextProgram
                    h.binding.tvProgramTitle.text = "Next: ${next.title}$descHint"
                    h.binding.tvProgramTitle.setTextColor(android.graphics.Color.parseColor("#E9BE4F"))
                    h.binding.tvProgramTitle.setTypeface(null, android.graphics.Typeface.NORMAL)
                    h.binding.tvProgramTime.text = if (next.startEpochMs > 0L) {
                        timeFormatThreadLocal.get()!!.apply {
                            timeZone = java.util.TimeZone.getDefault()
                        }.format(Date(next.startEpochMs))
                    } else ""
                    h.binding.tvProgramTime.visibility = if (next.startEpochMs > 0L) View.VISIBLE else View.GONE
                } else {
                    h.binding.tvProgramTitle.text = "Guide unavailable"
                    h.binding.tvProgramTitle.setTextColor(android.graphics.Color.parseColor("#8E9AAF"))
                    h.binding.tvProgramTitle.setTypeface(null, android.graphics.Typeface.ITALIC)
                    h.binding.tvProgramTime.text = "Guide unavailable"
                    h.binding.tvProgramTime.visibility = View.VISIBLE
                }

                com.frank.cleantvplayer.util.ChannelLogoHelper.loadChannelLogo(
                    h.binding.ivChannelLogo,
                    channel.logoUrl,
                    displayName
                )

                h.binding.btnWatch.setOnClickListener { onWatchClick(channel) }
                h.binding.btnRecord.setOnClickListener { onRecordClick(channel) }
                h.itemView.setOnClickListener { onWatchClick(channel) }
                h.itemView.setOnLongClickListener { view ->
                    val isFavNow = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(ctx).isFavorite("LIVE", channel.id)
                    android.app.AlertDialog.Builder(ctx)
                        .setTitle(displayName)
                        .setItems(
                            arrayOf(
                                if (isFavNow) "Remove from Favorites" else "Add to Favorites",
                                "Fix Channel Match / Logo"
                            )
                        ) { _, which ->
                            when (which) {
                                0 -> com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleChannel(ctx, channel, view) {
                                    val pos = h.bindingAdapterPosition
                                    if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos)
                                }
                                1 -> com.frank.cleantvplayer.ui.ChannelMatchDialogHelper.show(ctx, channel.name) {
                                    val pos = h.bindingAdapterPosition
                                    if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos)
                                }
                            }
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                    true
                }
            }
        }
    }

    override fun getItemCount(): Int = items.size

    fun updateItems(newItems: List<EpgListItem>) {
        val oldList = items.toList()
        val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val o = oldList[oldItemPosition]
                val n = newItems[newItemPosition]
                return when {
                    o is EpgListItem.Header && n is EpgListItem.Header -> o.title == n.title
                    o is EpgListItem.ChannelItem && n is EpgListItem.ChannelItem -> o.channel.id == n.channel.id
                    else -> false
                }
            }
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition] == newItems[newItemPosition]
            override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int): Any? =
                if (areItemsTheSame(oldItemPosition, newItemPosition)) PAYLOAD_REFRESH else null
        })
        items.clear()
        items.addAll(newItems)
        diff.dispatchUpdatesTo(this)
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
        val showCounts = com.frank.cleantvplayer.util.PlayerUxPreferences.isShowGroupCounts(headerView.context)
        headerView.findViewById<TextView>(R.id.tvHeaderTitle)?.text = item.title
        headerView.findViewById<TextView>(R.id.tvHeaderCount)?.apply {
            text = if (showCounts) "${item.count}" else ""
            visibility = if (showCounts) View.VISIBLE else View.GONE
        }
        headerView.findViewById<TextView>(R.id.tvHeaderChevron)?.text = if (item.isCollapsed) "▶" else "▼"
    }
}
