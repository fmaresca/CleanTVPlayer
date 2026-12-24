package com.frank.cleantvplayer.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.leanback.app.SearchSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.ObjectAdapter
import androidx.lifecycle.lifecycleScope
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.GlobalSearchHelper
import com.frank.cleantvplayer.data.LiveSearchResult
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.SearchHistoryRepository
import com.frank.cleantvplayer.ui.search.VoiceSearchHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TvSearchFragment : SearchSupportFragment(), SearchSupportFragment.SearchResultProvider {
    private lateinit var rowsAdapter: ArrayObjectAdapter
    private lateinit var authRepository: AuthRepository
    private var debounceJob: Job? = null
    private var lastFocusedRowPos: Int = 0
    private var lastFocusedCardPos: Int = 0
    private var pendingRestoreSearchFocus: Boolean = false

    private val voiceSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val topQuery = VoiceSearchHelper.extractQuery(result)
        if (!topQuery.isNullOrBlank()) {
            setSearchQuery(topQuery, true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authRepository = AuthRepository(requireContext())

        rowsAdapter = ArrayObjectAdapter(ListRowPresenter())
        setSearchResultProvider(this)

        setOnItemViewClickedListener { _, item, _, row ->
            captureSearchFocus(row)
            when (item) {
                is MediaItem -> {
                    val intent = Intent(requireContext(), VideoDetailsActivity::class.java).apply {
                        putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
                    }
                    startActivity(intent)
                }
                is LiveSearchResult -> {
                    val ch = item.channel
                    val imp = item.importedChannel
                    val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                        putExtra(PlaybackActivity.EXTRA_TITLE, item.name)
                        putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                        if (ch != null) {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, ch.streamUrl)
                            putExtra(PlaybackActivity.EXTRA_STREAM_ID, ch.streamId)
                            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, ch.id)
                            putExtra(PlaybackActivity.EXTRA_POSTER_URL, ch.logoUrl)
                        } else if (imp != null) {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, imp.streamUrl)
                            putExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
                            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, "imported_${imp.name.hashCode()}")
                            putExtra(PlaybackActivity.EXTRA_POSTER_URL, imp.logoUrl)
                            putExtra(PlaybackActivity.EXTRA_IS_IMPORTED, true)
                        }
                    }
                    startActivity(intent)
                }
                is String -> setSearchQuery(item, true)
            }
        }

        setSpeechRecognitionCallback {
            startBilingualVoiceSearch()
        }

        showRecentSearchesRow()
    }

    private fun captureSearchFocus(clickedRow: androidx.leanback.widget.Row? = null) {
        pendingRestoreSearchFocus = false
        val vGrid = rowsSupportFragment?.verticalGridView ?: return
        val rowPos = if (clickedRow != null) {
            (0 until rowsAdapter.size()).firstOrNull { rowsAdapter.get(it) === clickedRow }
                ?: vGrid.selectedPosition
        } else {
            vGrid.selectedPosition
        }
        if (rowPos !in 0 until rowsAdapter.size()) return
        val rowVh = vGrid.findViewHolderForAdapterPosition(rowPos)
        val hGrid = findHorizontalGrid(rowVh?.itemView)
        val cardPos = hGrid?.selectedPosition ?: 0
        if (cardPos >= 0) {
            lastFocusedRowPos = rowPos
            lastFocusedCardPos = cardPos
            pendingRestoreSearchFocus = true
        }
    }

    private fun findHorizontalGrid(root: android.view.View?): androidx.leanback.widget.HorizontalGridView? {
        if (root == null) return null
        if (root is androidx.leanback.widget.HorizontalGridView) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findHorizontalGrid(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    override fun onPause() {
        val focused = activity?.currentFocus ?: view?.findFocus()
        if (focused != null && findHorizontalGrid(rowsSupportFragment?.verticalGridView) != null) {
            captureSearchFocus()
        } else {
            pendingRestoreSearchFocus = false
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (pendingRestoreSearchFocus && rowsAdapter.size() > 0) {
            pendingRestoreSearchFocus = false
            val targetRow = lastFocusedRowPos.coerceIn(0, rowsAdapter.size() - 1)
            val rowAdapter = (rowsAdapter.get(targetRow) as? ListRow)?.adapter
            val rowSize = rowAdapter?.size() ?: 0
            val targetCard = if (rowSize > 0) lastFocusedCardPos.coerceIn(0, rowSize - 1) else 0
            val vGrid = rowsSupportFragment?.verticalGridView ?: return
            vGrid.selectedPosition = targetRow
            vGrid.post {
                val rowVh = vGrid.findViewHolderForAdapterPosition(targetRow)
                val hGrid = findHorizontalGrid(rowVh?.itemView)
                if (hGrid != null && rowSize > 0) {
                    hGrid.selectedPosition = targetCard
                    hGrid.findViewHolderForAdapterPosition(targetCard)?.itemView?.requestFocus()
                        ?: hGrid.requestFocus()
                }
            }
        }
    }

    private fun showRecentSearchesRow() {
        rowsAdapter.clear()
        val recents = SearchHistoryRepository.getInstance(requireContext()).getRecentSearches()
        if (recents.isNotEmpty()) {
            val recentAdapter = ArrayObjectAdapter(CardPresenter())
            recents.forEach { recentAdapter.add(it) }
            rowsAdapter.add(ListRow(HeaderItem(99, "Recent Searches (Click to Search)"), recentAdapter))
        }
    }

    private fun startBilingualVoiceSearch() {
        VoiceSearchHelper.launch(
            context = requireContext(),
            launcher = voiceSearchLauncher,
            prompt = "Search movies, shows, or channels..."
        )
    }

    override fun getResultsAdapter(): ObjectAdapter = rowsAdapter

    override fun onQueryTextChange(newQuery: String?): Boolean {
        val q = newQuery?.trim() ?: ""
        debounceJob?.cancel()
        if (q.length < 2) {
            if (q.isEmpty()) showRecentSearchesRow()
            return true
        }
        debounceJob = lifecycleScope.launch {
            delay(450)
            performSearch(q)
        }
        return true
    }

    override fun onQueryTextSubmit(query: String?): Boolean {
        debounceJob?.cancel()
        if (!query.isNullOrBlank()) {
            performSearch(query.trim())
        }
        return true
    }

    private fun performSearch(query: String) {
        SearchHistoryRepository.getInstance(requireContext()).addSearch(query)
        lifecycleScope.launch(Dispatchers.IO) {
            val results = GlobalSearchHelper.search(requireContext(), query, authRepository.token)
            withContext(Dispatchers.Main) {
                if (!isAdded) return@withContext
                rowsAdapter.clear()
                val cardPresenter = CardPresenter(
                    onFavoriteToggle = { item, triggerView ->
                        val ctx = context ?: return@CardPresenter false
                        when (item) {
                            is com.frank.cleantvplayer.data.Channel -> {
                                com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleChannel(ctx, item, triggerView) { nowFav ->
                                    (triggerView as? android.view.ViewGroup)?.let {
                                        com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(it, nowFav, animate = true)
                                    }
                                }
                                true
                            }
                            is com.frank.cleantvplayer.data.ImportedChannel -> {
                                com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleImportedChannel(ctx, item, triggerView) { nowFav ->
                                    (triggerView as? android.view.ViewGroup)?.let {
                                        com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(it, nowFav, animate = true)
                                    }
                                }
                                true
                            }
                            is MediaItem -> {
                                com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleMedia(ctx, item, triggerView = triggerView) { nowFav ->
                                    (triggerView as? android.view.ViewGroup)?.let {
                                        com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(it, nowFav, animate = true)
                                    }
                                }
                                true
                            }
                            else -> false
                        }
                    }
                )

                if (results.movies.isNotEmpty()) {
                    val moviesAdapter = ArrayObjectAdapter(cardPresenter)
                    results.movies.forEach { moviesAdapter.add(it) }
                    rowsAdapter.add(ListRow(HeaderItem(1, "Movies"), moviesAdapter))
                }

                if (results.series.isNotEmpty()) {
                    val seriesAdapter = ArrayObjectAdapter(cardPresenter)
                    results.series.forEach { seriesAdapter.add(it) }
                    rowsAdapter.add(ListRow(HeaderItem(2, "Series"), seriesAdapter))
                }

                if (results.liveChannels.isNotEmpty()) {
                    val liveAdapter = ArrayObjectAdapter(cardPresenter)
                    results.liveChannels.forEach { liveAdapter.add(it) }
                    rowsAdapter.add(ListRow(HeaderItem(3, "Live TV"), liveAdapter))
                }

                if (results.isEmpty) {
                    val emptyAdapter = ArrayObjectAdapter(cardPresenter)
                    val msg = if (results.hasNetworkError) {
                        "Couldn't load results — check connection"
                    } else {
                        "No results for '$query'"
                    }
                    rowsAdapter.add(ListRow(HeaderItem(0, msg), emptyAdapter))
                }
            }
        }
    }
}
