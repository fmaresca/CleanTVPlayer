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
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class TvSearchFragment : SearchSupportFragment(), SearchSupportFragment.SearchResultProvider {
    private lateinit var rowsAdapter: ArrayObjectAdapter
    private lateinit var apiClient: MediaApiClient
    private lateinit var authRepository: AuthRepository

    companion object {
        private const val REQUEST_SPEECH = 9001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        apiClient = MediaApiClient.getInstance(requireContext())
        authRepository = AuthRepository(requireContext())

        rowsAdapter = ArrayObjectAdapter(ListRowPresenter())
        setSearchResultProvider(this)

        setOnItemViewClickedListener { _, item, _, _ ->
            if (item is MediaItem) {
                val intent = Intent(requireContext(), VideoDetailsActivity::class.java).apply {
                    putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
                }
                startActivity(intent)
            }
        }

        setSpeechRecognitionCallback {
            startBilingualVoiceSearch()
        }
    }

    private fun startBilingualVoiceSearch() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                // Thai primary with English fallback
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "th-TH")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "th-TH")
                putExtra(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES, arrayListOf("th-TH", "en-US"))
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Search movies, shows, or channels (Thai/English)...")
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
        return true
    }

    override fun onQueryTextSubmit(query: String?): Boolean {
        if (!query.isNullOrBlank()) {
            performSearch(query)
        }
        return true
    }

    private fun performSearch(query: String) {
        rowsAdapter.clear()
        lifecycleScope.launch(Dispatchers.IO) {
            val items = apiClient.search(query, authRepository.token)
            withContext(Dispatchers.Main) {
                val cardPresenter = CardPresenter()
                val searchRowAdapter = ArrayObjectAdapter(cardPresenter)
                items.forEach { searchRowAdapter.add(it) }

                val header = HeaderItem(0, "Search Results for '$query' (${items.size})")
                rowsAdapter.add(ListRow(header, searchRowAdapter))

                if (items.isEmpty()) {
                    Toast.makeText(requireContext(), "No results found for '$query'", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
