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
        val isFav = favRepo.isFavorite(channel.id)
        holder.binding.tvChannelTitle.text = if (isFav) "★ ${channel.name}" else channel.name

        val currentProgram = channel.programs.firstOrNull()
        if (currentProgram != null) {
            holder.binding.tvProgramName.text = currentProgram.title
        } else {
            holder.binding.tvProgramName.text = "Now Airing"
        }

        val logoUrl = channel.logoUrl
        if (!logoUrl.isNullOrBlank()) {
            val userAgent = ProviderConfig.load(holder.itemView.context).userAgent
            val model: Any = if (logoUrl.startsWith("http://", ignoreCase = true) || logoUrl.startsWith("https://", ignoreCase = true)) {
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

        holder.itemView.setOnClickListener {
            onChannelClick(channel)
        }

        holder.itemView.setOnLongClickListener {
            if (onItemLongClick != null) {
                return@setOnLongClickListener onItemLongClick.invoke(channel)
            }
            val ctx = holder.itemView.context
            val isFav = favRepo.isFavorite(channel.id)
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
        channels.clear()
        channels.addAll(newChannels)
        notifyDataSetChanged()
    }
}
