package com.frank.cleantvplayer.ui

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
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.EpgGroup
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.ui.search.CategorySearchBarView
import com.frank.cleantvplayer.ui.search.VoiceSearchHelper
import com.frank.cleantvplayer.util.DeviceModeManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Dedicated "LIVE TV" Categories page matching reference layout:
 * centered "LIVE TV" header, compact search bar with vector mic, and a 2-column
 * rounded-rectangle category tile grid (ALL, orange FAVORITES, then provider categories).
 */
class LiveTvCategoriesActivity : FragmentActivity() {

    private data class CategoryTile(
        val id: String,
        val label: String,
        val count: Int?,
        val isFavorites: Boolean = false,
        val isAll: Boolean = false,
        val searchQuery: String? = null
    )

    private lateinit var searchBar: CategorySearchBarView
    private lateinit var progressBar: ProgressBar
    private lateinit var emptyContainer: LinearLayout
    private lateinit var tvEmpty: TextView
    private lateinit var btnRetry: Button
    private lateinit var recyclerView: RecyclerView
    private lateinit var adapter: CategoryTileAdapter

    private var allTiles: List<CategoryTile> = emptyList()
    private var allChannelsPool: List<com.frank.cleantvplayer.data.Channel> = emptyList()
    private var lastFocusedIndex: Int = 0
    private var lastSelectedTileId: String? = null
    private var filterQuery: String = ""
    private var tvStaleHint: TextView? = null

    private val voiceSearchLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val spoken = VoiceSearchHelper.extractQuery(result)
            if (spoken != null) {
                searchBar.setQueryText(spoken, triggerSearch = true, isSubmit = true)
            } else {
                searchBar.focusSearchInput()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        appliedLowVisionMode = com.frank.cleantvplayer.util.AccessibilityShortcutsHelper.isLowVisionModeEnabled(this)
        val isTv = DeviceModeManager.isTv(this)
        if (isTv) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0A111D"))
            val hPad = dp(if (isTv) 48 else 16)
            val vPad = dp(if (isTv) 28 else 16)
            setPadding(hPad, vPad, hPad, vPad)
        }

        val header = TextView(this).apply {
            text = "LIVE TV"
            textSize = if (isTv) 26f else 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(header)

        searchBar = CategorySearchBarView(this).apply {
            configure(
                categoryLabel = "Categories",
                historyScopeKey = "live_categories",
                hintText = "Search categories or channels (city, state, station)...",
                allowEverythingScope = false
            )
            onQueryChanged = { q, _, _ ->
                filterQuery = q
                applyFilter()
            }
            onVoiceRequested = { prompt ->
                VoiceSearchHelper.launch(this@LiveTvCategoriesActivity, voiceSearchLauncher, prompt, etQuery)
            }
            onBackCleared = {
                filterQuery = ""
                applyFilter(restoreFocus = true)
            }
        }
        root.addView(searchBar)
        tvStaleHint = TextView(this).apply {
            textSize = 12f
            setTextColor(ContextCompat.getColor(this@LiveTvCategoriesActivity, R.color.accent_gold))
            gravity = Gravity.CENTER
            visibility = View.GONE
            setPadding(0, dp(4), 0, dp(4))
            isFocusable = true
            setOnClickListener { loadCategories() }
        }
        root.addView(tvStaleHint)
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (searchBar.handleBackPress()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })

        progressBar = ProgressBar(this).apply {
            indeterminateTintList = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(this@LiveTvCategoriesActivity, R.color.accent_gold)
            )
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(32)
            }
        }
        root.addView(progressBar)

        emptyContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        tvEmpty = TextView(this).apply {
            text = "No categories found."
            setTextColor(Color.parseColor("#B8C2CC"))
            textSize = 16f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
        }
        btnRetry = Button(this).apply {
            text = "Retry"
            isAllCaps = false
            isFocusable = true
            setTextColor(Color.BLACK)
            fun applyRetryStyle(hasFocus: Boolean) {
                background = GradientDrawable().apply {
                    setColor(ContextCompat.getColor(this@LiveTvCategoriesActivity, R.color.accent_gold))
                    cornerRadius = dp(8).toFloat()
                    if (hasFocus) {
                        setStroke(dp(3), Color.WHITE)
                    }
                }
                scaleX = if (hasFocus) 1.06f else 1.0f
                scaleY = if (hasFocus) 1.06f else 1.0f
            }
            applyRetryStyle(false)
            setOnFocusChangeListener { _, hasFocus -> applyRetryStyle(hasFocus) }
            setOnClickListener { loadCategories() }
        }
        emptyContainer.addView(tvEmpty)
        emptyContainer.addView(btnRetry)
        root.addView(emptyContainer)

        adapter = CategoryTileAdapter(
            onClick = { pos, tile ->
                lastFocusedIndex = pos
                openCategory(tile)
            }
        )
        val spanCount = 2
        recyclerView = RecyclerView(this).apply {
            layoutManager = GridLayoutManager(this@LiveTvCategoriesActivity, spanCount)
            this.adapter = this@LiveTvCategoriesActivity.adapter
            clipToPadding = false
            setPadding(0, dp(14), 0, dp(16))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        root.addView(recyclerView)

        lastSelectedTileId = getSharedPreferences("daotv_live_prefs", MODE_PRIVATE)
            .getString("last_live_cat_id", null)
        setContentView(root)
        FavoritesRepository.getInstance(this).addChangeListener(favoritesChangeListener)
        loadCategories()
    }

    private val favoritesChangeListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed && allTiles.isNotEmpty()) {
                val favCount = FavoritesRepository.getInstance(this).getFavoriteLiveChannelRecords().size
                allTiles = allTiles.map { if (it.isFavorites) it.copy(count = favCount) else it }
                adapter.updateFavoritesCount(favCount)
            }
        }
    }

    override fun onDestroy() {
        FavoritesRepository.getInstance(this).removeChangeListener(favoritesChangeListener)
        super.onDestroy()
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
        if (allTiles.isNotEmpty()) {
            val favCount = FavoritesRepository.getInstance(this).getFavoriteLiveChannelRecords().size
            allTiles = allTiles.map {
                if (it.isFavorites) it.copy(count = favCount) else it
            }
            // Step 3 (vc102): Only reload when stale/empty; otherwise update Favorites count in place without resetting focus/scroll.
            adapter.updateFavoritesCount(favCount)
            if (com.frank.cleantvplayer.data.EpgCategoryHelper.isStale()) {
                loadCategories()
            }
        } else {
            loadCategories()
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH && ::searchBar.isInitialized) {
            searchBar.focusSearchInput()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun loadCategories() {
        val hasExisting = allTiles.isNotEmpty()
        if (!hasExisting) {
            // Step 5.1 (vc105): Paint snapshot (or instant ALL + FAVORITES tiles) immediately — never hide grid behind full-screen spinner.
            val favCountNow = FavoritesRepository.getInstance(this).getFavoriteLiveChannelRecords().size
            val snap = EpgCategoryHelper.loadSnapshot(this).filter { !it.isFavorites }
            val immediate = mutableListOf(
                CategoryTile(id = "ALL", label = "ALL", count = snap.flatMap { it.channels }.distinctBy { it.streamId }.size.takeIf { it > 0 }, isAll = true),
                CategoryTile(id = "FAVORITES", label = "FAVORITES", count = favCountNow, isFavorites = true)
            )
            snap.forEach { g ->
                immediate.add(CategoryTile(id = g.title, label = g.title.uppercase(), count = g.channels.size))
            }
            allTiles = immediate
            applyFilter(restoreFocus = false)
            progressBar.visibility = View.GONE
            emptyContainer.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE
        }

        lifecycleScope.launch {
            var loadFailed = false
            val groups: List<EpgGroup> = try {
                withContext(Dispatchers.IO) {
                    val api = MediaApiClient.getInstance(this@LiveTvCategoriesActivity)
                    val token = AuthRepository(this@LiveTvCategoriesActivity).token
                    EpgCategoryHelper.loadGroupedChannels(this@LiveTvCategoriesActivity, api, token)
                }
            } catch (_: Exception) {
                loadFailed = true
                emptyList()
            }
            if (isFinishing || isDestroyed) return@launch
            progressBar.visibility = View.GONE

            val nonFavGroups = groups.filter { !it.isFavorites }
            val sportsMode = com.frank.cleantvplayer.data.LiveSportsHelper.isSportsModeEnabled(this@LiveTvCategoriesActivity)
            val displayGroups = if (sportsMode) {
                nonFavGroups.mapNotNull { g ->
                    val hits = g.channels.filter {
                        com.frank.cleantvplayer.data.LiveSportsHelper.isSportsChannel(it, g.title)
                    }
                    if (hits.isEmpty()) null else EpgGroup(g.title, hits)
                }
            } else {
                nonFavGroups
            }
            if (loadFailed || nonFavGroups.isEmpty()) {
                if (hasExisting) {
                    val hhmm = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
                        .format(java.util.Date(EpgCategoryHelper.lastEpgLoadMs.takeIf { it > 0L } ?: System.currentTimeMillis()))
                    tvStaleHint?.text = "Couldn't refresh guide — showing last update $hhmm (tap to retry)"
                    tvStaleHint?.visibility = View.VISIBLE
                    return@launch
                }
                allTiles = emptyList()
                applyFilter(restoreFocus = false)
                btnRetry.post { btnRetry.requestFocus() }
                return@launch
            }
            tvStaleHint?.visibility = View.GONE

            val favCount = FavoritesRepository.getInstance(this@LiveTvCategoriesActivity)
                .getFavoriteLiveChannelRecords().size
            val totalChannelsDistinct = displayGroups.flatMap { it.channels }.distinctBy { it.streamId }
            val totalCount = totalChannelsDistinct.size
            allChannelsPool = totalChannelsDistinct

            val customGroups = com.frank.cleantvplayer.data.CustomChannelGroupsStore
                .toEpgGroups(this@LiveTvCategoriesActivity, totalChannelsDistinct)
            val tiles = mutableListOf<CategoryTile>()
            tiles.add(CategoryTile(id = "ALL", label = if (sportsMode) "ALL SPORTS" else "ALL", count = totalCount, isAll = true))
            tiles.add(CategoryTile(id = "FAVORITES", label = "FAVORITES", count = favCount, isFavorites = true))
            customGroups.forEach { cg ->
                tiles.add(CategoryTile(id = cg.title, label = cg.title.uppercase(), count = cg.channels.size))
            }
            displayGroups.forEach { g ->
                tiles.add(CategoryTile(id = g.title, label = g.title.uppercase(), count = g.channels.size))
            }
            allTiles = tiles
            applyFilter(restoreFocus = true)
        }
    }

    private fun applyFilter(restoreFocus: Boolean = false) {
        val q = filterQuery.trim()
        val filtered = if (q.isBlank()) {
            allTiles
        } else {
            val catMatches = allTiles.filter { it.label.contains(q, ignoreCase = true) }
            val channelHitCount = allChannelsPool.withIndex().count { (idx, ch) ->
                com.frank.cleantvplayer.data.SearchMatcher.matchesChannel(ch, q, idx + 1)
            }
            if (channelHitCount > 0) {
                listOf(
                    CategoryTile(
                        id = "__search__:$q",
                        label = "🔍 SEARCH CHANNELS: \"$q\"",
                        count = channelHitCount,
                        isAll = true,
                        searchQuery = q
                    )
                ) + catMatches
            } else {
                catMatches
            }
        }
        adapter.submit(filtered)
        searchBar.updateResultStatus(filtered.size, if (q.isBlank()) "categories" else "results")

        if (filtered.isEmpty()) {
            recyclerView.visibility = View.GONE
            emptyContainer.visibility = View.VISIBLE
            tvEmpty.text = if (q.isBlank()) "No categories found. Check connection and retry." else "No categories match \"$q\"."
            btnRetry.visibility = if (q.isBlank()) View.VISIBLE else View.GONE
        } else {
            emptyContainer.visibility = View.GONE
            recyclerView.visibility = View.VISIBLE
            if (restoreFocus) {
                val target = lastFocusedIndex.coerceIn(0, filtered.size - 1)
                recyclerView.post {
                    recyclerView.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                        ?: recyclerView.scrollToPosition(target)
                }
            }
        }
    }

    private fun openCategory(tile: CategoryTile) {
        lastSelectedTileId = tile.id
        getSharedPreferences("daotv_live_prefs", MODE_PRIVATE)
            .edit()
            .putString("last_live_cat_id", tile.id)
            .apply()
        adapter.notifyDataSetChanged()
        val epgTarget = if (DeviceModeManager.isTv(this)) {
            EpgActivity::class.java
        } else {
            com.frank.cleantvplayer.ui.phone.PhoneEpgActivity::class.java
        }
        when {
            !tile.searchQuery.isNullOrBlank() -> {
                val intent = Intent(this, epgTarget).apply {
                    putExtra(EpgActivity.EXTRA_INITIAL_SEARCH_QUERY, tile.searchQuery)
                }
                startActivity(intent)
            }
            tile.isFavorites -> {
                startActivity(Intent(this, FavoritesLiveEpgActivity::class.java))
            }
            tile.isAll -> {
                startActivity(Intent(this, epgTarget))
            }
            else -> {
                val intent = Intent(this, epgTarget).apply {
                    putExtra(EpgActivity.EXTRA_CATEGORY_FILTER, tile.id)
                }
                startActivity(intent)
            }
        }
    }

    private inner class CategoryTileAdapter(
        private val onClick: (Int, CategoryTile) -> Unit
    ) : RecyclerView.Adapter<CategoryTileAdapter.VH>() {

        private var items: List<CategoryTile> = emptyList()

        fun submit(newItems: List<CategoryTile>) {
            items = newItems
            notifyDataSetChanged()
        }

        fun updateFavoritesCount(newFavCount: Int) {
            val idx = items.indexOfFirst { it.isFavorites }
            if (idx >= 0 && items[idx].count != newFavCount) {
                items = items.toMutableList().apply {
                    set(idx, this[idx].copy(count = newFavCount))
                }
                notifyItemChanged(idx)
            }
        }

        inner class VH(val textView: TextView) : RecyclerView.ViewHolder(textView)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val tv = TextView(parent.context).apply {
                gravity = Gravity.CENTER
                textSize = if (DeviceModeManager.isTv(parent.context)) 17f else 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                isFocusable = true
                isFocusableInTouchMode = false
                setPadding(dp(14), dp(14), dp(14), dp(14))
                layoutParams = RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(dp(10), dp(7), dp(10), dp(7))
                }
            }
            return VH(tv)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val tile = items[position]
            val isSelected = tile.id == lastSelectedTileId
            val countSuffix = tile.count?.let { "  ($it)" } ?: ""
            val prefix = if (isSelected) "✓ " else ""
            holder.textView.text = "$prefix${tile.label}$countSuffix"
            holder.textView.contentDescription = "${tile.label}, ${tile.count ?: 0} channels${if (isSelected) ", selected" else ""}"

            val gold = ContextCompat.getColor(holder.textView.context, R.color.accent_gold)
            val baseBgColor = when {
                tile.isFavorites -> Color.parseColor("#FF5722")
                isSelected -> Color.parseColor("#24365E")
                else -> Color.parseColor("#9BA1A8")
            }
            holder.textView.setTextColor(if (isSelected && !tile.isFavorites) gold else Color.WHITE)

            fun applyTileStyle(hasFocus: Boolean) {
                val fill = when {
                    hasFocus && tile.isFavorites -> Color.parseColor("#FF7043")
                    hasFocus && isSelected -> Color.parseColor("#2F487A")
                    hasFocus -> Color.parseColor("#B0B7BF")
                    else -> baseBgColor
                }
                val strokeColor = when {
                    hasFocus -> gold
                    isSelected -> gold
                    else -> Color.parseColor("#44FFFFFF")
                }
                val strokeWidth = when {
                    hasFocus -> dp(3)
                    isSelected -> dp(2)
                    else -> dp(1)
                }
                holder.textView.background = GradientDrawable().apply {
                    setColor(fill)
                    cornerRadius = dp(6).toFloat()
                    setStroke(strokeWidth, strokeColor)
                }
                holder.textView.scaleX = if (hasFocus) 1.03f else 1.0f
                holder.textView.scaleY = if (hasFocus) 1.03f else 1.0f
            }

            applyTileStyle(holder.textView.hasFocus())
            holder.textView.setOnFocusChangeListener { _, hasFocus ->
                applyTileStyle(hasFocus)
                if (hasFocus) lastFocusedIndex = holder.bindingAdapterPosition.coerceAtLeast(0)
            }
            holder.textView.setOnClickListener {
                val pos = holder.bindingAdapterPosition
                if (pos >= 0 && pos < items.size) {
                    onClick(pos, items[pos])
                }
            }
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
