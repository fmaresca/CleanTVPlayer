package com.frank.cleantvplayer.ui.phone

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.EpgGroup
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.databinding.ActivityPhoneEpgBinding
import com.frank.cleantvplayer.dvr.DvrScheduler
import com.frank.cleantvplayer.ui.PlaybackActivity
import com.frank.cleantvplayer.ui.StickyHeaderItemDecoration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhoneEpgActivity : FragmentActivity() {
    private lateinit var binding: ActivityPhoneEpgBinding
    private lateinit var apiClient: MediaApiClient
    private lateinit var authRepository: AuthRepository
    private lateinit var epgAdapter: PhoneEpgAdapter
    private var groupedChannels: List<EpgGroup> = emptyList()
    private val collapsedHeaders = mutableSetOf<String>()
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
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        binding = ActivityPhoneEpgBinding.inflate(layoutInflater)
        setContentView(binding.root)

        apiClient = MediaApiClient.getInstance(this)
        authRepository = AuthRepository(this)

        binding.btnEpgBack.setOnClickListener { finish() }
        binding.btnPhoneEpgDvr.setOnClickListener {
            startActivity(Intent(this, com.frank.cleantvplayer.ui.DvrSchedulerActivity::class.java))
        }

        epgAdapter = PhoneEpgAdapter(
            onHeaderClick = { headerTitle ->
                if (!collapsedHeaders.add(headerTitle)) {
                    collapsedHeaders.remove(headerTitle)
                }
                epgAdapter.updateItems(EpgCategoryHelper.flattenGroups(groupedChannels, collapsedHeaders))
            },
            onWatchClick = { channel ->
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
                                    Toast.makeText(this, "Reminder removed", Toast.LENGTH_SHORT).show()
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
                                    Toast.makeText(this, "Reminder set for $progTitle", Toast.LENGTH_SHORT).show()
                                }
                            }
                            1 -> {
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
                            2 -> {
                                val seriesTimes = channel.programs
                                    .filter { it.title.equals(progTitle, ignoreCase = true) }
                                    .map { Pair(it.startEpochMs, (it.endEpochMs - it.startEpochMs).coerceAtLeast(1800000L)) }
                                val count = DvrScheduler.scheduleSeries(this, progTitle, channel.streamUrl, channel.streamId, seriesTimes)
                                if (count > 0) {
                                    Toast.makeText(this, "Scheduled $count upcoming episode(s) for series: $progTitle", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        )

        binding.rvPhoneEpg.layoutManager = LinearLayoutManager(this)
        binding.rvPhoneEpg.adapter = epgAdapter
        binding.rvPhoneEpg.addItemDecoration(StickyHeaderItemDecoration(epgAdapter))

        loadLiveChannels()
    }

    override fun onResume() {
        super.onResume()
        com.frank.cleantvplayer.util.ReminderNotificationManager.checkAndShowDueReminders(this)
        if (groupedChannels.isNotEmpty()) {
            loadLiveChannels()
        }
    }

    private fun loadLiveChannels() {
        binding.pbEpgLoading.visibility = View.VISIBLE
        binding.tvEpgEmpty.visibility = View.GONE

        lifecycleScope.launch(Dispatchers.IO) {
            val groups = EpgCategoryHelper.loadGroupedChannels(this@PhoneEpgActivity, apiClient, authRepository.token)
            val flattened = EpgCategoryHelper.flattenGroups(groups, collapsedHeaders)
            withContext(Dispatchers.Main) {
                binding.pbEpgLoading.visibility = View.GONE
                groupedChannels = groups
                epgAdapter.updateItems(flattened)

                if (groups.isEmpty()) {
                    val netErr = (apiClient.diagnosticsMap["getLiveChannels"]?.lastStatusCode ?: 200) !in 200..299
                    binding.tvEpgEmpty.text = if (netErr) {
                        "Couldn't load channels — check connection (Tap to retry)"
                    } else {
                        "No channels available."
                    }
                    binding.tvEpgEmpty.setOnClickListener { loadLiveChannels() }
                    binding.tvEpgEmpty.visibility = View.VISIBLE
                } else {
                    binding.tvEpgEmpty.visibility = View.GONE
                }
            }
        }
    }
}
