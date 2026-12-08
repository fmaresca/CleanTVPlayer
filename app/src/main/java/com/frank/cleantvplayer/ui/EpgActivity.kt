package com.frank.cleantvplayer.ui

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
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
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.EpgGroup
import com.frank.cleantvplayer.data.EpgListItem
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ActivityEpgBinding
import com.frank.cleantvplayer.databinding.ItemEpgChannelBinding
import com.frank.cleantvplayer.databinding.ItemEpgHeaderBinding
import com.frank.cleantvplayer.dvr.DvrScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class EpgActivity : FragmentActivity() {
    private lateinit var binding: ActivityEpgBinding
    private lateinit var apiClient: MediaApiClient
    private lateinit var authRepository: AuthRepository
    private val epgItems = mutableListOf<EpgListItem>()
    private var groupedChannels: List<EpgGroup> = emptyList()
    private val collapsedHeaders = mutableSetOf<String>()
    private lateinit var adapter: EpgAdapter
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (!granted && !isFinishing && !isDestroyed) {
                android.app.AlertDialog.Builder(this)
                    .setTitle("Notifications Disabled")
                    .setMessage("EPG reminders will still appear inside the app, or you can enable system notifications in Settings.")
                    .setPositiveButton("Open Settings") { _, _ ->
                        try {
                            val intent = Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, packageName)
                            }
                            startActivity(intent)
                        } catch (_: Exception) {}
                    }
                    .setNegativeButton("OK", null)
                    .show()
            }
        }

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

        binding.btnEpgDvrSchedule.setOnClickListener {
            startActivity(Intent(this, DvrSchedulerActivity::class.java))
        }

        adapter = EpgAdapter(epgItems,
            onHeaderClick = { headerTitle ->
                if (!collapsedHeaders.add(headerTitle)) {
                    collapsedHeaders.remove(headerTitle)
                }
                epgItems.clear()
                epgItems.addAll(EpgCategoryHelper.flattenGroups(groupedChannels, collapsedHeaders))
                adapter.notifyDataSetChanged()
            },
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
                                    com.frank.cleantvplayer.util.ReminderNotificationManager.cancelReminderAlarm(this, remId)
                                    android.widget.Toast.makeText(this, "Reminder removed", android.widget.Toast.LENGTH_SHORT).show()
                                } else {
                                    val remItem = com.frank.cleantvplayer.data.ReminderItem(
                                        id = remId,
                                        channelId = channel.id,
                                        channelName = channel.name,
                                        programTitle = progTitle,
                                        startEpochMs = startEpoch,
                                        endEpochMs = currentProgram?.endEpochMs ?: (startEpoch + 3600000L)
                                    )
                                    remRepo.addReminder(remItem)
                                    com.frank.cleantvplayer.util.ReminderNotificationManager.scheduleReminderAlarm(this, remItem)
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        com.frank.cleantvplayer.util.ReminderNotificationManager.shouldRequestNotificationPermission(this)
                                    ) {
                                        com.frank.cleantvplayer.util.ReminderNotificationManager.markNotificationPermissionAsked(this)
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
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
                                if (count > 0) {
                                    android.widget.Toast.makeText(this, "Scheduled $count upcoming episode(s) for series: $progTitle", android.widget.Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )

        binding.rvEpgChannels.layoutManager = LinearLayoutManager(this)
        binding.rvEpgChannels.adapter = adapter
        binding.rvEpgChannels.addItemDecoration(StickyHeaderItemDecoration(adapter))

        loadChannels()
    }

    override fun onResume() {
        super.onResume()
        com.frank.cleantvplayer.util.ReminderNotificationManager.checkAndShowDueReminders(this)
        if (groupedChannels.isNotEmpty()) {
            loadChannels()
        }
    }

    private fun loadChannels() {
        lifecycleScope.launch(Dispatchers.IO) {
            val groups = EpgCategoryHelper.loadGroupedChannels(this@EpgActivity, apiClient, authRepository.token)
            val flattened = EpgCategoryHelper.flattenGroups(groups, collapsedHeaders)
            withContext(Dispatchers.Main) {
                groupedChannels = groups
                epgItems.clear()
                epgItems.addAll(flattened)
                adapter.notifyDataSetChanged()

                if (groups.isEmpty()) {
                    val netErr = (apiClient.diagnosticsMap["getLiveChannels"]?.lastStatusCode ?: 200) !in 200..299
                    binding.tvEmptyState.text = if (netErr) {
                        "Couldn't load channels — check connection\n(Tap to retry)"
                    } else {
                        "No channels available."
                    }
                    binding.tvEmptyState.setOnClickListener { loadChannels() }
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
        private val items: List<EpgListItem>,
        private val onHeaderClick: (String) -> Unit,
        private val onChannelClick: (Channel) -> Unit,
        private val onRecordClick: (Channel) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>(), StickyHeaderItemDecoration.StickyHeaderAdapter {

        companion object {
            private const val VIEW_TYPE_HEADER = 0
            private const val VIEW_TYPE_CHANNEL = 1
        }

        class HeaderViewHolder(val binding: ItemEpgHeaderBinding) : RecyclerView.ViewHolder(binding.root)
        class ViewHolder(val binding: ItemEpgChannelBinding) : RecyclerView.ViewHolder(binding.root)

        override fun getItemViewType(position: Int): Int = when (items[position]) {
            is EpgListItem.Header -> VIEW_TYPE_HEADER
            is EpgListItem.ChannelItem -> VIEW_TYPE_CHANNEL
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == VIEW_TYPE_HEADER) {
                HeaderViewHolder(ItemEpgHeaderBinding.inflate(inflater, parent, false))
            } else {
                ViewHolder(ItemEpgChannelBinding.inflate(inflater, parent, false))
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
                    val h = holder as ViewHolder
                    val channel = item.channel
                    h.binding.tvChannelName.text = channel.name

                    val currentProgram = channel.programs.firstOrNull()
                    if (currentProgram != null) {
                        val startStr = formatTime(currentProgram.startEpochMs)
                        val endStr = formatTime(currentProgram.endEpochMs)
                        h.binding.tvProgramTitle.text = currentProgram.title
                        h.binding.tvProgramTime.text = "$startStr - $endStr"
                    } else {
                        h.binding.tvProgramTitle.text = "Live Stream"
                        h.binding.tvProgramTime.text = "Now Airing"
                    }

                    if (!channel.logoUrl.isNullOrBlank()) {
                        val userAgent = ProviderConfig.load(h.itemView.context).userAgent
                        val model: Any = if (channel.logoUrl.startsWith("http://", ignoreCase = true) || channel.logoUrl.startsWith("https://", ignoreCase = true)) {
                            GlideUrl(channel.logoUrl, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
                        } else {
                            channel.logoUrl
                        }
                        Glide.with(h.itemView.context)
                            .load(model)
                            .placeholder(R.color.card_background)
                            .error(R.color.card_background)
                            .into(h.binding.ivChannelLogo)
                    }

                    h.binding.btnWatch.setOnClickListener { onChannelClick(channel) }
                    h.binding.btnRecord.setOnClickListener { onRecordClick(channel) }
                    h.itemView.setOnClickListener { onChannelClick(channel) }
                }
            }
        }

        override fun getItemCount(): Int = items.size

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

        private fun formatTime(epochMs: Long): String {
            val sdf = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            return sdf.format(java.util.Date(epochMs))
        }
    }
}
