package com.frank.cleantvplayer.ui.phone

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.speech.RecognizerIntent
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.databinding.ActivityPhoneSearchBinding
import com.frank.cleantvplayer.ui.VideoDetailsActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PhoneSearchActivity : FragmentActivity() {
    private lateinit var binding: ActivityPhoneSearchBinding
    private lateinit var apiClient: MediaApiClient
    private lateinit var authRepository: AuthRepository
    private lateinit var searchAdapter: PhoneMediaAdapter
    private var searchJob: Job? = null

    companion object {
        private const val REQUEST_SPEECH = 9002
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        binding = ActivityPhoneSearchBinding.inflate(layoutInflater)
        setContentView(binding.root)

        apiClient = MediaApiClient.getInstance(this)
        authRepository = AuthRepository(this)

        setupUI()
    }

    private fun setupUI() {
        binding.btnSearchBack.setOnClickListener { finish() }

        searchAdapter = PhoneMediaAdapter { item ->
            val intent = Intent(this, PhoneDetailsActivity::class.java).apply {
                putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
            }
            startActivity(intent)
        }

        binding.rvSearchResults.layoutManager = GridLayoutManager(this, 3)
        binding.rvSearchResults.adapter = searchAdapter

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
                performSearch(query)
                true
            } else false
        }
    }

    private fun debounceSearch(query: String) {
        searchJob?.cancel()
        if (query.length < 2) {
            searchAdapter.updateItems(emptyList())
            val recents = com.frank.cleantvplayer.data.SearchHistoryRepository.getInstance(this).getRecentSearches()
            binding.tvSearchEmpty.visibility = View.VISIBLE
            if (recents.isNotEmpty()) {
                binding.tvSearchEmpty.text = "Recent Searches:\n" + recents.joinToString(" • ")
            } else {
                binding.tvSearchEmpty.text = "Type above or use voice to search"
            }
            return
        }

        searchJob = lifecycleScope.launch {
            delay(400)
            performSearch(query)
        }
    }

    private fun performSearch(query: String) {
        if (query.isBlank()) return
        com.frank.cleantvplayer.data.SearchHistoryRepository.getInstance(this).addSearch(query)
        binding.pbSearchLoading.visibility = View.VISIBLE
        binding.tvSearchEmpty.visibility = View.GONE

        lifecycleScope.launch(Dispatchers.IO) {
            val results = apiClient.search(query, authRepository.token)
            withContext(Dispatchers.Main) {
                binding.pbSearchLoading.visibility = View.GONE
                searchAdapter.updateItems(results)

                if (results.isEmpty()) {
                    binding.tvSearchEmpty.visibility = View.VISIBLE
                    binding.tvSearchEmpty.text = "No results found for '$query'"
                } else {
                    binding.tvSearchEmpty.visibility = View.GONE
                }
            }
        }
    }

    private fun startVoiceSearch() {
        try {
            val isThaiEnabled = com.frank.cleantvplayer.util.FallbackPreferences.isThaiVoiceSearchEnabled(this)
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                if (isThaiEnabled) {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, "th-TH")
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "th-TH")
                    putExtra(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES, arrayListOf("th-TH", "en-US"))
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Search DaoTV (Thai/English)...")
                } else {
                    putExtra(RecognizerIntent.EXTRA_PROMPT, "Search DaoTV...")
                }
            }
            startActivityForResult(intent, REQUEST_SPEECH)
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "Voice search unavailable on this device", Toast.LENGTH_SHORT).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_SPEECH && data != null) {
            val matches = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val spoken = matches?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                binding.etSearchQuery.setText(spoken)
                binding.etSearchQuery.setSelection(spoken.length)
                performSearch(spoken)
            }
        }
    }
}
