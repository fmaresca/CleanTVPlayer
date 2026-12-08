package com.frank.cleantvplayer.ui

import android.app.AlertDialog
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.leanback.app.BrowseSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.lifecycle.lifecycleScope
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AccountInfo
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.data.RetryActionItem
import com.frank.cleantvplayer.data.SupportInfo
import com.frank.cleantvplayer.data.Tag
import com.frank.cleantvplayer.dvr.DvrManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainBrowseFragment : BrowseSupportFragment() {
    private lateinit var authRepository: AuthRepository
    private lateinit var apiClient: MediaApiClient
    private var latestEpisodesItems: List<MediaItem> = emptyList()
    private lateinit var rowsAdapter: ArrayObjectAdapter

    private val exportSettingsLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val success = com.frank.cleantvplayer.util.SettingsBackupHelper.exportToUri(requireContext(), uri)
            Toast.makeText(requireContext(), if (success) "Backup exported successfully" else "Backup export failed", Toast.LENGTH_SHORT).show()
        }
    }

    private val importSettingsLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val success = com.frank.cleantvplayer.util.SettingsBackupHelper.importFromUri(requireContext(), uri)
            if (success) {
                Toast.makeText(requireContext(), "Backup restored successfully! Refreshing...", Toast.LENGTH_SHORT).show()
                rowsAdapter.clear()
                loadData()
            } else {
                Toast.makeText(requireContext(), "Failed to restore backup (invalid file)", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        authRepository = AuthRepository(requireContext())
        apiClient = MediaApiClient.getInstance(requireContext())

        setupUIElements()
        loadData()
        view.post {
            headersSupportFragment?.setOnHeaderClickedListener { _, row ->
                if (row?.headerItem?.id == 10L) {
                    com.frank.cleantvplayer.util.ContinueWatchingDialogHelper.show(
                        context = requireContext(),
                        onResume = { pos -> resumePlaybackPosition(pos) },
                        onChanged = { refreshContinueWatchingRow() }
                    )
                } else if (row?.headerItem?.id == 500L) {
                    startActivity(Intent(requireContext(), DvrSchedulerActivity::class.java))
                } else if (com.frank.cleantvplayer.util.NewEpisodesDialogHelper.isRecentEpisodesHeader(row?.headerItem?.name)) {
                    com.frank.cleantvplayer.util.NewEpisodesDialogHelper.show(
                        context = requireContext(),
                        items = latestEpisodesItems,
                        onOpenSeries = { item ->
                            val intent = Intent(requireContext(), VideoDetailsActivity::class.java).apply {
                                putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
                            }
                            startActivity(intent)
                        }
                    )
                } else {
                    startHeadersTransition(false)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        refreshContinueWatchingRow()
        refreshFavoritesRow()
        refreshWatchLaterRow()
        refreshDvrRow()
        refreshImportedChannelsRow()
        com.frank.cleantvplayer.util.ReminderNotificationManager.checkAndShowDueReminders(requireActivity())
    }

    private fun setupUIElements() {
        title = "DaoTV"
        badgeDrawable = ContextCompat.getDrawable(requireContext(), R.drawable.app_banner)

        val isTv = (resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION
        if (!isTv) {
            // On phone mode, disable the wide D-pad headers drawer so rows span edge-to-edge
            headersState = HEADERS_DISABLED
        } else {
            headersState = HEADERS_ENABLED
            isHeadersTransitionOnBackEnabled = true
        }

        brandColor = ContextCompat.getColor(requireContext(), R.color.primary_dark)
        searchAffordanceColor = ContextCompat.getColor(requireContext(), R.color.accent_gold)

        setOnSearchClickedListener {
            startActivity(Intent(requireContext(), SearchActivity::class.java))
        }

        rowsAdapter = ArrayObjectAdapter(ListRowPresenter())
        adapter = rowsAdapter

        onItemViewClickedListener = androidx.leanback.widget.OnItemViewClickedListener { _, item, _, _ ->
            when (item) {
                is PlaybackPosition -> resumePlaybackPosition(item)
                is MediaItem -> {
                    val intent = Intent(requireContext(), VideoDetailsActivity::class.java).apply {
                        putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
                    }
                    startActivity(intent)
                }
                is Channel -> {
                    // Direct playback for live channel
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.name)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                    }
                    startActivity(intent)
                }
                is com.frank.cleantvplayer.data.ImportedChannel -> {
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.name)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, item.id)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.logoUrl)
                        putExtra(PlaybackActivity.EXTRA_IS_IMPORTED, true)
                        putExtra(PlaybackActivity.EXTRA_USER_AGENT, item.userAgent)
                        putExtra(PlaybackActivity.EXTRA_REFERRER, item.httpReferrer)
                    }
                    startActivity(intent)
                }
                is DvrRecording -> {
                    showDvrActionDialog(item)
                }
                is com.frank.cleantvplayer.data.DvrSchedulerActionItem -> {
                    startActivity(Intent(requireContext(), DvrSchedulerActivity::class.java))
                }
                is RetryActionItem -> {
                    Toast.makeText(requireContext(), "Retrying ${item.tag}...", Toast.LENGTH_SHORT).show()
                    rowsAdapter.clear()
                    loadData()
                }
                is String -> {
                    handleSettingsAction(item)
                }
            }
        }
    }

    fun scrollToCategory(tag: String) {
        val targetHeaderId = when (tag.lowercase()) {
            "movies" -> 200L
            "series" -> 201L
            "live" -> 202L
            "dvr" -> 500L
            "settings" -> 999L
            else -> 100L
        }
        for (i in 0 until rowsAdapter.size()) {
            val row = rowsAdapter.get(i) as? ListRow
            if (row?.headerItem?.id == targetHeaderId) {
                setSelectedPosition(i)
                return
            }
        }
        if (tag == "home" && rowsAdapter.size() > 0) {
            setSelectedPosition(0)
        }
    }

    private fun loadData() {
        lifecycleScope.launch(Dispatchers.IO) {
            val token = authRepository.token
            val cardPresenter = CardPresenter(createCardLongClickHandler())

            // 0. Continue Watching (if any)
            withContext(Dispatchers.Main) {
                refreshContinueWatchingRow()
            }

            // 1. Featured / Home - Isolated per-call try/catch
            try {
                val categories = apiClient.getHome(token)
                withContext(Dispatchers.Main) {
                    if (categories.isNotEmpty()) {
                        val ordered = com.frank.cleantvplayer.data.PortalMirrorHelper.orderPortalCategories(categories)
                        ordered.forEachIndexed { index, category ->
                            if (category.items.isNotEmpty()) {
                                if (com.frank.cleantvplayer.util.NewEpisodesDialogHelper.isRecentEpisodesHeader(category.title)) {
                                    latestEpisodesItems = category.items
                                }
                                val rowAdapter = ArrayObjectAdapter(cardPresenter)
                                category.items.forEach { rowAdapter.add(it) }
                                rowsAdapter.add(ListRow(HeaderItem((index + 100).toLong(), category.title), rowAdapter))
                            }
                        }
                        if (latestEpisodesItems.isEmpty()) {
                            lifecycleScope.launch(Dispatchers.IO) {
                                val fallback = try {
                                    apiClient.getSeries("ALL", token).take(30)
                                } catch (_: Exception) {
                                    emptyList()
                                }
                                if (fallback.isNotEmpty()) {
                                    withContext(Dispatchers.Main) {
                                        if (latestEpisodesItems.isEmpty()) {
                                            latestEpisodesItems = fallback
                                        }
                                    }
                                }
                            }
                        }
                        refreshContinueWatchingRow()
                        refreshFavoritesRow()
                    } else {
                        val emptyAdapter = ArrayObjectAdapter(cardPresenter)
                        emptyAdapter.add(RetryActionItem("home", "No Featured content found. Click to retry."))
                        rowsAdapter.add(ListRow(HeaderItem(100, "Featured"), emptyAdapter))
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    val errAdapter = ArrayObjectAdapter(cardPresenter)
                    errAdapter.add(RetryActionItem("home", "Failed to load Featured (${e.message ?: "Network error"}). Click to retry."))
                    rowsAdapter.add(ListRow(HeaderItem(100, "Featured"), errAdapter))
                }
            }

            // 2. Movies - Isolated per-call try/catch
            try {
                val movies = apiClient.getMovies("", token)
                withContext(Dispatchers.Main) {
                    val rowAdapter = ArrayObjectAdapter(cardPresenter)
                    if (movies.isNotEmpty()) {
                        movies.forEach { rowAdapter.add(it) }
                    } else {
                        rowAdapter.add(RetryActionItem("movies", "No movies available. Click to retry."))
                    }
                    rowsAdapter.add(ListRow(HeaderItem(200, "Movies"), rowAdapter))
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    val errAdapter = ArrayObjectAdapter(cardPresenter)
                    errAdapter.add(RetryActionItem("movies", "Failed to load Movies (${e.message ?: "Network error"}). Click to retry."))
                    rowsAdapter.add(ListRow(HeaderItem(200, "Movies"), errAdapter))
                }
            }

            // 3. Shows / Series - Isolated per-call try/catch
            try {
                val series = apiClient.getSeries("", token)
                withContext(Dispatchers.Main) {
                    val rowAdapter = ArrayObjectAdapter(cardPresenter)
                    if (series.isNotEmpty()) {
                        series.forEach { rowAdapter.add(it) }
                    } else {
                        rowAdapter.add(RetryActionItem("series", "No shows available. Click to retry."))
                    }
                    rowsAdapter.add(ListRow(HeaderItem(201, "Shows & Series"), rowAdapter))
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    val errAdapter = ArrayObjectAdapter(cardPresenter)
                    errAdapter.add(RetryActionItem("series", "Failed to load Series (${e.message ?: "Network error"}). Click to retry."))
                    rowsAdapter.add(ListRow(HeaderItem(201, "Shows & Series"), errAdapter))
                }
            }

            // 4. Live Channels - Isolated per-call try/catch
            try {
                val rawChannels = apiClient.getLiveChannels(token)
                com.frank.cleantvplayer.data.GlobalSearchHelper.updateCachedProviderChannels(rawChannels)
                val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(requireContext())
                val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext())
                val channels = chanPrefs.filterAndSort(rawChannels, favRepo)
                com.frank.cleantvplayer.dvr.DvrScheduler.syncSeriesRulesWithEpg(requireContext(), rawChannels)
                com.frank.cleantvplayer.dvr.DvrSeriesSyncWorker.schedule(requireContext())
                com.frank.cleantvplayer.tv.HomeScreenSyncManager.triggerSync(requireContext().applicationContext, "in_app_refresh")
                withContext(Dispatchers.Main) {
                    val channelCardPresenter = CardPresenter(createCardLongClickHandler())
                    val rowAdapter = ArrayObjectAdapter(channelCardPresenter)
                    if (channels.isNotEmpty()) {
                        channels.forEach { rowAdapter.add(it) }
                    } else {
                        rowAdapter.add(RetryActionItem("live", "No live channels available. Click to retry."))
                    }
                    rowsAdapter.add(ListRow(HeaderItem(202, "Live Channels"), rowAdapter))
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    val errAdapter = ArrayObjectAdapter(cardPresenter)
                    errAdapter.add(RetryActionItem("live", "Failed to load Live Channels (${e.message ?: "Network error"}). Click to retry."))
                    rowsAdapter.add(ListRow(HeaderItem(202, "Live Channels"), errAdapter))
                }
            }

            withContext(Dispatchers.Main) {
                // 5. Favorites
                refreshFavoritesRow()

                // 5.5 Watch Later
                refreshWatchLaterRow()

                // 6. DVR Recordings
                refreshDvrRow()

                // 7. Imported Channels (M3U)
                refreshImportedChannelsRow()

                // 8. Settings, Account, Categories & Diagnostics
                val settingsAdapter = ArrayObjectAdapter(cardPresenter)
                settingsAdapter.add("Account & Subscription")
                settingsAdapter.add("Watchlist")
                settingsAdapter.add("Browse by Category")
                settingsAdapter.add("Customer Support")
                settingsAdapter.add("Live TV EPG Guide")
                settingsAdapter.add("DVR Scheduler & Manager")
                settingsAdapter.add("Channel Options (Sort & Hide)")
                settingsAdapter.add("Import channels (M3U)")
                settingsAdapter.add("Backup & Restore Settings")
                settingsAdapter.add("Clear Cache")
                settingsAdapter.add("DaoTV Labs & Fallbacks")
                settingsAdapter.add("Interface Mode (TV / Phone)")
                settingsAdapter.add("Backend Diagnostics")
                settingsAdapter.add("Server Settings")
                settingsAdapter.add("Logout")
                rowsAdapter.add(ListRow(HeaderItem(999, "Options & Settings"), settingsAdapter))
            }
        }
    }

    private fun resumePlaybackPosition(pos: PlaybackPosition) {
        val isSeries = pos.type.equals("SERIES", ignoreCase = true)
        val isPoisonedDefault = isSeries &&
            pos.season == 1 && pos.episode == 1 &&
            !Regex("\\s+-\\s+S\\d+E\\d+", RegexOption.IGNORE_CASE).containsMatchIn(pos.title)
        val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
            if (!isSeries) {
                putExtra(PlaybackActivity.EXTRA_STREAM_URL, pos.streamUrl)
            }
            putExtra(PlaybackActivity.EXTRA_TITLE, pos.title)
            putExtra(PlaybackActivity.EXTRA_STREAM_ID, pos.streamId)
            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, pos.id)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, pos.type)
            putExtra(PlaybackActivity.EXTRA_POSTER_URL, pos.posterUrl)
            if (!isPoisonedDefault) {
                if (pos.season != null) putExtra(PlaybackActivity.EXTRA_SEASON, pos.season)
                if (pos.episode != null) putExtra(PlaybackActivity.EXTRA_EPISODE, pos.episode)
            }
        }
        startActivity(intent)
    }

    private fun createCardLongClickHandler(): (Any?) -> Boolean = { item ->
        val act = activity
        if (act == null || item == null) {
            false
        } else {
            when (item) {
                is DvrRecording -> {
                    com.frank.cleantvplayer.dvr.DvrUiDialogs.confirmDeleteRecording(act, item) {
                        refreshDvrRow()
                        refreshContinueWatchingRow()
                    }
                    true
                }
                is MediaItem -> {
                    val wlRepo = com.frank.cleantvplayer.data.WatchLaterRepository.getInstance(act)
                    val extras = mutableListOf<Pair<String, () -> Unit>>()
                    if (wlRepo.isWatchLater(item.id)) {
                        extras.add("Remove from Watch List" to {
                            wlRepo.remove(item.id)
                            refreshWatchLaterRow()
                            Toast.makeText(act, "Removed ${item.title} from Watch List", Toast.LENGTH_SHORT).show()
                        })
                        extras.add("Clear My Watch List" to {
                            android.app.AlertDialog.Builder(act)
                                .setTitle("Clear My Watch List?")
                                .setMessage("Remove all ${wlRepo.getAll().size} items from your Watch List?")
                                .setPositiveButton("Clear All") { _, _ ->
                                    wlRepo.clearAll()
                                    refreshWatchLaterRow()
                                    Toast.makeText(act, "Watchlist cleared", Toast.LENGTH_SHORT).show()
                                }
                                .setNegativeButton("Cancel", null)
                                .show()
                        })
                    }
                    com.frank.cleantvplayer.dvr.DvrUiDialogs.showMediaItemContextDialog(act, item, extras) {
                        refreshDvrRow()
                        refreshContinueWatchingRow()
                    }
                    true
                }
                is Channel -> {
                    com.frank.cleantvplayer.dvr.DvrUiDialogs.showChannelContextDialog(
                        activity = act,
                        channel = item,
                        onPlay = {
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                                putExtra(PlaybackActivity.EXTRA_TITLE, item.name)
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                            }
                            startActivity(intent)
                        },
                        onDvrChanged = {
                            refreshDvrRow()
                            refreshFavoritesRow()
                        }
                    )
                    true
                }
                is com.frank.cleantvplayer.data.ImportedChannel -> {
                    com.frank.cleantvplayer.dvr.DvrUiDialogs.showImportedChannelContextDialog(
                        activity = act,
                        channel = item,
                        onPlay = {
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                                putExtra(PlaybackActivity.EXTRA_TITLE, item.name)
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_ID, item.id)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                                putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.logoUrl)
                                putExtra(PlaybackActivity.EXTRA_IS_IMPORTED, true)
                                putExtra(PlaybackActivity.EXTRA_USER_AGENT, item.userAgent)
                                putExtra(PlaybackActivity.EXTRA_REFERRER, item.httpReferrer)
                            }
                            startActivity(intent)
                        },
                        onDvrChanged = { refreshDvrRow() }
                    )
                    true
                }
                is PlaybackPosition -> {
                    val repo = PlaybackPositionRepository.getInstance(requireContext())
                    android.app.AlertDialog.Builder(requireContext())
                        .setTitle(item.title.ifBlank { "Continue Watching" })
                        .setItems(arrayOf("Resume", "Remove from Continue Watching")) { _, which ->
                            when (which) {
                                0 -> resumePlaybackPosition(item)
                                1 -> {
                                    repo.clearPosition(item.id)
                                    refreshContinueWatchingRow()
                                }
                            }
                        }
                        .show()
                    true
                }
                else -> false
            }
        }
    }

    private fun refreshContinueWatchingRow() {
        val repo = PlaybackPositionRepository.getInstance(requireContext())
        val cwItems = repo.getAllContinueWatching()
        val cardPresenter = CardPresenter(createCardLongClickHandler())
        val cwRowAdapter = ArrayObjectAdapter(cardPresenter)
        cwItems.forEach { cwRowAdapter.add(it) }

        var existingIndex = -1
        for (i in 0 until rowsAdapter.size()) {
            val row = rowsAdapter.get(i) as? ListRow
            if (row?.headerItem?.id == 10L) {
                existingIndex = i
                break
            }
        }

        if (cwItems.isNotEmpty()) {
            val cwListRow = ListRow(HeaderItem(10L, "Continue Watching"), cwRowAdapter)
            val noteworthyIndex = (0 until rowsAdapter.size()).firstOrNull {
                (rowsAdapter.get(it) as? ListRow)?.headerItem?.name?.trim()?.equals("Noteworthy", ignoreCase = true) == true
            } ?: -1
            val targetIndex = if (noteworthyIndex >= 0) noteworthyIndex + 1 else 0
            if (existingIndex >= 0) {
                if (existingIndex == targetIndex) {
                    rowsAdapter.replace(existingIndex, cwListRow)
                } else {
                    rowsAdapter.removeItems(existingIndex, 1)
                    val adjustedIndex = if (existingIndex < targetIndex) targetIndex - 1 else targetIndex
                    rowsAdapter.add(adjustedIndex.coerceIn(0, rowsAdapter.size()), cwListRow)
                }
            } else {
                rowsAdapter.add(targetIndex.coerceIn(0, rowsAdapter.size()), cwListRow)
            }
        } else if (existingIndex >= 0) {
            rowsAdapter.removeItems(existingIndex, 1)
        }
    }

    private fun refreshDvrRow() {
        val ctx = requireContext()
        val recordings = DvrManager.getRecordings(ctx)
        val activeCount = com.frank.cleantvplayer.dvr.DvrServiceState.getSnapshot().size
        val scheduledCount = com.frank.cleantvplayer.dvr.DvrScheduler.getScheduledJobs(ctx).size
        val cardPresenter = CardPresenter(createCardLongClickHandler())
        val dvrRowAdapter = ArrayObjectAdapter(cardPresenter)
        dvrRowAdapter.add(
            com.frank.cleantvplayer.data.DvrSchedulerActionItem(
                activeCount = activeCount,
                scheduledCount = scheduledCount,
                recordedCount = recordings.size
            )
        )
        recordings.forEach { dvrRowAdapter.add(it) }

        var existingIndex = -1
        for (i in 0 until rowsAdapter.size()) {
            val row = rowsAdapter.get(i) as? ListRow
            if (row?.headerItem?.id == 500L) {
                existingIndex = i
                break
            }
        }

        val dvrListRow = ListRow(HeaderItem(500, "DVR Recordings (${recordings.size})"), dvrRowAdapter)
        if (existingIndex >= 0) {
            rowsAdapter.replace(existingIndex, dvrListRow)
        } else {
            rowsAdapter.add(dvrListRow)
        }
    }

    private fun showDvrActionDialog(recording: DvrRecording) {
        val repo = PlaybackPositionRepository.getInstance(requireContext())
        val pos = repo.getPosition(recording.id)
        val hasResume = pos != null && pos.positionMs > 0 && !pos.isWatched

        val options = if (hasResume) {
            val sec = (pos!!.positionMs / 1000) % 60
            val min = (pos.positionMs / (1000 * 60)) % 60
            val hr = pos.positionMs / (1000 * 60 * 60)
            val timeStr = if (hr > 0) String.format("%02d:%02d:%02d", hr, min, sec) else String.format("%02d:%02d", min, sec)
            arrayOf("Resume ($timeStr)", "Restart from beginning", "Delete Recording", "Cancel")
        } else {
            arrayOf("Play Recording", "Delete Recording", "Cancel")
        }

        AlertDialog.Builder(requireContext())
            .setTitle(recording.title)
            .setItems(options) { dialog, which ->
                if (hasResume) {
                    when (which) {
                        0 -> {
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, recording.filePath)
                                putExtra(PlaybackActivity.EXTRA_TITLE, recording.title)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_ID, recording.id)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "RECORDING")
                            }
                            startActivity(intent)
                        }
                        1 -> {
                            repo.clearPosition(recording.id)
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, recording.filePath)
                                putExtra(PlaybackActivity.EXTRA_TITLE, recording.title)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_ID, recording.id)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "RECORDING")
                                putExtra(PlaybackActivity.EXTRA_RESTART, true)
                            }
                            startActivity(intent)
                        }
                        2 -> {
                            if (DvrManager.deleteRecording(recording, requireContext())) {
                                Toast.makeText(requireContext(), "Deleted recording", Toast.LENGTH_SHORT).show()
                                refreshDvrRow()
                                refreshContinueWatchingRow()
                            }
                        }
                        else -> dialog.dismiss()
                    }
                } else {
                    when (which) {
                        0 -> {
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, recording.filePath)
                                putExtra(PlaybackActivity.EXTRA_TITLE, recording.title)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_ID, recording.id)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "RECORDING")
                            }
                            startActivity(intent)
                        }
                        1 -> {
                            if (DvrManager.deleteRecording(recording, requireContext())) {
                                Toast.makeText(requireContext(), "Deleted recording", Toast.LENGTH_SHORT).show()
                                refreshDvrRow()
                                refreshContinueWatchingRow()
                            }
                        }
                        else -> dialog.dismiss()
                    }
                }
            }
            .show()
    }

    private fun handleSettingsAction(action: String) {
        when (action) {
            "Account & Subscription" -> {
                showAccountInfoDialog()
            }
            "Watchlist" -> {
                com.frank.cleantvplayer.util.WatchlistDialogHelper.show(
                    context = requireContext(),
                    onOpenDetails = { item ->
                        val intent = Intent(requireContext(), VideoDetailsActivity::class.java).apply {
                            putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
                        }
                        startActivity(intent)
                    },
                    onChanged = { refreshWatchLaterRow() }
                )
            }
            "Browse by Category" -> {
                showCategoryBrowserDialog()
            }
            "Customer Support" -> {
                showCustomerSupportDialog()
            }
            "Logout" -> {
                authRepository.logout()
                startActivity(Intent(requireContext(), LoginActivity::class.java))
                requireActivity().finish()
            }
            "Live TV EPG Guide" -> {
                startActivity(Intent(requireContext(), EpgActivity::class.java))
            }
            "DVR Scheduler & Manager" -> {
                startActivity(Intent(requireContext(), DvrSchedulerActivity::class.java))
            }
            "Import channels (M3U)" -> {
                startActivity(Intent(requireContext(), ImportM3uActivity::class.java))
            }
            "DaoTV Labs & Fallbacks" -> {
                showHamburgerMenuDialog()
            }
            "Interface Mode (TV / Phone)" -> {
                showInterfaceModeDialog()
            }
            "Backend Diagnostics" -> {
                showBackendDiagnosticsDialog()
            }
            "Server Settings" -> {
                showServerSettingsDialog()
            }
            "Channel Options (Sort & Hide)" -> {
                showChannelManagementDialog()
            }
            "Backup & Restore Settings" -> {
                showBackupRestoreDialog()
            }
            "Clear Cache" -> {
                showClearCacheDialog()
            }
        }
    }

    private fun showClearCacheDialog() {
        val ctx = requireContext()
        val currentSize = com.frank.cleantvplayer.util.CacheClearHelper.getCacheSizeBytes(ctx)
        val sizeText = com.frank.cleantvplayer.util.CacheClearHelper.formatBytes(currentSize)
        AlertDialog.Builder(ctx)
            .setTitle("Clear Cache")
            .setMessage("Current cache size: $sizeText\n\nThis clears cached artwork and temporary playback data. Recordings, downloads, favorites, watch history, and your login session will NOT be deleted.")
            .setPositiveButton("Clear Cache") { _, _ ->
                lifecycleScope.launch {
                    val freed = com.frank.cleantvplayer.util.CacheClearHelper.clearAllCache(ctx)
                    val freedStr = com.frank.cleantvplayer.util.CacheClearHelper.formatBytes(freed)
                    Toast.makeText(ctx, "Cleared cache: $freedStr freed", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun refreshFavoritesRow() {
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext())
        val favItems = favRepo.getAllFavoriteMediaItems()
        val cardPresenter = CardPresenter(createCardLongClickHandler())
        val favRowAdapter = ArrayObjectAdapter(cardPresenter)
        favItems.forEach { favRowAdapter.add(it) }

        var existingIndex = -1
        for (i in 0 until rowsAdapter.size()) {
            val row = rowsAdapter.get(i) as? ListRow
            if (row?.headerItem?.id == 50L) {
                existingIndex = i
                break
            }
        }

        if (favItems.isNotEmpty()) {
            val listRow = ListRow(HeaderItem(50L, "Favorites (${favItems.size})"), favRowAdapter)
            if (existingIndex >= 0) {
                rowsAdapter.replace(existingIndex, listRow)
            } else {
                val cwIndex = (0 until rowsAdapter.size()).firstOrNull {
                    (rowsAdapter.get(it) as? ListRow)?.headerItem?.id == 10L
                } ?: -1
                val insertAt = if (cwIndex >= 0) cwIndex + 1 else 0
                rowsAdapter.add(insertAt, listRow)
            }
        } else if (existingIndex >= 0) {
            rowsAdapter.removeItems(existingIndex, 1)
        }
    }

    private fun refreshWatchLaterRow() {
        val wlRepo = com.frank.cleantvplayer.data.WatchLaterRepository.getInstance(requireContext())
        val wlItems = wlRepo.getAll()
        val cardPresenter = CardPresenter(createCardLongClickHandler())
        val wlRowAdapter = ArrayObjectAdapter(cardPresenter)
        wlItems.forEach { wlRowAdapter.add(it) }

        var existingIndex = -1
        for (i in 0 until rowsAdapter.size()) {
            val row = rowsAdapter.get(i) as? ListRow
            if (row?.headerItem?.id == 51L) {
                existingIndex = i
                break
            }
        }

        if (wlItems.isNotEmpty()) {
            val listRow = ListRow(HeaderItem(51L, "Watch Later (${wlItems.size})"), wlRowAdapter)
            if (existingIndex >= 0) {
                rowsAdapter.replace(existingIndex, listRow)
            } else {
                val favIndex = (0 until rowsAdapter.size()).firstOrNull {
                    (rowsAdapter.get(it) as? ListRow)?.headerItem?.id == 50L
                } ?: -1
                val cwIndex = (0 until rowsAdapter.size()).firstOrNull {
                    (rowsAdapter.get(it) as? ListRow)?.headerItem?.id == 10L
                } ?: -1
                val insertAt = when {
                    favIndex >= 0 -> favIndex + 1
                    cwIndex >= 0 -> cwIndex + 1
                    else -> 0
                }
                rowsAdapter.add(insertAt, listRow)
            }
        } else if (existingIndex >= 0) {
            rowsAdapter.removeItems(existingIndex, 1)
        }
    }

    private fun showChannelManagementDialog() {
        val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(requireContext())
        val currentSort = chanPrefs.getSortMode().displayName
        val hiddenCount = chanPrefs.getHiddenChannelIds().size
        val options = arrayOf(
            "Sort Channels (Current: $currentSort)",
            "Manage Hidden Channels ($hiddenCount hidden)",
            "Unhide All Channels"
        )

        AlertDialog.Builder(requireContext())
            .setTitle("Channel Options")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showSortDialog()
                    1 -> showHiddenChannelsDialog()
                    2 -> {
                        chanPrefs.unhideAllChannels()
                        Toast.makeText(requireContext(), "All channels are now visible. Refreshing...", Toast.LENGTH_SHORT).show()
                        rowsAdapter.clear()
                        loadData()
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showSortDialog() {
        val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(requireContext())
        val modes = com.frank.cleantvplayer.data.ChannelSortMode.values()
        val names = modes.map { it.displayName }.toTypedArray()
        val currentIdx = modes.indexOf(chanPrefs.getSortMode()).coerceAtLeast(0)

        AlertDialog.Builder(requireContext())
            .setTitle("Sort Live Channels")
            .setSingleChoiceItems(names, currentIdx) { dialog, which ->
                val chosen = modes[which]
                chanPrefs.setSortMode(chosen)
                com.frank.cleantvplayer.tv.HomeScreenSyncManager.triggerSync(requireContext().applicationContext, "sort_mode_changed")
                Toast.makeText(requireContext(), "Sorted by: ${chosen.displayName}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                rowsAdapter.clear()
                loadData()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showHiddenChannelsDialog() {
        val token = authRepository.token
        if (token.isBlank()) return
        lifecycleScope.launch(Dispatchers.IO) {
            val allChannels = apiClient.getLiveChannels(token)
            val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(requireContext())
            val hiddenIds = chanPrefs.getHiddenChannelIds().toMutableSet()

            withContext(Dispatchers.Main) {
                if (isDetached || !isAdded || allChannels.isEmpty()) return@withContext
                val names = allChannels.map { it.name }.toTypedArray()
                val checked = BooleanArray(allChannels.size) { idx ->
                    !hiddenIds.contains(allChannels[idx].id)
                }

                AlertDialog.Builder(requireContext())
                    .setTitle("Toggle Channel Visibility")
                    .setMultiChoiceItems(names, checked) { _, which, isChecked ->
                        val chanId = allChannels[which].id
                        chanPrefs.setChannelHidden(chanId, !isChecked)
                    }
                    .setPositiveButton("Apply") { _, _ ->
                        com.frank.cleantvplayer.tv.HomeScreenSyncManager.triggerSync(requireContext().applicationContext, "visibility_changed")
                        rowsAdapter.clear()
                        loadData()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun showBackupRestoreDialog() {
        val options = arrayOf(
            "Export Settings to File",
            "Import Settings from File"
        )
        AlertDialog.Builder(requireContext())
            .setTitle("Backup & Restore Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> exportSettingsLauncher.launch("daotv_backup_${System.currentTimeMillis()}.json")
                    1 -> importSettingsLauncher.launch(arrayOf("application/json", "text/*"))
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun refreshImportedChannelsRow() {
        val repo = com.frank.cleantvplayer.data.ImportedChannelRepository.getInstance(requireContext())
        val channels = repo.getChannels()
        val channelCardPresenter = CardPresenter(createCardLongClickHandler())
        val importedRowAdapter = ArrayObjectAdapter(channelCardPresenter)
        channels.forEach { importedRowAdapter.add(it) }

        var existingIndex = -1
        for (i in 0 until rowsAdapter.size()) {
            val row = rowsAdapter.get(i) as? ListRow
            if (row?.headerItem?.id == 600L) {
                existingIndex = i
                break
            }
        }

        if (channels.isNotEmpty()) {
            val listRow = ListRow(HeaderItem(600L, "Imported Channels (${channels.size})"), importedRowAdapter)
            if (existingIndex >= 0) {
                rowsAdapter.replace(existingIndex, listRow)
            } else {
                val settingsIndex = (0 until rowsAdapter.size()).firstOrNull {
                    (rowsAdapter.get(it) as? ListRow)?.headerItem?.id == 999L
                } ?: rowsAdapter.size()
                rowsAdapter.add(settingsIndex, listRow)
            }
        } else if (existingIndex >= 0) {
            rowsAdapter.removeItems(existingIndex, 1)
        }
    }

    private fun showChannelOptionsDialog(item: Any) {
        val title = when (item) {
            is Channel -> item.name
            is com.frank.cleantvplayer.data.ImportedChannel -> item.name
            else -> "Channel Options"
        }
        val options = arrayOf(
            "Play",
            "Watch with another channel (Split Screen)",
            "Favorite / Unfavorite"
        )
        AlertDialog.Builder(requireContext())
            .setTitle(title)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        if (item is Channel) {
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                                putExtra(PlaybackActivity.EXTRA_TITLE, item.name)
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                            }
                            startActivity(intent)
                        } else if (item is com.frank.cleantvplayer.data.ImportedChannel) {
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                                putExtra(PlaybackActivity.EXTRA_TITLE, item.name)
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_ID, item.id)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                                putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.logoUrl)
                                putExtra(PlaybackActivity.EXTRA_IS_IMPORTED, true)
                                putExtra(PlaybackActivity.EXTRA_USER_AGENT, item.userAgent)
                                putExtra(PlaybackActivity.EXTRA_REFERRER, item.httpReferrer)
                            }
                            startActivity(intent)
                        }
                    }
                    1 -> {
                        if (item is Channel) {
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                                putExtra(PlaybackActivity.EXTRA_TITLE, item.name)
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                                putExtra(PlaybackActivity.EXTRA_START_MULTIVIEW, true)
                            }
                            startActivity(intent)
                        } else if (item is com.frank.cleantvplayer.data.ImportedChannel) {
                            val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                                putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                                putExtra(PlaybackActivity.EXTRA_TITLE, item.name)
                                putExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_ID, item.id)
                                putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                                putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                                putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.logoUrl)
                                putExtra(PlaybackActivity.EXTRA_IS_IMPORTED, true)
                                putExtra(PlaybackActivity.EXTRA_USER_AGENT, item.userAgent)
                                putExtra(PlaybackActivity.EXTRA_REFERRER, item.httpReferrer)
                                putExtra(PlaybackActivity.EXTRA_START_MULTIVIEW, true)
                            }
                            startActivity(intent)
                        }
                    }
                    2 -> {
                        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext())
                        if (item is Channel) {
                            val nowFav = favRepo.toggleFavoriteChannel(item, authRepository.token)
                            Toast.makeText(requireContext(), if (nowFav) "Added ${item.name} to Favorites" else "Removed ${item.name} from Favorites", Toast.LENGTH_SHORT).show()
                            refreshFavoritesRow()
                        } else if (item is com.frank.cleantvplayer.data.ImportedChannel) {
                            val mi = com.frank.cleantvplayer.data.MediaItem(
                                title = item.name,
                                explicitType = "LIVE",
                                isLiveRaw = 1,
                                streamUrl = item.streamUrl,
                                cover = item.logoUrl
                            )
                            val nowFav = favRepo.toggleFavorite(mi, authRepository.token)
                            Toast.makeText(requireContext(), if (nowFav) "Added ${item.name} to Favorites" else "Removed ${item.name} from Favorites", Toast.LENGTH_SHORT).show()
                            refreshFavoritesRow()
                        }
                    }
                }
            }
            .show()
    }

    private fun showHamburgerMenuDialog() {
        val labels = arrayOf(
            "Thai Subtitle Scraper / Local Import",
            "Thai Voice Search (th-TH)",
            "Aggressive Client Retry & Dialogs",
            "Local Offline Favorites Cache",
            "Background DVR Engine",
            "Home-screen Channels (Android TV)"
        )
        val checked = booleanArrayOf(
            com.frank.cleantvplayer.util.FallbackPreferences.isThaiSubtitlesEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isThaiVoiceSearchEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isAggressiveRetryEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isLocalFavoritesCacheEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isDvrEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isHomeScreenChannelsEnabled(requireContext())
        )

        val currentPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(requireContext())
        AlertDialog.Builder(requireContext())
            .setTitle("Labs Settings")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                when (which) {
                    0 -> com.frank.cleantvplayer.util.FallbackPreferences.setThaiSubtitlesEnabled(requireContext(), isChecked)
                    1 -> com.frank.cleantvplayer.util.FallbackPreferences.setThaiVoiceSearchEnabled(requireContext(), isChecked)
                    2 -> com.frank.cleantvplayer.util.FallbackPreferences.setAggressiveRetryEnabled(requireContext(), isChecked)
                    3 -> com.frank.cleantvplayer.util.FallbackPreferences.setLocalFavoritesCacheEnabled(requireContext(), isChecked)
                    4 -> com.frank.cleantvplayer.util.FallbackPreferences.setDvrEnabled(requireContext(), isChecked)
                    5 -> {
                        com.frank.cleantvplayer.util.FallbackPreferences.setHomeScreenChannelsEnabled(requireContext(), isChecked)
                        if (!isChecked) {
                            com.frank.cleantvplayer.tv.HomeScreenChannelPublisher.deleteAllPublishedChannels(requireContext())
                        } else {
                            com.frank.cleantvplayer.tv.HomeScreenSyncManager.triggerSync(requireContext().applicationContext, "toggle_on")
                        }
                    }
                }
            }
            .setNeutralButton("Buffer: $currentPreset") { _, _ ->
                showPlaybackBufferDialog()
            }
            .setNegativeButton("Diagnostics") { _, _ ->
                showBackendDiagnosticsDialog()
            }
            .setPositiveButton("Done", null)
            .show()
    }

    private fun showPlaybackBufferDialog() {
        val presets = arrayOf(
            "Standard (Stability - 30s min / 60s max)",
            "Large (Flaky Wi-Fi - 60s min / 90s max)"
        )
        val currentPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(requireContext())
        val selectedIdx = if (currentPreset == com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_LARGE) 1 else 0

        AlertDialog.Builder(requireContext())
            .setTitle("Playback Buffer Preset")
            .setSingleChoiceItems(presets, selectedIdx) { dialog, which ->
                val chosen = if (which == 1) com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_LARGE
                             else com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_STANDARD
                com.frank.cleantvplayer.util.FallbackPreferences.setPlaybackBufferPreset(requireContext(), chosen)
                Toast.makeText(requireContext(), "Playback buffer set to: $chosen", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showInterfaceModeDialog() {
        val currentMode = com.frank.cleantvplayer.util.DeviceModeManager.getInterfaceMode(requireContext())
        val modes = arrayOf("Auto (Detect Device)", "Force TV Mode (Leanback)", "Force Phone Mode (Touch UI)")
        val currentIdx = when (currentMode) {
            com.frank.cleantvplayer.util.DeviceModeManager.MODE_TV -> 1
            com.frank.cleantvplayer.util.DeviceModeManager.MODE_PHONE -> 2
            else -> 0
        }

        AlertDialog.Builder(requireContext())
            .setTitle("Interface Mode Override")
            .setSingleChoiceItems(modes, currentIdx) { dialog, which ->
                val selected = when (which) {
                    1 -> com.frank.cleantvplayer.util.DeviceModeManager.MODE_TV
                    2 -> com.frank.cleantvplayer.util.DeviceModeManager.MODE_PHONE
                    else -> com.frank.cleantvplayer.util.DeviceModeManager.MODE_AUTO
                }
                com.frank.cleantvplayer.util.DeviceModeManager.setInterfaceMode(requireContext(), selected)
                dialog.dismiss()
                Toast.makeText(requireContext(), "Interface mode set to: ${modes[which]}", Toast.LENGTH_SHORT).show()

                if (!com.frank.cleantvplayer.util.DeviceModeManager.isTv(requireContext())) {
                    startActivity(Intent(requireContext(), com.frank.cleantvplayer.ui.phone.PhoneHomeActivity::class.java))
                    requireActivity().finish()
                } else {
                    requireActivity().recreate()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAccountInfoDialog() {
        val authRepo = AuthRepository(requireContext())
        lifecycleScope.launch(Dispatchers.IO) {
            val accountInfo = apiClient.getAccountInfo(authRepo.token)
            withContext(Dispatchers.Main) {
                if (isDetached || !isAdded) return@withContext
                if (accountInfo != null) {
                    val sb = StringBuilder()
                    sb.append("• Username: ").append(accountInfo.username ?: "N/A").append("\n")
                    if (!accountInfo.firstName.isNullOrBlank() || !accountInfo.lastName.isNullOrBlank()) {
                        sb.append("• Name: ").append("${accountInfo.firstName ?: ""} ${accountInfo.lastName ?: ""}".trim()).append("\n")
                    }
                    sb.append("• Plan Status: ").append(accountInfo.status ?: "Active / Premium").append("\n")
                    sb.append("• Expires On: ").append(accountInfo.expireDate ?: "Active").append("\n")
                    if (!accountInfo.createdDate.isNullOrBlank()) {
                        sb.append("• Member Since: ").append(accountInfo.createdDate).append("\n")
                    }

                    val scrollView = ScrollView(requireContext()).apply {
                        val tv = TextView(requireContext()).apply {
                            text = sb.toString().trimEnd()
                            textSize = 15f
                            setPadding(48, 24, 48, 24)
                            setTextColor(ContextCompat.getColor(context, R.color.text_white))
                        }
                        addView(tv)
                    }

                    AlertDialog.Builder(requireContext())
                        .setTitle("Account & Subscription Details")
                        .setView(scrollView)
                        .setPositiveButton("Done", null)
                        .show()
                } else {
                    Toast.makeText(requireContext(), "Account details unavailable from server", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun showCategoryBrowserDialog() {
        val authRepo = AuthRepository(requireContext())
        lifecycleScope.launch(Dispatchers.IO) {
            val tags = apiClient.getTags(authRepo.token)
            withContext(Dispatchers.Main) {
                if (isDetached || !isAdded) return@withContext
                if (tags.isNotEmpty()) {
                    val tagNames = tags.map { it.name.ifBlank { it.id } }.toTypedArray()
                    AlertDialog.Builder(requireContext())
                        .setTitle("Select Category")
                        .setItems(tagNames) { _, which ->
                            val selectedTag = tags[which]
                            loadCategoryFilteredContent(selectedTag)
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    Toast.makeText(requireContext(), "No categories found on provider server", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun loadCategoryFilteredContent(tag: Tag) {
        val authRepo = AuthRepository(requireContext())
        lifecycleScope.launch(Dispatchers.IO) {
            val tagMovies = apiClient.getMovies(tag.id, authRepo.token)
            val tagSeries = apiClient.getSeries(tag.id, authRepo.token)

            withContext(Dispatchers.Main) {
                if (isDetached || !isAdded) return@withContext
                val cardPresenter = CardPresenter(createCardLongClickHandler())

                if (tagMovies.isNotEmpty()) {
                    val mAdapter = ArrayObjectAdapter(cardPresenter)
                    tagMovies.forEach { mAdapter.add(it) }
                    rowsAdapter.add(0, ListRow(HeaderItem(700, "${tag.name} - Movies"), mAdapter))
                }
                if (tagSeries.isNotEmpty()) {
                    val sAdapter = ArrayObjectAdapter(cardPresenter)
                    tagSeries.forEach { sAdapter.add(it) }
                    rowsAdapter.add(0, ListRow(HeaderItem(701, "${tag.name} - Series"), sAdapter))
                }
                setSelectedPosition(0)
                Toast.makeText(requireContext(), "Showing category: ${tag.name}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showCustomerSupportDialog() {
        lifecycleScope.launch(Dispatchers.IO) {
            val supportInfo = apiClient.getSupportInfo()
            withContext(Dispatchers.Main) {
                if (isDetached || !isAdded) return@withContext
                val message = supportInfo?.message?.ifBlank { "For customer support or subscription inquiries, contact your IPTV service administrator." }
                    ?: "For customer support or subscription inquiries, contact your IPTV service administrator."

                val scrollView = ScrollView(requireContext()).apply {
                    val tv = TextView(requireContext()).apply {
                        text = message
                        textSize = 15f
                        setPadding(48, 24, 48, 24)
                        setTextColor(ContextCompat.getColor(context, R.color.text_white))
                    }
                    addView(tv)
                }

                AlertDialog.Builder(requireContext())
                    .setTitle("Customer Support")
                    .setView(scrollView)
                    .setPositiveButton("Close", null)
                    .show()
            }
        }
    }

    private fun showBackendDiagnosticsDialog() {
        val diagList = apiClient.getDiagnostics()
        val sb = StringBuilder()
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())

        val bufferPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(requireContext())
        sb.append("Playback buffer: ").append(bufferPreset).append("\n\n")

        val hsDiag = com.frank.cleantvplayer.tv.HomeScreenSyncManager.getDiagnostics(requireContext())
        sb.append("--- Home-Screen Channels (F14) ---\n")
        sb.append("• Enabled: ").append(if (hsDiag.enabled) "Yes" else "No").append("\n")
        sb.append("• Published Channels: ").append(hsDiag.publishedChannels).append("\n")
        sb.append("• Published Programs: ").append(hsDiag.publishedPrograms).append("\n")
        val syncDateStr = if (hsDiag.lastSyncTimestamp > 0) dateFormat.format(Date(hsDiag.lastSyncTimestamp)) else "Never"
        sb.append("• Last Sync Time: ").append(syncDateStr).append("\n")
        sb.append("• Last Sync Result: ").append(hsDiag.lastSyncResult).append("\n\n")

        if (diagList.isEmpty()) {
            sb.append("No backend calls recorded yet. Tap 'Refresh All' to execute diagnostics test.")
        } else {
            diagList.forEach { diag ->
                sb.append("• ").append(diag.endpointName).append("\n")
                sb.append("  Status: ").append(if (diag.lastStatusCode == 200) "200 OK" else "Code ${diag.lastStatusCode}").append("\n")
                if (diag.lastErrorMessage != null) {
                    sb.append("  Error: ").append(diag.lastErrorMessage).append("\n")
                }
                sb.append("  Items: ").append(diag.itemCount).append("\n")
                sb.append("  Last Call: ").append(dateFormat.format(Date(diag.lastTimestampMs))).append("\n\n")
            }
        }

        sb.append(com.frank.cleantvplayer.util.HlsDiagnosticsHelper.getDiagnosticsReport()).append("\n")

        val scrollView = ScrollView(requireContext()).apply {
            val tv = TextView(requireContext()).apply {
                text = sb.toString().trimEnd()
                textSize = 14f
                setPadding(40, 20, 40, 20)
                setTextColor(ContextCompat.getColor(context, R.color.text_white))
            }
            addView(tv)
        }

        AlertDialog.Builder(requireContext())
            .setTitle("Backend Diagnostics")
            .setView(scrollView)
            .setPositiveButton("Refresh All") { _, _ ->
                rowsAdapter.clear()
                loadData()
                Toast.makeText(requireContext(), "Refreshing endpoints...", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showServerSettingsDialog() {
        val config = ProviderConfig.load(requireContext())
        val layout = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        val etBaseUrl = EditText(requireContext()).apply {
            hint = "Base API URL (e.g. https://api.viu.rs/api)"
            setText(config.baseUrl)
        }
        val etUserAgent = EditText(requireContext()).apply {
            hint = "Custom User-Agent"
            setText(config.userAgent)
        }

        layout.addView(etBaseUrl)
        layout.addView(etUserAgent)

        AlertDialog.Builder(requireContext())
            .setTitle("Provider Server Settings")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val newUrl = etBaseUrl.text.toString().trim()
                val newUa = etUserAgent.text.toString().trim()
                ProviderConfig.saveOverrides(requireContext(), newUrl, newUa)
                MediaApiClient.getInstance(requireContext()).reloadConfig()
                Toast.makeText(requireContext(), "Settings saved. Refreshing...", Toast.LENGTH_SHORT).show()
                rowsAdapter.clear()
                loadData()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
