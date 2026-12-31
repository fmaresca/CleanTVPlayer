package com.frank.cleantvplayer.ui.phone

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.LinearLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.GlobalSearchHelper
import com.frank.cleantvplayer.data.LiveSearchResult
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.SearchHistoryRepository
import com.frank.cleantvplayer.databinding.ActivityPhoneSearchBinding
import com.frank.cleantvplayer.ui.PlaybackActivity
import com.frank.cleantvplayer.ui.VideoDetailsActivity
import com.frank.cleantvplayer.ui.search.VoiceSearchHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhoneSearchActivity : FragmentActivity() {
    private lateinit var binding: ActivityPhoneSearchBinding
    private lateinit var authRepository: AuthRepository
    private lateinit var moviesAdapter: PhoneMediaAdapter
    private lateinit var seriesAdapter: PhoneMediaAdapter
    private lateinit var liveAdapter: PhoneLiveSearchAdapter
    private var searchJob: Job? = null

    private val voiceSearchLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val topQuery = VoiceSearchHelper.extractQuery(result)
        if (!topQuery.isNullOrBlank()) {
            binding.etSearchQuery.setText(topQuery)
            binding.etSearchQuery.setSelection(topQuery.length)
            searchJob?.cancel()
            performSearch(topQuery)
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        binding = ActivityPhoneSearchBinding.inflate(layoutInflater)
        setContentView(binding.root)
        val rootGroup = binding.root as? android.view.ViewGroup
        com.frank.cleantvplayer.util.WindowInsetsHelper.applyEdgeToEdge(
            this,
            binding.root,
            rootGroup?.getChildAt(0),
            rootGroup?.getChildAt(rootGroup.childCount - 1)
        )

        authRepository = AuthRepository(this)
        setupUI()
        showRecentSearches()
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this).addChangeListener(favoritesChangeListener)
    }

    private val favoritesChangeListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed && ::liveAdapter.isInitialized) {
                liveAdapter.notifyDataSetChanged()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::liveAdapter.isInitialized) {
            liveAdapter.notifyDataSetChanged()
        }
    }

    override fun onDestroy() {
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(this).removeChangeListener(favoritesChangeListener)
        super.onDestroy()
    }

    private fun setupUI() {
        binding.btnSearchBack.setOnClickListener { finish() }

        moviesAdapter = PhoneMediaAdapter { item -> openVodDetails(item) }
        seriesAdapter = PhoneMediaAdapter { item -> openVodDetails(item) }
        liveAdapter = PhoneLiveSearchAdapter { live -> openLivePlayback(live) }

        binding.rvMoviesResults.layoutManager = GridLayoutManager(this, 3)
        binding.rvMoviesResults.adapter = moviesAdapter

        binding.rvSeriesResults.layoutManager = GridLayoutManager(this, 3)
        binding.rvSeriesResults.adapter = seriesAdapter

        binding.rvLiveResults.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvLiveResults.adapter = liveAdapter

        binding.btnClearSearch.setOnClickListener {
            binding.etSearchQuery.setText("")
        }

        binding.btnVoiceSearch.setOnClickListener {
            startVoiceSearch()
        }

        binding.etSearchQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim() ?: ""
                binding.btnClearSearch.visibility = if (query.isNotEmpty()) View.VISIBLE else View.GONE
                debounceSearch(query)
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.etSearchQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                val query = binding.etSearchQuery.text.toString().trim()
                searchJob?.cancel()
                performSearch(query)
                true
            } else false
        }
    }

    private fun openVodDetails(item: MediaItem) {
        val intent = Intent(this, PhoneDetailsActivity::class.java).apply {
            putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
            putExtra(PlaybackActivity.EXTRA_TITLE, item.title)
            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, item.type)
            putExtra(PlaybackActivity.EXTRA_POSTER_URL, item.posterUrl)
            item.streamId?.let { putExtra(PlaybackActivity.EXTRA_STREAM_ID, it) }
        }
        startActivity(intent)
    }

    private fun openLivePlayback(live: LiveSearchResult) {
        val ch = live.channel
        val imp = live.importedChannel
        val intent = Intent(this, PlaybackActivity::class.java).apply {
            putExtra(PlaybackActivity.EXTRA_TITLE, live.name)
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

    private fun showRecentSearches() {
        val recents = SearchHistoryRepository.getInstance(this).getRecentSearches()
        binding.recentChipsContainer.removeAllViews()
        if (recents.isEmpty()) {
            binding.llRecentSearches.visibility = View.GONE
            binding.tvSearchEmpty.visibility = View.VISIBLE
            binding.tvSearchEmpty.text = "Type above or use voice to search"
            return
        }

        binding.llRecentSearches.visibility = View.VISIBLE
        binding.tvSearchEmpty.visibility = View.GONE
        val cardColor = ContextCompat.getColor(this, R.color.card_background)
        val whiteColor = ContextCompat.getColor(this, R.color.text_white)

        recents.forEach { term ->
            val chip = Button(this).apply {
                text = term
                textSize = 12f
                isAllCaps = false
                minHeight = 0
                minWidth = 0
                setPadding(28, 12, 28, 12)
                setTextColor(whiteColor)
                backgroundTintList = ColorStateList.valueOf(cardColor)
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.marginEnd = 16
                layoutParams = lp
                setOnClickListener {
                    binding.etSearchQuery.setText(term)
                    binding.etSearchQuery.setSelection(term.length)
                    searchJob?.cancel()
                    performSearch(term)
                }
            }
            binding.recentChipsContainer.addView(chip)
        }
    }

    private fun debounceSearch(query: String) {
        searchJob?.cancel()
        if (query.length < 2) {
            clearSections()
            showRecentSearches()
            return
        }

        searchJob = lifecycleScope.launch {
            delay(400)
            performSearch(query)
        }
    }

    private fun clearSections() {
        moviesAdapter.updateItems(emptyList())
        seriesAdapter.updateItems(emptyList())
        liveAdapter.updateItems(emptyList())
        binding.llMoviesSection.visibility = View.GONE
        binding.llSeriesSection.visibility = View.GONE
        binding.llLiveSection.visibility = View.GONE
    }

    private fun performSearch(query: String) {
        if (query.isBlank()) return
        SearchHistoryRepository.getInstance(this).addSearch(query)
        binding.llRecentSearches.visibility = View.GONE
        binding.pbSearchLoading.visibility = View.VISIBLE
        binding.tvSearchEmpty.visibility = View.GONE

        lifecycleScope.launch(Dispatchers.IO) {
            val results = GlobalSearchHelper.search(this@PhoneSearchActivity, query, authRepository.token)
            withContext(Dispatchers.Main) {
                binding.pbSearchLoading.visibility = View.GONE

                moviesAdapter.updateItems(results.movies)
                binding.llMoviesSection.visibility = if (results.movies.isNotEmpty()) View.VISIBLE else View.GONE

                seriesAdapter.updateItems(results.series)
                binding.llSeriesSection.visibility = if (results.series.isNotEmpty()) View.VISIBLE else View.GONE

                liveAdapter.updateItems(results.liveChannels)
                binding.llLiveSection.visibility = if (results.liveChannels.isNotEmpty()) View.VISIBLE else View.GONE

                if (results.isEmpty) {
                    binding.tvSearchEmpty.visibility = View.VISIBLE
                    binding.tvSearchEmpty.text = if (results.hasNetworkError) {
                        "Couldn't load results — check connection"
                    } else {
                        "No results for '$query'"
                    }
                } else {
                    binding.tvSearchEmpty.visibility = View.GONE
                }
            }
        }
    }

    private fun startVoiceSearch() {
        VoiceSearchHelper.launch(
            context = this,
            launcher = voiceSearchLauncher,
            prompt = "Search DaoTV...",
            fallbackFocusView = binding.etSearchQuery
        )
    }
}
