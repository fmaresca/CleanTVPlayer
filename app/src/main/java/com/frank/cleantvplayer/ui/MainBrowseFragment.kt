package com.frank.cleantvplayer.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.leanback.app.BrowseSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.lifecycle.lifecycleScope
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.dvr.DvrManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainBrowseFragment : BrowseSupportFragment() {
    private lateinit var authRepository: AuthRepository
    private lateinit var apiClient: MediaApiClient
    private lateinit var rowsAdapter: ArrayObjectAdapter

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        authRepository = AuthRepository(requireContext())
        apiClient = MediaApiClient.getInstance(requireContext())

        setupUIElements()
        loadData()
    }

    override fun onResume() {
        super.onResume()
        refreshContinueWatchingRow()
        refreshDvrRow()
    }

    private fun setupUIElements() {
        title = "CleanTVPlayer"
        headersState = HEADERS_ENABLED
        isHeadersTransitionOnBackEnabled = true
        brandColor = ContextCompat.getColor(requireContext(), R.color.background_dark)
        searchAffordanceColor = ContextCompat.getColor(requireContext(), R.color.accent_blue)

        setOnSearchClickedListener {
            startActivity(Intent(requireContext(), SearchActivity::class.java))
        }

        rowsAdapter = ArrayObjectAdapter(ListRowPresenter())
        adapter = rowsAdapter

        onItemViewClickedListener = androidx.leanback.widget.OnItemViewClickedListener { _, item, _, _ ->
            when (item) {
                is PlaybackPosition -> {
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        putExtra(PlaybackActivity.EXTRA_STREAM_URL, item.streamUrl)
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, item.streamId)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, item.id)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl)
                    }
                    startActivity(intent)
                }
                is MediaItem -> {
                    val intent = Intent(requireContext(), VideoDetailsActivity::class.java).apply {
                        putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
                    }
                    startActivity(intent)
                }
                is Channel -> {
                    val intent = Intent(requireContext(), EpgActivity::class.java).apply {
                        putExtra("extra_channel", item)
                    }
                    startActivity(intent)
                }
                is DvrRecording -> {
                    showDvrActionDialog(item)
                }
                is String -> {
                    handleSettingsAction(item)
                }
            }
        }
    }

    private fun loadData() {
        lifecycleScope.launch(Dispatchers.IO) {
            val token = authRepository.token
            val cardPresenter = CardPresenter()

            // 0. Continue Watching (if any)
            withContext(Dispatchers.Main) {
                refreshContinueWatchingRow()
            }

            // 1. Featured / Home
            val categories = apiClient.getHome(token)
            withContext(Dispatchers.Main) {
                categories.forEachIndexed { index, category ->
                    val rowAdapter = ArrayObjectAdapter(cardPresenter)
                    category.items.forEach { rowAdapter.add(it) }
                    rowsAdapter.add(ListRow(HeaderItem((index + 100).toLong(), category.title), rowAdapter))
                }
            }

            // 2. Movies
            val movies = apiClient.getMovies("", token)
            withContext(Dispatchers.Main) {
                if (movies.isNotEmpty()) {
                    val rowAdapter = ArrayObjectAdapter(cardPresenter)
                    movies.forEach { rowAdapter.add(it) }
                    rowsAdapter.add(ListRow(HeaderItem(200, "Movies"), rowAdapter))
                }
            }

            // 3. Shows / Series
            val series = apiClient.getSeries("", token)
            withContext(Dispatchers.Main) {
                if (series.isNotEmpty()) {
                    val rowAdapter = ArrayObjectAdapter(cardPresenter)
                    series.forEach { rowAdapter.add(it) }
                    rowsAdapter.add(ListRow(HeaderItem(201, "Shows & Series"), rowAdapter))
                }
            }

            // 4. Live TV Channels / EPG
            val channels = apiClient.getLiveChannels(token)
            withContext(Dispatchers.Main) {
                if (channels.isNotEmpty()) {
                    val rowAdapter = ArrayObjectAdapter(cardPresenter)
                    channels.forEach { rowAdapter.add(it) }
                    rowsAdapter.add(ListRow(HeaderItem(202, "Live TV / EPG Guide"), rowAdapter))
                }
            }

            withContext(Dispatchers.Main) {
                // 5. DVR Recordings
                refreshDvrRow()

                // 6. Settings & Logout
                val settingsAdapter = ArrayObjectAdapter(cardPresenter)
                settingsAdapter.add("Live TV EPG Guide")
                settingsAdapter.add("Logout")
                rowsAdapter.add(ListRow(HeaderItem(999, "Options & Settings"), settingsAdapter))
            }
        }
    }

    private fun refreshContinueWatchingRow() {
        val repo = PlaybackPositionRepository.getInstance(requireContext())
        val cwItems = repo.getAllContinueWatching()
        val cardPresenter = CardPresenter()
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
            if (existingIndex >= 0) {
                rowsAdapter.replace(existingIndex, cwListRow)
            } else {
                rowsAdapter.add(0, cwListRow)
            }
        } else if (existingIndex >= 0) {
            rowsAdapter.removeItems(existingIndex, 1)
        }
    }

    private fun refreshDvrRow() {
        val recordings = DvrManager.getRecordings(requireContext())
        val cardPresenter = CardPresenter()
        val dvrRowAdapter = ArrayObjectAdapter(cardPresenter)
        recordings.forEach { dvrRowAdapter.add(it) }

        // Find or replace row with ID 500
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
                            if (DvrManager.deleteRecording(recording)) {
                                repo.clearPosition(recording.id)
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
                            if (DvrManager.deleteRecording(recording)) {
                                repo.clearPosition(recording.id)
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
            "Logout" -> {
                authRepository.logout()
                startActivity(Intent(requireContext(), LoginActivity::class.java))
                requireActivity().finish()
            }
            "Live TV EPG Guide" -> {
                startActivity(Intent(requireContext(), EpgActivity::class.java))
            }
        }
    }
}
