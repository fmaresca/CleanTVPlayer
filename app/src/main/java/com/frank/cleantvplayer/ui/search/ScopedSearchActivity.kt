package com.frank.cleantvplayer.ui.search

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.GlobalSearchHelper
import com.frank.cleantvplayer.data.ImportedChannel
import com.frank.cleantvplayer.data.ImportedChannelRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.SearchMatcher
import com.frank.cleantvplayer.data.WatchLaterRepository
import com.frank.cleantvplayer.dvr.DvrManager
import com.frank.cleantvplayer.dvr.DvrScheduler
import com.frank.cleantvplayer.ui.PlaybackActivity
import com.frank.cleantvplayer.ui.VideoDetailsActivity
import com.frank.cleantvplayer.ui.phone.PhoneDetailsActivity
import com.frank.cleantvplayer.util.DeviceModeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Reusable D-pad-native & touch-friendly category-scoped + global ("Everything") search screen.
 */
class ScopedSearchActivity : FragmentActivity() {

    companion object {
        const val EXTRA_CATEGORY = "extra_category"
        const val EXTRA_INITIAL_QUERY = "extra_initial_query"

        const val CAT_EVERYTHING = "everything"
        const val CAT_LIVE = "live"
        const val CAT_FAVORITE_LIVE = "favorite_live"
        const val CAT_FAVORITES = "favorites"
        const val CAT_MOVIES = "movies"
        const val CAT_SERIES = "series"
        const val CAT_WATCHLIST = "watchlist"
        const val CAT_CONTINUE_WATCHING = "continue_watching"
        const val CAT_DVR = "dvr"
        const val CAT_IMPORTED = "imported"
        private const val MAX_QUERY_LENGTH = 120

        val ALLOWED_CATEGORIES = setOf(
            CAT_EVERYTHING, CAT_LIVE, CAT_FAVORITE_LIVE, CAT_FAVORITES,
            CAT_MOVIES, CAT_SERIES, CAT_CONTINUE_WATCHING,
            CAT_DVR, CAT_IMPORTED
        )

        fun sanitizeQuery(raw: String?): String? {
            val trimmed = raw?.replace(Regex("[\\p{Cntrl}&&[^\r\n\t]]"), "")?.trim() ?: return null
            if (trimmed.isEmpty()) return null
            var end = minOf(trimmed.length, MAX_QUERY_LENGTH)
            if (end < trimmed.length && Character.isHighSurrogate(trimmed[end - 1])) {
                end--
            }
            return trimmed.substring(0, end).takeIf { it.isNotEmpty() }
        }

        internal fun resolveCategoryExtra(raw: String?): String {
            val trimmed = raw?.trim()
            return if (trimmed != null && trimmed in ALLOWED_CATEGORIES) trimmed else CAT_EVERYTHING
        }

        internal fun resolveCategoryFromIntent(intent: Intent?): String {
            return resolveCategoryExtra(intent?.getStringExtra(EXTRA_CATEGORY))
        }

        fun createIntent(
            context: Context,
            category: String,
            initialQuery: String? = null
        ): Intent {
            val safeCategory = if (category in ALLOWED_CATEGORIES) category else CAT_EVERYTHING
            val safeQuery = sanitizeQuery(initialQuery)
            return Intent(context, ScopedSearchActivity::class.java).apply {
                action = Intent.ACTION_SEARCH
                setPackage(context.packageName)
                putExtra(EXTRA_CATEGORY, safeCategory)
                if (safeQuery != null) {
                    putExtra(EXTRA_INITIAL_QUERY, safeQuery)
                }
            }
        }
    }

    sealed class SearchRow {
        data class GroupHeader(val title: String) : SearchRow()
        data class ChannelRow(val channel: Channel, val listIndex: Int) : SearchRow()
        data class ImportedRow(val channel: ImportedChannel, val listIndex: Int) : SearchRow()
        data class MediaRow(val item: MediaItem) : SearchRow()
        data class DvrRecRow(val rec: DvrRecording) : SearchRow()
        data class DvrRuleRow(val rule: DvrScheduler.SeriesPassRule) : SearchRow()
        data class ContinueRow(val pos: PlaybackPosition) : SearchRow()
    }

    private lateinit var searchBar: CategorySearchBarView
    private lateinit var progressBar: ProgressBar
    private lateinit var rvResults: RecyclerView
    private lateinit var resultsAdapter: ResultsAdapter

    private lateinit var apiClient: MediaApiClient
    private lateinit var authRepository: AuthRepository
    private lateinit var favRepo: FavoritesRepository

    private var category: String = CAT_EVERYTHING
    private var searchJob: Job? = null
    private var lastFocusedResultPos: Int = RecyclerView.NO_POSITION
    private var lastFocusedResultOffset: Int = 0
    private var shouldRestoreResultFocus: Boolean = false
    private var cachedChannels: List<Channel> = emptyList()
    private var cachedVodItems: List<MediaItem> = emptyList()

    private val voiceLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (!::searchBar.isInitialized) return@registerForActivityResult
        val spoken = sanitizeQuery(VoiceSearchHelper.extractQuery(result))
        if (spoken != null) {
            searchBar.setQueryText(spoken, triggerSearch = true, isSubmit = true)
        } else {
            searchBar.focusSearchInput()
        }
    }

    private fun isValidIncomingIntent(incoming: Intent?): Boolean {
        return incoming != null && incoming.action == Intent.ACTION_SEARCH
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!isValidIncomingIntent(intent)) {
            finish()
            return
        }

        val isTv = DeviceModeManager.isTv(this)
        requestedOrientation = if (isTv) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }

        apiClient = MediaApiClient.getInstance(this)
        authRepository = AuthRepository(this)
        favRepo = FavoritesRepository.getInstance(this)

        category = resolveCategoryFromIntent(intent)
        val initialQuery = resolveQueryFromIntent(intent)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@ScopedSearchActivity, R.color.background_dark))
        }

        searchBar = CategorySearchBarView(this).apply {
            configureSearchBarForCategory(this, category)
            onVoiceRequested = { prompt ->
                VoiceSearchHelper.launch(this@ScopedSearchActivity, voiceLauncher, prompt, searchBar.etQuery)
            }
            onQueryChanged = { q, scope, isSubmit ->
                runSearch(q, scope, moveFocusToFirstResult = isSubmit)
            }
            onBackCleared = {
                searchBar.focusSearchInput()
            }
        }
        root.addView(searchBar)

        progressBar = ProgressBar(this).apply {
            visibility = View.GONE
            indeterminateTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this@ScopedSearchActivity, R.color.accent_gold)
            )
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(8)
            }
        }
        root.addView(progressBar)

        resultsAdapter = ResultsAdapter()
        rvResults = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@ScopedSearchActivity)
            adapter = resultsAdapter
            clipToPadding = false
            setPadding(dp(12), dp(8), dp(12), dp(16))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(resultsAdapterView())

        setContentView(root)
        com.frank.cleantvplayer.util.PlayerUxPreferences.applyOverscanPadding(this, root)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::searchBar.isInitialized && searchBar.handleBackPress()) {
                    return
                }
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })

        preloadCategoryData()
        if (!initialQuery.isNullOrBlank()) {
            searchBar.setQueryText(initialQuery, triggerSearch = true, isSubmit = true)
        } else {
            searchBar.focusSearchInput()
        }
        favRepo.addChangeListener(favoritesChangeListener)
    }

    override fun onDestroy() {
        if (::favRepo.isInitialized) {
            favRepo.removeChangeListener(favoritesChangeListener)
        }
        super.onDestroy()
    }

    private fun resultsAdapterView(): RecyclerView = rvResults

    private val favoritesChangeListener: () -> Unit = {
        if (!isFinishing && !isDestroyed && ::resultsAdapter.isInitialized && resultsAdapter.itemCount > 0) {
            resultsAdapter.notifyItemRangeChanged(0, resultsAdapter.itemCount)
        }
    }

    private fun configureSearchBarForCategory(bar: CategorySearchBarView, cat: String) {
        val label = categoryDisplayName(cat)
        val isLiveCat = cat in listOf(CAT_LIVE, CAT_FAVORITE_LIVE, CAT_IMPORTED)
        bar.configure(
            categoryLabel = label,
            historyScopeKey = "cat_$cat",
            hintText = "🔍 Search $label...",
            allowEverythingScope = cat != CAT_EVERYTHING,
            quickChips = if (isLiveCat) listOf("New York", "Los Angeles", "News", "Sports", "Local") else emptyList()
        )
        bar.setScope(
            if (cat == CAT_EVERYTHING) {
                CategorySearchBarView.SearchScope.EVERYTHING
            } else {
                CategorySearchBarView.SearchScope.THIS_CATEGORY
            }
        )
        if (isLiveCat && cachedChannels.isNotEmpty()) {
            bar.setQuickChips(SearchMatcher.extractQuickFilterChips(cachedChannels))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (!isValidIncomingIntent(intent)) return
        setIntent(intent)
        if (!::searchBar.isInitialized) return
        category = resolveCategoryFromIntent(intent)
        configureSearchBarForCategory(searchBar, category)
        preloadCategoryData()
        val q = resolveQueryFromIntent(intent)
        if (!q.isNullOrBlank()) {
            searchBar.setQueryText(q, triggerSearch = true, isSubmit = true)
        } else {
            searchBar.clearQueryAndNotify()
            searchBar.focusSearchInput()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH && ::searchBar.isInitialized) {
            searchBar.focusSearchInput()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun resolveQueryFromIntent(intent: Intent?): String? {
        return sanitizeQuery(
            intent?.getStringExtra(EXTRA_INITIAL_QUERY)?.takeIf { it.isNotBlank() }
                ?: intent?.getStringExtra(SearchManager.QUERY)?.takeIf { it.isNotBlank() }
        )
    }

    private fun categoryDisplayName(cat: String): String = when (cat) {
        CAT_LIVE -> "Live Channels"
        CAT_FAVORITE_LIVE -> "Favorite Live TV"
        CAT_FAVORITES -> "Favorites"
        CAT_MOVIES -> "Movies"
        CAT_SERIES -> "Shows & Series"
        CAT_CONTINUE_WATCHING -> "Continue Watching"
        CAT_DVR -> "DVR & Downloads"
        CAT_IMPORTED -> "Imported Channels"
        else -> "Everything"
    }

    private fun preloadCategoryData() {
        val token = authRepository.token
        if (token.isBlank()) return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                if (cachedChannels.isEmpty()) {
                    val channels = apiClient.getLiveChannels(token)
                    cachedChannels = channels
                    GlobalSearchHelper.updateCachedProviderChannels(channels)
                }
                if (category in listOf(CAT_MOVIES, CAT_SERIES, CAT_FAVORITES)) {
                    val categories = apiClient.getHome(token)
                    cachedVodItems = categories.flatMap { it.items }.distinctBy { "${it.type}_${it.id}" }
                }
                withContext(Dispatchers.Main) {
                    if (category in listOf(CAT_LIVE, CAT_FAVORITE_LIVE)) {
                        val chips = SearchMatcher.extractQuickFilterChips(cachedChannels)
                        searchBar.setQuickChips(chips)
                    }
                    if (searchBar.getQuery().isNotBlank()) {
                        runSearch(searchBar.getQuery(), searchBar.getScope(), moveFocusToFirstResult = false)
                    }
                }
            } catch (_: Throwable) {}
        }
    }

    override fun onPause() {
        shouldRestoreResultFocus = false
        if (::rvResults.isInitialized) {
            val focused = currentFocus
            if (focused != null) {
                val vh = rvResults.findContainingViewHolder(focused)
                if (vh != null && vh.bindingAdapterPosition != RecyclerView.NO_POSITION) {
                    lastFocusedResultPos = vh.bindingAdapterPosition
                    lastFocusedResultOffset = vh.itemView.top
                    shouldRestoreResultFocus = true
                }
            }
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (shouldRestoreResultFocus && ::rvResults.isInitialized && resultsAdapter.itemCount > 0) {
            shouldRestoreResultFocus = false
            val target = lastFocusedResultPos.coerceIn(0, resultsAdapter.itemCount - 1)
            val offset = lastFocusedResultOffset
            val lm = rvResults.layoutManager as? LinearLayoutManager
            lm?.scrollToPositionWithOffset(target, offset)
            rvResults.post {
                rvResults.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                    ?: rvResults.requestFocus()
            }
        }
    }

    private fun runSearch(
        query: String,
        scope: CategorySearchBarView.SearchScope,
        moveFocusToFirstResult: Boolean
    ) {
        searchJob?.cancel()
        if (query.isBlank()) {
            resultsAdapter.submitList(emptyList())
            searchBar.updateResultStatus(0)
            progressBar.visibility = View.GONE
            return
        }

        progressBar.visibility = View.VISIBLE
        searchJob = lifecycleScope.launch {
            val rows = withContext(Dispatchers.Default) {
                val effectiveEverything = scope == CategorySearchBarView.SearchScope.EVERYTHING || category == CAT_EVERYTHING
                if (effectiveEverything) {
                    buildEverythingRows(query)
                } else {
                    buildScopedRows(category, query)
                }
            }
            progressBar.visibility = View.GONE
            resultsAdapter.submitList(rows)
            val resultCount = rows.count { it !is SearchRow.GroupHeader }
            searchBar.updateResultStatus(resultCount, if (category in listOf(CAT_LIVE, CAT_FAVORITE_LIVE)) "channels" else "results")
            if (moveFocusToFirstResult && resultCount > 0) {
                rvResults.post {
                    val firstSelectable = rows.indexOfFirst { it !is SearchRow.GroupHeader }.coerceAtLeast(0)
                    rvResults.findViewHolderForAdapterPosition(firstSelectable)?.itemView?.requestFocus()
                        ?: rvResults.requestFocus()
                }
            }
        }
    }

    private suspend fun buildEverythingRows(query: String): List<SearchRow> {
        val merged = withContext(Dispatchers.IO) {
            GlobalSearchHelper.search(this@ScopedSearchActivity, query, authRepository.token)
        }
        val rows = mutableListOf<SearchRow>()
        if (merged.liveChannels.isNotEmpty()) {
            val dedupedLive = merged.liveChannels.distinctBy {
                if (it.isImported) "imp_${it.importedChannel?.id ?: it.name}" else "ch_${it.channel?.id ?: it.name}"
            }
            val shownLive = dedupedLive.take(80)
            val liveHeader = if (dedupedLive.size > shownLive.size) {
                "Live TV (Showing ${shownLive.size} of ${dedupedLive.size})"
            } else {
                "Live TV (${dedupedLive.size})"
            }
            rows.add(SearchRow.GroupHeader(liveHeader))
            shownLive.forEachIndexed { idx, res ->
                res.channel?.let { rows.add(SearchRow.ChannelRow(it, idx + 1)) }
                res.importedChannel?.let { rows.add(SearchRow.ImportedRow(it, idx + 1)) }
            }
        }
        if (merged.movies.isNotEmpty()) {
            val dedupedMovies = merged.movies.distinctBy { "${it.type}_${it.id}" }
            val shownMovies = dedupedMovies.take(60)
            val movieHeader = if (dedupedMovies.size > shownMovies.size) {
                "Movies (Showing ${shownMovies.size} of ${dedupedMovies.size})"
            } else {
                "Movies (${dedupedMovies.size})"
            }
            rows.add(SearchRow.GroupHeader(movieHeader))
            shownMovies.forEach { rows.add(SearchRow.MediaRow(it)) }
        }
        if (merged.series.isNotEmpty()) {
            val dedupedSeries = merged.series.distinctBy { "${it.type}_${it.id}" }
            val shownSeries = dedupedSeries.take(60)
            val seriesHeader = if (dedupedSeries.size > shownSeries.size) {
                "Series & Shows (Showing ${shownSeries.size} of ${dedupedSeries.size})"
            } else {
                "Series & Shows (${dedupedSeries.size})"
            }
            rows.add(SearchRow.GroupHeader(seriesHeader))
            shownSeries.forEach { rows.add(SearchRow.MediaRow(it)) }
        }
        return rows
    }

    private suspend fun buildScopedRows(cat: String, query: String): List<SearchRow> {
        val token = authRepository.token
        val rows = mutableListOf<SearchRow>()
        when (cat) {
            CAT_LIVE -> {
                val channels = cachedChannels.ifEmpty {
                    withContext(Dispatchers.IO) { apiClient.getLiveChannels(token) }.also { cachedChannels = it }
                }
                val matched = channels.mapIndexedNotNull { idx, ch ->
                    if (SearchMatcher.matchesChannel(ch, query, idx + 1)) SearchRow.ChannelRow(ch, idx + 1) else null
                }.sortedByDescending { SearchMatcher.channelMatchScore(it.channel, query, it.listIndex) }
                rows.addAll(matched.take(150))
            }
            CAT_FAVORITE_LIVE -> {
                val favIds = favRepo.getFavoriteLiveChannelRecords().map { it.id }.toSet()
                val channels = cachedChannels.ifEmpty {
                    withContext(Dispatchers.IO) { apiClient.getLiveChannels(token) }.also { cachedChannels = it }
                }
                val matched = channels.filter { it.id in favIds }
                    .mapIndexedNotNull { idx, ch ->
                        if (SearchMatcher.matchesChannel(ch, query, idx + 1)) SearchRow.ChannelRow(ch, idx + 1) else null
                    }
                rows.addAll(matched.take(150))
            }
            CAT_IMPORTED -> {
                val imported = ImportedChannelRepository.getInstance(this).getChannels()
                imported.forEachIndexed { idx, ch ->
                    if (SearchMatcher.matchesImportedChannel(ch, query, idx + 1)) {
                        rows.add(SearchRow.ImportedRow(ch, idx + 1))
                    }
                }
            }
            CAT_MOVIES, CAT_SERIES -> {
                val wantSeries = cat == CAT_SERIES
                val serverHits = withContext(Dispatchers.IO) {
                    if (token.isNotBlank()) apiClient.search(query, token) else emptyList()
                }.filter { if (wantSeries) it.isSeries else (!it.isSeries && !it.isLive) }
                val localHits = cachedVodItems.filter {
                    (if (wantSeries) it.isSeries else (!it.isSeries && !it.isLive)) &&
                        SearchMatcher.matchesMediaItem(it, query)
                }
                val merged = (serverHits + localHits).distinctBy { "${it.type}_${it.id}" }
                GlobalSearchHelper.sortExactFirst(merged, query) { it.title }
                    .take(120)
                    .forEach { rows.add(SearchRow.MediaRow(it)) }
            }
            CAT_FAVORITES -> {
                val favIds = favRepo.getAllFavoriteRecords().map { it.id }.toSet()
                val matchedVod = cachedVodItems.filter { it.id in favIds && SearchMatcher.matchesMediaItem(it, query) }
                val matchedLive = cachedChannels.filter { it.id in favIds && SearchMatcher.matchesChannel(it, query) }
                matchedLive.forEachIndexed { idx, ch -> rows.add(SearchRow.ChannelRow(ch, idx + 1)) }
                matchedVod.forEach { rows.add(SearchRow.MediaRow(it)) }
            }
            CAT_CONTINUE_WATCHING -> {
                PlaybackPositionRepository.getInstance(this).getAllContinueWatching()
                    .filter { SearchMatcher.matchesPlaybackPosition(it, query) }
                    .forEach { rows.add(SearchRow.ContinueRow(it)) }
            }
            CAT_DVR -> {
                DvrManager.getRecordings(this)
                    .filter { SearchMatcher.matchesDvrRecording(it, query) }
                    .forEach { rows.add(SearchRow.DvrRecRow(it)) }
                DvrScheduler.getSeriesRules(this)
                    .filter { SearchMatcher.matchesDvrRule(it, query) }
                    .forEach { rows.add(SearchRow.DvrRuleRow(it)) }
            }
        }
        return rows
    }

    private fun openChannelPlayback(channel: Channel) {
        startActivity(Intent(this, PlaybackActivity::class.java).apply {
            putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
            putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
            putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
            putExtra(PlaybackActivity.EXTRA_POSTER_URL, channel.logoUrl)
        })
    }

    private fun openImportedPlayback(channel: ImportedChannel) {
        startActivity(Intent(this, PlaybackActivity::class.java).apply {
            putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
            putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, channel.id)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
            putExtra(PlaybackActivity.EXTRA_POSTER_URL, channel.logoUrl)
        })
    }

    private fun openVodDetails(item: MediaItem) {
        val target = if (DeviceModeManager.isTv(this)) {
            VideoDetailsActivity::class.java
        } else {
            PhoneDetailsActivity::class.java
        }
        startActivity(Intent(this, target).apply {
            putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
        })
    }

    inner class ResultsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private val items = mutableListOf<SearchRow>()

        fun submitList(newItems: List<SearchRow>) {
            items.clear()
            items.addAll(newItems)
            notifyDataSetChanged()
        }

        override fun getItemViewType(position: Int): Int {
            return if (items[position] is SearchRow.GroupHeader) 0 else 1
        }

        override fun getItemCount(): Int = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 0) {
                val tv = TextView(parent.context).apply {
                    setTextColor(ContextCompat.getColor(parent.context, R.color.accent_gold))
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(dp(8), dp(12), dp(8), dp(6))
                }
                return object : RecyclerView.ViewHolder(tv) {}
            }
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                isFocusable = true
                isClickable = true
                background = GradientDrawable().apply {
                    setColor(ContextCompat.getColor(parent.context, R.color.card_background))
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), Color.parseColor("#24FFFFFF"))
                }
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(8) }
                setOnFocusChangeListener { v, hasFocus ->
                    (v.background as? GradientDrawable)?.setStroke(
                        dp(if (hasFocus) 2 else 1),
                        if (hasFocus) ContextCompat.getColor(parent.context, R.color.accent_gold) else Color.parseColor("#24FFFFFF")
                    )
                    v.scaleX = if (hasFocus) 1.01f else 1.0f
                    v.scaleY = if (hasFocus) 1.01f else 1.0f
                }
            }
            val isTvThumb = DeviceModeManager.isTv(parent.context)
            val thumbW = dp(if (isTvThumb) 112 else 56)
            val thumbH = dp(if (isTvThumb) 64 else 42)
            val thumb = ImageView(parent.context).apply {
                id = android.R.id.icon
                scaleType = ImageView.ScaleType.CENTER_CROP
                layoutParams = LinearLayout.LayoutParams(thumbW, thumbH).apply { marginEnd = dp(12) }
            }
            val textCol = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val titleTv = TextView(parent.context).apply {
                id = android.R.id.text1
                setTextColor(Color.WHITE)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
            }
            val subTv = TextView(parent.context).apply {
                id = android.R.id.text2
                setTextColor(Color.parseColor("#B8C2CC"))
                textSize = 12f
            }
            textCol.addView(titleTv)
            textCol.addView(subTv)
            val actionBtn = Button(parent.context).apply {
                id = android.R.id.button1
                textSize = 11f
                isAllCaps = false
                minHeight = dp(32)
                minWidth = 0
                setPadding(dp(10), dp(4), dp(10), dp(4))
                visibility = View.GONE
            }
            row.addView(thumb)
            row.addView(textCol)
            row.addView(actionBtn)
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = items[position]
            if (row is SearchRow.GroupHeader) {
                (holder.itemView as TextView).text = row.title
                return
            }
            val container = holder.itemView as LinearLayout
            val thumb = container.findViewById<ImageView>(android.R.id.icon)
            val titleTv = container.findViewById<TextView>(android.R.id.text1)
            val subTv = container.findViewById<TextView>(android.R.id.text2)
            val actionBtn = container.findViewById<Button>(android.R.id.button1)
            actionBtn.visibility = View.GONE

            when (row) {
                is SearchRow.ChannelRow -> {
                    val ch = row.channel
                    val displayName = com.frank.cleantvplayer.data.EpgSanitizer.displayChannelName(ch)
                    titleTv.text = "#${ch.streamId.takeIf { it > 0 } ?: row.listIndex}  $displayName"
                    val info = com.frank.cleantvplayer.data.StationInfoResolver.resolve(ch)
                    val prog = info.nowProgram?.title
                        ?: info.nextProgram?.let { "Next: ${it.title}" }
                        ?: "Guide unavailable"
                    val meta = listOfNotNull(ch.channelId, ch.streamType, prog).filter { it.isNotBlank() }.joinToString(" • ")
                    subTv.text = meta.ifBlank { "Live TV" }
                    thumb.visibility = View.VISIBLE
                    thumb.scaleType = ImageView.ScaleType.FIT_CENTER
                    com.frank.cleantvplayer.util.ChannelLogoHelper.loadChannelLogo(
                        thumb,
                        ch.logoUrl,
                        displayName
                    )
                    container.setOnClickListener { openChannelPlayback(ch) }

                    actionBtn.visibility = View.VISIBLE
                    val isFav = favRepo.isFavorite("LIVE", ch.id)
                    actionBtn.text = if (isFav) "★ Fav" else "☆ Fav"
                    actionBtn.setTextColor(if (isFav) Color.BLACK else Color.WHITE)
                    actionBtn.backgroundTintList = android.content.res.ColorStateList.valueOf(
                        Color.parseColor(if (isFav) "#FFD54F" else "#253042")
                    )
                    actionBtn.setOnClickListener {
                        com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleChannel(
                            this@ScopedSearchActivity,
                            ch,
                            actionBtn
                        ) {
                            notifyItemChanged(holder.bindingAdapterPosition)
                        }
                    }
                    bindFavoriteLongPress(container) {
                        com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleChannel(
                            this@ScopedSearchActivity,
                            ch,
                            container
                        ) {
                            notifyItemChanged(holder.bindingAdapterPosition)
                        }
                    }
                }
                is SearchRow.ImportedRow -> {
                    val ch = row.channel
                    titleTv.text = "#${row.listIndex}  ${ch.name}"
                    subTv.text = ch.groupTitle.ifBlank { "Imported M3U" }
                    thumb.visibility = View.VISIBLE
                    thumb.scaleType = ImageView.ScaleType.FIT_CENTER
                    com.frank.cleantvplayer.util.ChannelLogoHelper.loadChannelLogo(
                        thumb,
                        ch.logoUrl,
                        ch.name
                    )
                    container.setOnClickListener { openImportedPlayback(ch) }
                    bindFavoriteLongPress(container) {
                        com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleImportedChannel(
                            this@ScopedSearchActivity,
                            ch,
                            container
                        ) {
                            notifyItemChanged(holder.bindingAdapterPosition)
                        }
                    }
                }
                is SearchRow.MediaRow -> {
                    val item = row.item
                    val isFav = favRepo.isFavorite(item.type, item.id)
                    titleTv.text = if (isFav) "★ ${item.title}" else item.title
                    subTv.text = listOfNotNull(
                        if (item.isSeries) "Series" else "Movie",
                        item.formatMetadataText()
                    ).joinToString(" • ")
                    thumb.visibility = View.VISIBLE
                    thumb.scaleType = ImageView.ScaleType.CENTER_CROP
                    val isTvRow = DeviceModeManager.isTv(this@ScopedSearchActivity)
                    val targetW = if (isTvRow) 626 else 240
                    val targetH = if (isTvRow) 352 else 180
                    val upgradedPoster = item.posterUrl?.let {
                        com.frank.cleantvplayer.util.ChannelLogoHelper.upgradeArtworkUrl(it, targetW, targetH)
                    }
                    Glide.with(thumb)
                        .load(upgradedPoster)
                        .centerCrop()
                        .override(targetW, targetH)
                        .apply {
                            if (upgradedPoster != null) {
                                signature(com.frank.cleantvplayer.util.ChannelLogoHelper.buildSizeCacheKey(upgradedPoster, targetW, targetH))
                            }
                        }
                        .placeholder(R.drawable.app_banner)
                        .into(thumb)
                    container.setOnClickListener { openVodDetails(item) }
                    bindFavoriteLongPress(container) {
                        com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleMedia(
                            this@ScopedSearchActivity,
                            item,
                            triggerView = container
                        ) {
                            notifyItemChanged(holder.bindingAdapterPosition)
                        }
                    }
                }
                is SearchRow.DvrRecRow -> {
                    val rec = row.rec
                    titleTv.text = rec.title
                    subTv.text = "DVR Recording • ${rec.source}"
                    thumb.visibility = View.VISIBLE
                    thumb.scaleType = ImageView.ScaleType.FIT_CENTER
                    thumb.setImageResource(R.drawable.ic_tv_recording)
                    container.setOnClickListener {
                        startActivity(Intent(this@ScopedSearchActivity, PlaybackActivity::class.java).apply {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, rec.filePath)
                            putExtra(PlaybackActivity.EXTRA_TITLE, rec.title)
                            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, rec.id)
                            putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "RECORDING")
                        })
                    }
                }
                is SearchRow.DvrRuleRow -> {
                    val rule = row.rule
                    titleTv.text = rule.queryTitle
                    subTv.text = "DVR Series Pass • ${rule.channelName ?: "Any channel"}"
                    thumb.visibility = View.GONE
                }
                is SearchRow.ContinueRow -> {
                    val pos = row.pos
                    titleTv.text = pos.title
                    subTv.text = "Continue Watching • ${pos.type}"
                    thumb.visibility = View.VISIBLE
                    thumb.scaleType = ImageView.ScaleType.CENTER_CROP
                    val isTvRow = DeviceModeManager.isTv(this@ScopedSearchActivity)
                    val targetW = if (isTvRow) 626 else 240
                    val targetH = if (isTvRow) 352 else 180
                    val upgradedPoster = pos.posterUrl?.let {
                        com.frank.cleantvplayer.util.ChannelLogoHelper.upgradeArtworkUrl(it, targetW, targetH)
                    }
                    Glide.with(thumb)
                        .load(upgradedPoster)
                        .centerCrop()
                        .override(targetW, targetH)
                        .apply {
                            if (upgradedPoster != null) {
                                signature(com.frank.cleantvplayer.util.ChannelLogoHelper.buildSizeCacheKey(upgradedPoster, targetW, targetH))
                            }
                        }
                        .placeholder(R.drawable.app_banner)
                        .into(thumb)
                    container.setOnClickListener {
                        startActivity(Intent(this@ScopedSearchActivity, PlaybackActivity::class.java).apply {
                            if (!pos.type.equals("SERIES", true)) putExtra(PlaybackActivity.EXTRA_STREAM_URL, pos.streamUrl)
                            putExtra(PlaybackActivity.EXTRA_TITLE, pos.title)
                            putExtra(PlaybackActivity.EXTRA_STREAM_ID, pos.streamId)
                            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, pos.id)
                            putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, pos.type)
                            putExtra(PlaybackActivity.EXTRA_POSTER_URL, pos.posterUrl)
                        })
                    }
                }
                is SearchRow.GroupHeader -> Unit
            }
        }
    }

    private fun bindFavoriteLongPress(targetView: View, onToggle: () -> Unit) {
        var longPressFired = false
        targetView.setOnLongClickListener {
            if (longPressFired) return@setOnLongClickListener true
            longPressFired = true
            onToggle()
            true
        }
        targetView.setOnKeyListener { _, keyCode, event ->
            if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                when (event.action) {
                    KeyEvent.ACTION_DOWN -> {
                        if (event.repeatCount == 0) {
                            longPressFired = false
                            event.startTracking()
                            false
                        } else if (event.isLongPress || (event.flags and KeyEvent.FLAG_LONG_PRESS) != 0 || event.repeatCount > 0) {
                            if (!longPressFired) {
                                longPressFired = true
                                onToggle()
                            }
                            true
                        } else {
                            longPressFired
                        }
                    }
                    KeyEvent.ACTION_UP -> {
                        if (longPressFired) {
                            longPressFired = false
                            true
                        } else {
                            false
                        }
                    }
                    else -> false
                }
            } else {
                false
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
