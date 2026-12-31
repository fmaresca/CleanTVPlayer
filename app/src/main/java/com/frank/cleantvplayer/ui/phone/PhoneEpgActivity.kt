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
    private var showFavoritesOnly = false
    private var categoryFilter: String? = null
    private var currentSearchQuery = ""
    private val voiceSearchLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val spoken = com.frank.cleantvplayer.ui.search.VoiceSearchHelper.extractQuery(result)
            if (spoken != null) {
                binding.phoneEpgSearchBar.setQueryText(spoken, triggerSearch = true, isSubmit = true)
            } else {
                binding.phoneEpgSearchBar.focusSearchInput()
            }
        }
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
        appliedLowVisionMode = com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.isLowVisionModeEnabled(this)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        binding = ActivityPhoneEpgBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val rootGroup = binding.root as? android.view.ViewGroup
        com.frank.cleantvplayer.util.WindowInsetsHelper.applyEdgeToEdge(
            this,
            binding.root,
            rootGroup?.getChildAt(0),
            binding.rvPhoneEpg
        )

        apiClient = MediaApiClient.getInstance(this)
        authRepository = AuthRepository(this)
        categoryFilter = intent.getStringExtra(com.frank.cleantvplayer.ui.EpgActivity.EXTRA_CATEGORY_FILTER)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
        if (categoryFilter != null) {
            binding.tvPhoneEpgTitle.text = "Live TV — $categoryFilter"
        }

        binding.btnEpgBack.setOnClickListener { finish() }
        binding.btnPhoneEpgDvr.setOnClickListener {
            startActivity(Intent(this, com.frank.cleantvplayer.ui.DvrSchedulerActivity::class.java))
        }
        binding.btnPhoneEpgFavorites.setOnClickListener {
            showFavoritesOnly = !showFavoritesOnly
            updateFavoritesFilterButton()
            applyEpgFilter()
        }
        updateFavoritesFilterButton()

        binding.phoneEpgSearchBar.configure(
            categoryLabel = "Live TV",
            historyScopeKey = "epg_live",
            hintText = "🔍 Search Live TV (city, callsign, program, #)...",
            allowEverythingScope = true,
            quickChips = listOf("New York", "Los Angeles", "News", "Sports", "Local")
        )
        binding.phoneEpgSearchBar.onVoiceRequested = { prompt ->
            com.frank.cleantvplayer.ui.search.VoiceSearchHelper.launch(
                this,
                voiceSearchLauncher,
                prompt,
                binding.phoneEpgSearchBar.etQuery
            )
        }
        binding.phoneEpgSearchBar.onQueryChanged = { query, scope, _ ->
            if (scope == com.frank.cleantvplayer.ui.search.CategorySearchBarView.SearchScope.EVERYTHING && query.isNotBlank()) {
                startActivity(
                    com.frank.cleantvplayer.ui.search.ScopedSearchActivity.createIntent(
                        this,
                        com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_EVERYTHING,
                        query
                    )
                )
                binding.phoneEpgSearchBar.setScope(com.frank.cleantvplayer.ui.search.CategorySearchBarView.SearchScope.THIS_CATEGORY)
            } else {
                currentSearchQuery = query
                applyEpgFilter()
            }
        }
        binding.phoneEpgSearchBar.onBackCleared = {
            currentSearchQuery = ""
            applyEpgFilter()
        }
        intent.getStringExtra(com.frank.cleantvplayer.ui.EpgActivity.EXTRA_INITIAL_SEARCH_QUERY)
            ?.trim()?.takeIf { it.isNotBlank() }?.let { initial ->
                currentSearchQuery = initial
                binding.phoneEpgSearchBar.setQueryText(initial, triggerSearch = false, isSubmit = false)
            }
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.phoneEpgSearchBar.handleBackPress()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })

        epgAdapter = PhoneEpgAdapter(
            onHeaderClick = { headerTitle ->
                if (!collapsedHeaders.add(headerTitle)) {
                    collapsedHeaders.remove(headerTitle)
                }
                applyEpgFilter()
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
                    "Schedule Series Recording",
                    "Fix Channel Match / Logo",
                    "Add to Custom Group..."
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
                            3 -> {
                                com.frank.cleantvplayer.ui.ChannelMatchDialogHelper.show(this, channel.name) {
                                    if (epgAdapter.itemCount > 0) epgAdapter.notifyItemRangeChanged(0, epgAdapter.itemCount)
                                }
                            }
                            4 -> {
                                com.frank.cleantvplayer.data.CustomChannelGroupsStore.showAssignChannelDialog(
                                    activity = this,
                                    channelTitle = channel.name,
                                    streamId = channel.streamId,
                                    streamUrl = channel.streamUrl
                                )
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
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this).addChangeListener(favoritesChangeListener)
    }

    override fun onDestroy() {
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this).removeChangeListener(favoritesChangeListener)
        super.onDestroy()
    }

    private val favoritesChangeListener: () -> Unit = {
        if (!isFinishing && !isDestroyed && ::epgAdapter.isInitialized && epgAdapter.itemCount > 0) {
            epgAdapter.notifyItemRangeChanged(0, epgAdapter.itemCount)
        }
    }

    private var appliedLowVisionMode: Boolean = false

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.wrapContext(newBase))
    }

    override fun onResume() {
        super.onResume()
        if (com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.isLowVisionModeEnabled(this) != appliedLowVisionMode) {
            recreate()
            return
        }
        com.frank.cleantvplayer.util.ReminderNotificationManager.checkAndShowDueReminders(this)
        if (groupedChannels.isEmpty() || com.frank.cleantvplayer.data.EpgCategoryHelper.isStale()) {
            loadLiveChannels()
        }
    }

    private fun updateFavoritesFilterButton() {
        val gold = androidx.core.content.ContextCompat.getColor(this, com.frank.cleantvplayer.R.color.accent_gold)
        val dark = androidx.core.content.ContextCompat.getColor(this, com.frank.cleantvplayer.R.color.background_dark)
        val cardBg = androidx.core.content.ContextCompat.getColor(this, com.frank.cleantvplayer.R.color.card_background)
        val white = androidx.core.content.ContextCompat.getColor(this, com.frank.cleantvplayer.R.color.text_white)
        binding.btnPhoneEpgFavorites.backgroundTintList = android.content.res.ColorStateList.valueOf(
            if (showFavoritesOnly) gold else cardBg
        )
        binding.btnPhoneEpgFavorites.setTextColor(if (showFavoritesOnly) dark else white)
    }

    private fun applyEpgFilter() {
        if (!::binding.isInitialized || !::epgAdapter.isInitialized) return
        val allUnique = groupedChannels.flatMap { it.channels }.distinctBy { it.id }
        val customGroups = com.frank.cleantvplayer.data.CustomChannelGroupsStore.toEpgGroups(this, allUnique)
        val sportsMode = com.frank.cleantvplayer.data.LiveSportsHelper.isSportsModeEnabled(this)
        val mergedGroups = if (customGroups.isEmpty()) groupedChannels else customGroups + groupedChannels
        val baseGroups = if (showFavoritesOnly) {
            val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this)
            val favIds = favRepo.getFavoriteLiveChannelRecords().map { it.id }.toSet()
            val favChannels = allUnique
                .filter { it.id in favIds }
                .sortedWith(compareBy<com.frank.cleantvplayer.data.Channel, String>(String.CASE_INSENSITIVE_ORDER) { it.name.trim() }.thenBy { it.id })
            if (favChannels.isEmpty()) emptyList()
            else listOf(EpgGroup("Favorite Live TV (${favChannels.size})", favChannels))
        } else if (categoryFilter != null) {
            mergedGroups.filter { !it.isFavorites && it.title.equals(categoryFilter, ignoreCase = true) }
        } else if (sportsMode) {
            groupedChannels.mapNotNull { g ->
                val hits = g.channels.filter {
                    com.frank.cleantvplayer.data.LiveSportsHelper.isSportsChannel(it, g.title)
                }
                if (hits.isEmpty()) null else EpgGroup(g.title, hits)
            }
        } else {
            mergedGroups
        }
        val q = currentSearchQuery.trim()
        lifecycleScope.launch {
            val (groupsToDisplay, totalMatches) = withContext(Dispatchers.Default) {
                if (q.isBlank()) {
                    baseGroups to baseGroups.sumOf { it.channels.size }
                } else {
                    var runningIndex = 0
                    val filtered = baseGroups.mapNotNull { group ->
                        val hits = group.channels.mapNotNull { ch ->
                            runningIndex++
                            if (com.frank.cleantvplayer.data.SearchMatcher.matchesChannel(ch, q, runningIndex)) ch else null
                        }
                        if (hits.isEmpty()) null else EpgGroup("${group.title} (${hits.size})", hits)
                    }
                    filtered to filtered.sumOf { it.channels.size }
                }
            }
            val effectiveCollapsed = if (q.isNotBlank()) emptySet() else collapsedHeaders
            val flattened = EpgCategoryHelper.flattenGroups(groupsToDisplay, effectiveCollapsed)
            epgAdapter.updateItems(flattened)
            binding.phoneEpgSearchBar.updateResultStatus(totalMatches, "channels")

            if (groupsToDisplay.isEmpty()) {
                val diag = apiClient.diagnosticsMap["getLiveChannels"]
                val netErr = (diag?.lastStatusCode ?: 200) !in 200..299 || !diag?.lastErrorMessage.isNullOrBlank()
                binding.tvEpgEmpty.text = when {
                    q.isNotBlank() -> ""
                    showFavoritesOnly && groupedChannels.isNotEmpty() -> "No favorite Live TV channels yet."
                    netErr -> "Couldn't load channels — check connection (Tap to retry)"
                    else -> "No channels available."
                }
                binding.tvEpgEmpty.setOnClickListener { if (!showFavoritesOnly && q.isBlank()) loadLiveChannels() }
                binding.tvEpgEmpty.visibility = if (q.isNotBlank()) View.GONE else View.VISIBLE
            } else {
                binding.tvEpgEmpty.visibility = View.GONE
            }
        }
    }

    private fun loadLiveChannels() {
        if (!::binding.isInitialized || !::apiClient.isInitialized || !::authRepository.isInitialized) return
        if (groupedChannels.isEmpty()) {
            binding.pbEpgLoading.visibility = View.VISIBLE
            binding.tvEpgEmpty.visibility = View.GONE
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val groups = EpgCategoryHelper.loadGroupedChannels(this@PhoneEpgActivity, apiClient, authRepository.token)
                withContext(Dispatchers.Main) {
                    binding.pbEpgLoading.visibility = View.GONE
                    if (groups.isEmpty() && groupedChannels.isNotEmpty()) {
                        android.widget.Toast.makeText(
                            this@PhoneEpgActivity,
                            "Showing cached guide — refresh failed",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        return@withContext
                    }
                    groupedChannels = groups
                    applyEpgFilter()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.e("DaoTV_PhoneEpg", "Failed to load EPG channels", e)
                withContext(Dispatchers.Main) {
                    binding.pbEpgLoading.visibility = View.GONE
                    if (groupedChannels.isEmpty()) {
                        binding.tvEpgEmpty.text = "Couldn't load channels — check connection (Tap to retry)"
                        binding.tvEpgEmpty.setOnClickListener { loadLiveChannels() }
                        binding.tvEpgEmpty.visibility = View.VISIBLE
                    }
                }
            }
        }
    }
}
