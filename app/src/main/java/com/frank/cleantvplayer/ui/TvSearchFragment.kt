package com.frank.cleantvplayer.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TvSearchFragment : SearchSupportFragment(), SearchSupportFragment.SearchResultProvider {
    private lateinit var rowsAdapter: ArrayObjectAdapter
    private lateinit var authRepository: AuthRepository
    private var debounceJob: Job? = null

    companion object {
        private const val REQUEST_SPEECH = 9001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        authRepository = AuthRepository(requireContext())

        rowsAdapter = ArrayObjectAdapter(ListRowPresenter())
        setSearchResultProvider(this)

        setOnItemViewClickedListener { _, item, _, _ ->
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
        try {
            val isThaiEnabled = com.frank.cleantvplayer.util.FallbackPreferences.isThaiVoiceSearchEnabled(requireContext())
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                if (isThaiEnabled) {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "th-TH")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "th-TH")
                    putExtra(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES, arrayListOf("th-TH", "en-US"))
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Search movies, shows, or channels (Thai/English)...")
                } else {
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Search movies, shows, or channels...")
                }
            }
            startActivityForResult(intent, REQUEST_SPEECH)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(requireContext(), "Voice recognition service not available on this device", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_SPEECH && data != null) {
            val results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val topQuery = results?.firstOrNull()
            if (!topQuery.isNullOrBlank()) {
                setSearchQuery(topQuery, true)
            }
        }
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
                val cardPresenter = CardPresenter()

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
