package com.frank.cleantvplayer.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ActivityEpgBinding
import com.frank.cleantvplayer.databinding.ItemEpgChannelBinding
import com.frank.cleantvplayer.dvr.DvrScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EpgActivity : FragmentActivity() {
    private lateinit var binding: ActivityEpgBinding
    private lateinit var apiClient: MediaApiClient
    private lateinit var authRepository: AuthRepository
    private val channelList = mutableListOf<Channel>()
    private lateinit var adapter: EpgAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val isTv = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) == android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        if (isTv) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        binding = ActivityEpgBinding.inflate(layoutInflater)
        setContentView(binding.root)

        apiClient = MediaApiClient.getInstance(this)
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
                val progTitle = currentProgram?.title ?: channel.name
                val remRepo = com.frank.cleantvplayer.data.ReminderRepository.getInstance(this)
                val isRem = remRepo.isReminderSet(channel.id, startEpoch)

                val options = arrayOf(
                    if (isRem) "Remove Reminder (⏰ Set)" else "Set Reminder (⏰ Remind Me)",
                    "Watch with another channel (Split Screen)",
                    "Schedule DVR Recording",
                    "Schedule Series Recording"
                )

                android.app.AlertDialog.Builder(this)
                    .setTitle(progTitle)
                    .setItems(options) { _, which ->
                        when (which) {
                            0 -> {
                                val remId = "${channel.id}_$startEpoch"
                                if (isRem) {
                                    remRepo.removeReminder(remId)
                                    android.widget.Toast.makeText(this, "Reminder removed", android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    remRepo.addReminder(
                                        com.frank.cleantvplayer.data.ReminderItem(
                                            id = remId,
                                            channelId = channel.id,
                                            channelName = channel.name,
                                            programTitle = progTitle,
                                            startEpochMs = startEpoch,
                                            endEpochMs = currentProgram?.endEpochMs ?: (startEpoch + 3600000L)
                                        )
                                    )
                                    android.widget.Toast.makeText(this, "Reminder set for $progTitle", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            }
                            1 -> {
                                val intent = Intent(this, PlaybackActivity::class.java).apply {
                                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                                    putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
                                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                                    putExtra(PlaybackActivity.EXTRA_START_MULTIVIEW, true)
                                }
                                startActivity(intent)
                            }
                            2 -> {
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
                            3 -> {
                                val seriesTimes = channel.programs
                                    .filter { it.title.equals(progTitle, ignoreCase = true) }
                                    .map { Pair(it.startEpochMs, (it.endEpochMs - it.startEpochMs).coerceAtLeast(1800000L)) }
                                val count = DvrScheduler.scheduleSeries(this, progTitle, channel.streamUrl, channel.streamId, seriesTimes)
                                android.widget.Toast.makeText(this, "Scheduled $count upcoming episode(s) for series: $progTitle", android.widget.Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )

        binding.rvEpgChannels.layoutManager = LinearLayoutManager(this)
        binding.rvEpgChannels.adapter = adapter

        loadChannels()
    }

    override fun onResume() {
        super.onResume()
        com.frank.cleantvplayer.util.ReminderNotificationManager.checkAndShowDueReminders(this)
    }

    private fun loadChannels() {
        lifecycleScope.launch(Dispatchers.IO) {
            val channels = apiClient.getLiveChannels(authRepository.token)
            withContext(Dispatchers.Main) {
                channelList.clear()
                channelList.addAll(channels)
                adapter.notifyDataSetChanged()

                if (channels.isEmpty()) {
                    binding.tvEmptyState.visibility = android.view.View.VISIBLE
                    binding.rvEpgChannels.visibility = android.view.View.GONE
                } else {
                    binding.tvEmptyState.visibility = android.view.View.GONE
                    binding.rvEpgChannels.visibility = android.view.View.VISIBLE
                }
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
            val inflater = LayoutInflater.from(parent.context)
            val binding = ItemEpgChannelBinding.inflate(inflater, parent, false)
            return ViewHolder(binding)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val channel = items[position]
            holder.binding.tvChannelName.text = channel.name

            val currentProgram = channel.programs.firstOrNull()
            if (currentProgram != null) {
                val startStr = formatTime(currentProgram.startEpochMs)
                val endStr = formatTime(currentProgram.endEpochMs)
                holder.binding.tvProgramTitle.text = currentProgram.title
                holder.binding.tvProgramTime.text = "$startStr - $endStr"
            } else {
                holder.binding.tvProgramTitle.text = "Live Stream"
                holder.binding.tvProgramTime.text = "Now Airing"
            }

            if (!channel.logoUrl.isNullOrBlank()) {
                val userAgent = ProviderConfig.load(holder.itemView.context).userAgent
                val model: Any = if (channel.logoUrl.startsWith("http://", ignoreCase = true) || channel.logoUrl.startsWith("https://", ignoreCase = true)) {
                    GlideUrl(channel.logoUrl, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
                } else {
                    channel.logoUrl
                }
                Glide.with(holder.itemView.context)
                    .load(model)
                    .placeholder(R.color.card_background)
                    .error(R.color.card_background)
                    .into(holder.binding.ivChannelLogo)
            }

            holder.binding.btnWatch.setOnClickListener {
                onChannelClick(channel)
            }

            holder.binding.btnRecord.setOnClickListener {
                onRecordClick(channel)
            }

            holder.itemView.setOnClickListener {
                onChannelClick(channel)
            }
        }

        override fun getItemCount(): Int = items.size

        private fun formatTime(epochMs: Long): String {
            val sdf = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            return sdf.format(java.util.Date(epochMs))
        }
    }
}
