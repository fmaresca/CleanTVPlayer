package com.frank.cleantvplayer.ui.phone

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ItemPhoneChannelBinding

class PhoneChannelAdapter(
    private val channels: MutableList<Channel> = mutableListOf(),
    private val onItemLongClick: ((Channel) -> Boolean)? = null,
    private val onChannelClick: (Channel) -> Unit
) : RecyclerView.Adapter<PhoneChannelAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemPhoneChannelBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemPhoneChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val channel = channels[position]
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(holder.itemView.context)
        val isFav = favRepo.isFavorite("LIVE", channel.id)
        holder.binding.tvChannelTitle.text = if (isFav) "★ ${channel.name}" else channel.name

        val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(channel)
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
                holder.binding.tvProgramName.text = "Guide unavailable"
                holder.binding.tvProgramName.setTextColor(
                    androidx.core.content.ContextCompat.getColor(holder.itemView.context, R.color.text_muted)
                )
            }
        }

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
            val isFav = favRepo.isFavorite("LIVE", channel.id)
            val options = arrayOf(
                "Play ${channel.name}",
                "Watch with another channel (Split Screen)",
                if (isFav) "Remove from Favorites" else "Add to Favorites"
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
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_IS_LIVE, true)
                                putExtra(com.frank.cleantvplayer.ui.PlaybackActivity.EXTRA_START_MULTIVIEW, true)
                            }
                            ctx.startActivity(intent)
                        }
                        2 -> {
                            val token = com.frank.cleantvplayer.data.AuthRepository(ctx).token
                            val nowFav = favRepo.toggleFavoriteChannel(channel, token)
                            notifyItemChanged(position)
                            android.widget.Toast.makeText(
                                ctx,
                                if (nowFav) "Added ${channel.name} to Favorites" else "Removed ${channel.name} from Favorites",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
                .show()
            true
        }
    }

    override fun getItemCount(): Int = channels.size

    fun updateChannels(newChannels: List<Channel>) {
        val oldList = channels.toList()
        val diff = androidx.recyclerview.widget.DiffUtil.calculateDiff(object : androidx.recyclerview.widget.DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newChannels.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition].id == newChannels[newItemPosition].id
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                oldList[oldItemPosition] == newChannels[newItemPosition]
            override fun getChangePayload(oldItemPosition: Int, newItemPosition: Int): Any? =
                if (oldList[oldItemPosition].id == newChannels[newItemPosition].id) PAYLOAD_REFRESH else null
        })
        channels.clear()
        channels.addAll(newChannels)
        diff.dispatchUpdatesTo(this)
    }

    companion object {
        private val PAYLOAD_REFRESH = Any()
    }
}
