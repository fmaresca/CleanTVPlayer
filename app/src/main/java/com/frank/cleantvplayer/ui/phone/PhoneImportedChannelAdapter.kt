package com.frank.cleantvplayer.ui.phone

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.ImportedChannel
import com.frank.cleantvplayer.databinding.ItemPhoneChannelBinding

class PhoneImportedChannelAdapter(
    private val channels: MutableList<ImportedChannel> = mutableListOf(),
    private val onItemLongClick: ((ImportedChannel) -> Boolean)? = null,
    private val onChannelClick: (ImportedChannel) -> Unit
) : RecyclerView.Adapter<PhoneImportedChannelAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemPhoneChannelBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemPhoneChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val channel = channels[position]
        val badgeText = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.formatHealthBadge(channel.streamUrl, channel.name)
        holder.binding.tvChannelTitle.text = channel.name
        holder.binding.tvProgramName.text = "Imported (${channel.groupTitle})$badgeText"

        com.frank.cleantvplayer.util.ChannelLogoHelper.loadChannelLogo(
            holder.binding.ivChannelLogo,
            channel.logoUrl,
            channel.name
        )

        holder.itemView.setOnClickListener {
            onChannelClick(channel)
        }

        holder.itemView.setOnLongClickListener {
            if (onItemLongClick != null) {
                return@setOnLongClickListener onItemLongClick.invoke(channel)
            }
            val ctx = holder.itemView.context
            val options = arrayOf(
                "Play ${channel.name}",
                "Watch with another channel (Split Screen)"
            )
            android.app.AlertDialog.Builder(ctx)
                .setTitle(channel.name)
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> onChannelClick(channel)
                        1 -> {
                            val intent = android.content.Intent(ctx, com.frank.cleantvplayer.ui.PlaybackActivity::class.java).apply {
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_TITLE, channel.name)
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_STREAM_ID, -1)
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_MEDIA_ID, channel.id)
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_IS_LIVE, true)
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_POSTER_URL, channel.logoUrl)
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_IS_IMPORTED, true)
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_START_MULTIVIEW, true)
                            }
                            ctx.startActivity(intent)
                        }
                    }
                }
                .show()
            true
        }
    }

    override fun getItemCount(): Int = channels.size

    fun updateChannels(newChannels: List<ImportedChannel>) {
        val oldList = channels.toList()
        val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newChannels.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition].id == newChannels[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition] == newChannels[newItemPosition]
        })
        channels.clear()
        channels.addAll(newChannels)
        diff.dispatchUpdatesTo(this)
    }
}
