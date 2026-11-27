package com.frank.cleantvplayer.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.databinding.ActivityEpgBinding
import com.frank.cleantvplayer.databinding.ItemEpgChannelBinding
import com.frank.cleantvplayer.dvr.DvrScheduler
import kotlinx.coroutines.launch

class EpgActivity : AppCompatActivity() {
    private lateinit var binding: ActivityEpgBinding
    private lateinit var apiClient: MediaApiClient
    private lateinit var authRepository: AuthRepository
    private val channelList = mutableListOf<Channel>()
    private lateinit var adapter: EpgAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEpgBinding.inflate(layoutInflater)
        setContentView(binding.root)

        apiClient = MediaApiClient(this)
        authRepository = AuthRepository(this)

        adapter = EpgAdapter(channelList,
            onChannelClick = { channel ->
                val intent = Intent(this, PlaybackActivity::class.java).apply {
                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                    putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                }
                startActivity(intent)
            },
            onRecordClick = { channel ->
                val currentProgram = channel.programs.firstOrNull()
                val startEpoch = currentProgram?.startEpochMs ?: System.currentTimeMillis()
                val duration = if (currentProgram != null && currentProgram.endEpochMs > startEpoch) {
                    currentProgram.endEpochMs - startEpoch
                } else {
                    3600000L
                }

                DvrScheduler.showScheduleDialog(
                    this,
                    channel.name + (currentProgram?.let { " - ${it.title}" } ?: ""),
                    channel.streamUrl,
                    channel.streamId,
                    true,
                    startEpoch,
                    duration
                )
            }
        )

        binding.rvEpgChannels.layoutManager = LinearLayoutManager(this)
        binding.rvEpgChannels.adapter = adapter

        loadChannels()
    }

    private fun loadChannels() {
        lifecycleScope.launch {
            val result = apiClient.getLiveChannels(authRepository.token)
            result.onSuccess { channels ->
                channelList.clear()
                channelList.addAll(channels)
                adapter.notifyDataSetChanged()
            }
        }
    }

    class EpgAdapter(
        private val items: List<Channel>,
        private val onChannelClick: (Channel) -> Unit,
        private val onRecordClick: (Channel) -> Unit
    ) : RecyclerView.Adapter<EpgAdapter.ViewHolder>() {

        class ViewHolder(val binding: ItemEpgChannelBinding) : RecyclerView.ViewHolder(binding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val binding = ItemEpgChannelBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val channel = items[position]
            holder.binding.tvChannelName.text = channel.name

            val currentProg = channel.programs.firstOrNull()
            holder.binding.tvCurrentProgram.text = currentProg?.let {
                "Now: ${it.title}"
            } ?: "Live Broadcast"

            if (!channel.logoUrl.isNullOrBlank()) {
                Glide.with(holder.itemView.context)
                    .load(channel.logoUrl)
                    .fitCenter()
                    .into(holder.binding.ivChannelLogo)
            }

            holder.itemView.setOnClickListener { onChannelClick(channel) }
            holder.itemView.setOnLongClickListener {
                onRecordClick(channel)
                true
            }
            holder.binding.btnEpgRecord.setOnClickListener { onRecordClick(channel) }
        }

        override fun getItemCount(): Int = items.size
    }
}
