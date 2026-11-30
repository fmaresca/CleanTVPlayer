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
import com.frank.cleantvplayer.databinding.ItemPhoneEpgRowBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class PhoneEpgAdapter(
    private val channels: MutableList<Channel> = mutableListOf(),
    private val onWatchClick: (Channel) -> Unit,
    private val onRecordClick: (Channel) -> Unit
) : RecyclerView.Adapter<PhoneEpgAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemPhoneEpgRowBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemPhoneEpgRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val channel = channels[position]
        holder.binding.tvChannelName.text = channel.name

        val currentProgram = channel.programs.firstOrNull()
        if (currentProgram != null) {
            val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
            val start = sdf.format(Date(currentProgram.startEpochMs))
            val end = sdf.format(Date(currentProgram.endEpochMs))
            holder.binding.tvProgramTitle.text = currentProgram.title
            holder.binding.tvProgramTime.text = "$start - $end"
        } else {
            holder.binding.tvProgramTitle.text = "Live Stream"
            holder.binding.tvProgramTime.text = "Now Airing"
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

        holder.binding.btnWatch.setOnClickListener {
            onWatchClick(channel)
        }

        holder.binding.btnRecord.setOnClickListener {
            onRecordClick(channel)
        }

        holder.itemView.setOnClickListener {
            onWatchClick(channel)
        }
    }

    override fun getItemCount(): Int = channels.size

    fun updateChannels(newChannels: List<Channel>) {
        channels.clear()
        channels.addAll(newChannels)
        notifyDataSetChanged()
    }
}
