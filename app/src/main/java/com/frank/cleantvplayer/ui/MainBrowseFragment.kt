package com.frank.cleantvplayer.ui

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.leanback.app.BrowseSupportFragment
import androidx.leanback.widget.ArrayObjectAdapter
import androidx.leanback.widget.BaseGridView
import androidx.leanback.widget.HeaderItem
import androidx.leanback.widget.ItemBridgeAdapter
import androidx.leanback.widget.ListRow
import androidx.leanback.widget.ListRowPresenter
import androidx.leanback.widget.Presenter
import androidx.leanback.widget.RowHeaderPresenter
import androidx.lifecycle.lifecycleScope
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.util.DeviceModeManager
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
    companion object {
        fun resolveTargetHeaderId(tag: String): Long? = when (tag.lowercase()) {
            "home" -> null
            "continue_watching" -> 10L
            "favorite_live" -> 49L
            "favorites" -> 50L
            "movies" -> 200L
            "series" -> 201L
            "live" -> 202L
            "dvr" -> 500L
            "imported" -> 600L
            "settings" -> 999L
            else -> 100L
        }
    }

    var onLeftEdgeDpadLeft: (() -> Unit)? = null
    var shouldPreserveRailFocus: (() -> Boolean)? = null
    var onRestoreRailFocus: (() -> Unit)? = null

    private var lastFocusedRowPos: Int = 0
    private var lastFocusedCardPos: Int = 0
    private val bugReportVoiceLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        com.frank.cleantvplayer.util.BugReportHelper.handleVoiceResult(result)
    }
    private val rowFocusMemory = mutableMapOf<Long, Int>()
    private var activeIndicatorRowPos: Int = -1
    private val ROW_POSITION_INDICATOR_MIN_ITEMS = 10

    private lateinit var authRepository: AuthRepository
    private lateinit var apiClient: MediaApiClient
    private var latestEpisodesItems: List<MediaItem> = emptyList()
    private var loadedLiveChannels: List<Channel> = emptyList()
    private var loadedHomeCategories: List<com.frank.cleantvplayer.data.MediaCategory> = emptyList()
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Disable Leanback's built-in collapsing headers drawer so our persistent
        // left-side TV menu rail never collides with it and row headers stay visible.
        headersState = HEADERS_DISABLED
        isHeadersTransitionOnBackEnabled = false
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        authRepository = AuthRepository(requireContext())
        apiClient = MediaApiClient.getInstance(requireContext())

        setupUIElements()
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext()).addChangeListener(favoritesChangeListener)
        if (DeviceModeManager.isTv(requireContext())) {
            titleView?.visibility = View.GONE
        }
        loadData()
        view.post {
            if (DeviceModeManager.isTv(requireContext())) {
                titleView?.visibility = View.GONE
            }
            attachLeftEdgeKeyListener()
        }
    }

    override fun onDestroyView() {
        com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext())
            .removeChangeListener(favoritesChangeListener)
        super.onDestroyView()
    }

    override fun onStart() {
        super.onStart()
        attachLeftEdgeKeyListener()
    }

    override fun onResume() {
        super.onResume()
        attachLeftEdgeKeyListener()
        refreshContinueWatchingRow()
        refreshFavoriteLiveRow()
        refreshFavoritesRow()
        refreshWatchLaterRow()
        refreshDvrRow()
        refreshImportedChannelsRow()
        if (authRepository.token.isNotBlank() && com.frank.cleantvplayer.data.EpgCategoryHelper.needsLaunchRefresh()) {
            lifecycleScope.launch(Dispatchers.IO) {
                com.frank.cleantvplayer.data.EpgCategoryHelper.preloadSnapshotIfEmpty(requireContext())
                val refreshed = com.frank.cleantvplayer.data.EpgCategoryHelper.loadGroupedChannels(
                    requireContext(),
                    apiClient,
                    authRepository.token
                )
                val flat = refreshed.flatMap { it.channels }.distinctBy { it.streamId }
                if (flat.isNotEmpty()) {
                    loadedLiveChannels = flat
                    com.frank.cleantvplayer.data.GlobalSearchHelper.updateCachedProviderChannels(flat)
                    withContext(Dispatchers.Main) {
                        if (isAdded && !isDetached) {
                            refreshFavoriteLiveRow()
                        }
                    }
                }
            }
        }
        com.frank.cleantvplayer.util.ReminderNotificationManager.checkAndShowDueReminders(requireActivity())
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext())
        if (favRepo.hasPendingSync()) {
            lifecycleScope.launch(Dispatchers.IO) {
                favRepo.flushPendingSync(authRepository.token)
            }
        }
        if (DeviceModeManager.isTv(requireContext()) && shouldPreserveRailFocus?.invoke() != true) {
            view?.post {
                if (isAdded && !isDetached && shouldPreserveRailFocus?.invoke() != true) {
                    focusContentPane()
                }
            }
        }
    }

    private fun resolveHeaderTextView(view: View): TextView? =
        (view as? TextView) ?: view.findViewById(androidx.leanback.R.id.row_header)

    private fun findEnclosingHorizontalGrid(startView: View?): Pair<androidx.leanback.widget.HorizontalGridView, View>? {
        var child: View? = startView ?: return null
        var parent = child?.parent
        while (parent is View) {
            if (parent is androidx.leanback.widget.HorizontalGridView && child != null) {
                return parent to child
            }
            child = parent
            parent = child.parent
        }
        return null
    }

    private fun findHorizontalGridInView(root: View?): androidx.leanback.widget.HorizontalGridView? {
        if (root == null) return null
        if (root is androidx.leanback.widget.HorizontalGridView) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findHorizontalGridInView(root.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    override fun onPause() {
        captureContentFocusState()
        super.onPause()
    }

    private fun attachLeftEdgeKeyListener() {
        val grid = rowsSupportFragment?.verticalGridView ?: return
        grid.setOnKeyInterceptListener(BaseGridView.OnKeyInterceptListener { event ->
            if (event.action != KeyEvent.ACTION_DOWN) return@OnKeyInterceptListener false
            val focused = activity?.currentFocus ?: view?.findFocus()
            val enclosing = findEnclosingHorizontalGrid(focused) ?: return@OnKeyInterceptListener false
            val (hGrid, directChild) = enclosing
            var pos = hGrid.getChildAdapterPosition(directChild)
            if (pos == androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
                pos = hGrid.selectedPosition
            }
            val itemCount = hGrid.adapter?.itemCount ?: 0
            if (itemCount <= 0 || pos == androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
                return@OnKeyInterceptListener false
            }

            fun jumpToCard(target: Int) {
                hGrid.selectedPosition = target
                val vh = hGrid.findViewHolderForAdapterPosition(target)
                if (vh != null) {
                    vh.itemView.requestFocus()
                } else {
                    hGrid.post {
                        hGrid.findViewHolderForAdapterPosition(target)?.itemView?.requestFocus()
                    }
                }
                val rowPos = grid.selectedPosition
                if (rowPos >= 0) {
                    updateRowPositionIndicator(rowPos, target)
                }
            }

            val accelStep = when {
                event.repeatCount >= 12 -> 6
                event.repeatCount >= 4 -> 3
                else -> 0
            }

            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (pos == 0) {
                        if (event.repeatCount == 0) {
                            captureContentFocusState()
                            onLeftEdgeDpadLeft?.invoke()
                        }
                        return@OnKeyInterceptListener true
                    }
                    if (accelStep > 0) {
                        jumpToCard((pos - accelStep).coerceAtLeast(0))
                        return@OnKeyInterceptListener true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (accelStep > 0) {
                        jumpToCard((pos + accelStep).coerceAtMost(itemCount - 1))
                        return@OnKeyInterceptListener true
                    }
                }
                KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    jumpToCard((pos + 6).coerceAtMost(itemCount - 1))
                    return@OnKeyInterceptListener true
                }
                KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    jumpToCard((pos - 6).coerceAtLeast(0))
                    return@OnKeyInterceptListener true
                }
            }
            false
        })
    }

    private val favoritesChangeListener: () -> Unit = {
        if (isAdded && !isDetached && ::rowsAdapter.isInitialized) {
            refreshAllVisibleFavoriteBadges()
            refreshFavoriteLiveRow()
            refreshFavoritesRow()
        }
    }

    private fun setupUIElements() {
        val isTv = DeviceModeManager.isTv(requireContext())
        headersState = HEADERS_DISABLED
        isHeadersTransitionOnBackEnabled = false

        if (!isTv) {
            title = "DaoTV"
            badgeDrawable = ContextCompat.getDrawable(requireContext(), R.drawable.app_banner)
            brandColor = ContextCompat.getColor(requireContext(), R.color.primary_dark)
            searchAffordanceColor = ContextCompat.getColor(requireContext(), R.color.accent_gold)

            setOnSearchClickedListener {
                startActivity(
                    com.frank.cleantvplayer.ui.search.ScopedSearchActivity.createIntent(
                        requireContext(),
                        com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_EVERYTHING
                    )
                )
            }
        }

        val rowHeaderPresenter = object : RowHeaderPresenter() {
            init {
                isNullItemVisibilityGone = true
            }

            override fun onCreateViewHolder(parent: ViewGroup): Presenter.ViewHolder {
                val vh = super.onCreateViewHolder(parent) as ViewHolder
                val tv = resolveHeaderTextView(vh.view)
                if (tv != null) {
                    val density = parent.resources.displayMetrics.density
                    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
                    tv.setTypeface(null, Typeface.BOLD)
                    tv.setTextColor(ContextCompat.getColor(parent.context, R.color.text_white))
                    tv.setPadding(
                        tv.paddingLeft,
                        (10 * density).toInt(),
                        tv.paddingRight,
                        (6 * density).toInt()
                    )
                    tv.alpha = 0.88f
                }
                vh.view.alpha = 1f
                return vh
            }

            override fun onBindViewHolder(viewHolder: Presenter.ViewHolder, item: Any?) {
                super.onBindViewHolder(viewHolder, item)
                viewHolder.view.alpha = 1f
                val tv = resolveHeaderTextView(viewHolder.view) ?: return
                tv.alpha = 0.88f
                tv.setTextColor(ContextCompat.getColor(tv.context, R.color.text_white))
            }

            override fun onSelectLevelChanged(holder: ViewHolder) {
                holder.view.alpha = 1f
                val tv = resolveHeaderTextView(holder.view) ?: return
                val level = holder.selectLevel.coerceIn(0f, 1f)
                tv.alpha = 0.88f + 0.12f * level
                val colorRes = if (level > 0.5f) R.color.accent_gold else R.color.text_white
                tv.setTextColor(ContextCompat.getColor(tv.context, colorRes))
            }
        }

        val listRowPresenter = ListRowPresenter().apply {
            headerPresenter = rowHeaderPresenter
            shadowEnabled = false
        }

        rowsAdapter = ArrayObjectAdapter(listRowPresenter)
        adapter = rowsAdapter

        setOnItemViewSelectedListener { _, item, _, row ->
            val listRow = row as? ListRow ?: return@setOnItemViewSelectedListener
            val rowPos = rowsAdapter.indexOf(listRow)
            val rowAdapter = listRow.adapter as? ArrayObjectAdapter ?: return@setOnItemViewSelectedListener
            val cardPos = if (item != null) rowAdapter.indexOf(item) else -1
            if (rowPos >= 0 && cardPos >= 0) {
                lastFocusedRowPos = rowPos
                lastFocusedCardPos = cardPos
                listRow.headerItem?.id?.let { rowFocusMemory[it] = cardPos }
                updateRowPositionIndicator(rowPos, cardPos)
            }
        }

        onItemViewClickedListener = androidx.leanback.widget.OnItemViewClickedListener { _, item, _, _ ->
            when (item) {
                is PlaybackPosition -> resumePlaybackPosition(item)
                is MediaItem -> {
                    if (LiveGuideNavigator.isTvGuideItem(item)) {
                        LiveGuideNavigator.openCategories(requireContext()) { captureContentFocusState() }
                    } else {
                        val intent = Intent(requireContext(), VideoDetailsActivity::class.java).apply {
                            putExtra(VideoDetailsActivity.EXTRA_MEDIA_ITEM, item)
                        }
                        startActivity(intent)
                    }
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
                is com.frank.cleantvplayer.data.AllChannelsActionItem -> {
                    LiveGuideNavigator.openCategories(requireContext()) { captureContentFocusState() }
                }
                is com.frank.cleantvplayer.data.FavoriteLiveManageActionItem -> {
                    showManageFavoriteLiveChannelsDialog()
                }
                is com.frank.cleantvplayer.data.CategorySearchActionItem -> {
                    startActivity(
                        com.frank.cleantvplayer.ui.search.ScopedSearchActivity.createIntent(
                            requireContext(),
                            item.category
                        )
                    )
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
        val normalized = tag.lowercase()
        if (normalized == "favorite_live") {
            LiveGuideNavigator.openFavoriteLive(requireContext()) { captureContentFocusState() }
            return
        }
        if (normalized == "live") {
            LiveGuideNavigator.openCategories(requireContext()) { captureContentFocusState() }
            return
        }
        if (normalized == "home") {
            if (rowsAdapter.size() > 0) {
                setSelectedPosition(0, true)
                rowsSupportFragment?.verticalGridView?.post { focusContentPane() }
            }
            return
        }

        val targetHeaderId = resolveTargetHeaderId(normalized)
        if (targetHeaderId != null) {
            for (i in 0 until rowsAdapter.size()) {
                val row = rowsAdapter.get(i) as? ListRow
                if (row?.headerItem?.id == targetHeaderId) {
                    setSelectedPosition(i, true)
                    rowsSupportFragment?.verticalGridView?.post { focusContentPane() }
                    return
                }
            }
        }

        if (normalized == "continue_watching") {
            com.frank.cleantvplayer.util.ContinueWatchingDialogHelper.show(
                context = requireContext(),
                onResume = { pos -> resumePlaybackPosition(pos) },
                onChanged = { refreshContinueWatchingRow() }
            )
        } else if (normalized == "favorites") {
            Toast.makeText(requireContext(), "No favorite movies or shows yet", Toast.LENGTH_SHORT).show()
        }
    }

    fun performMenuAction(action: String) {
        // Step 1.1b (vc105): Belt-and-braces browse target routing so no lowercase ID can dead-click.
        val normalized = action.trim().lowercase()
        if (normalized in setOf("home", "favorite_live", "favorites", "movies", "series", "live", "dvr", "continue_watching")) {
            scrollToCategory(normalized)
            return
        }
        when (action) {
            "Search" -> startActivity(
                com.frank.cleantvplayer.ui.search.ScopedSearchActivity.createIntent(
                    requireContext(),
                    com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_EVERYTHING
                )
            )
            "Continue Watching" -> scrollToCategory("continue_watching")
            "Manage Continue Watching" -> {
                com.frank.cleantvplayer.util.ContinueWatchingDialogHelper.show(
                    context = requireContext(),
                    onResume = { pos -> resumePlaybackPosition(pos) },
                    onChanged = { refreshContinueWatchingRow() }
                )
            }
            "New Episodes" -> {
                if (latestEpisodesItems.isNotEmpty()) {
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
                    Toast.makeText(requireContext(), "No recent episodes loaded yet", Toast.LENGTH_SHORT).show()
                }
            }
            else -> handleSettingsAction(action)
        }
    }

    fun getCurrentSelectedSearchCategory(): String {
        if (!::rowsAdapter.isInitialized) {
            return com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_EVERYTHING
        }
        val pos = selectedPosition
        if (pos in 0 until rowsAdapter.size()) {
            val headerId = (rowsAdapter.get(pos) as? ListRow)?.headerItem?.id
            return when (headerId) {
                10L -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_CONTINUE_WATCHING
                49L -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_FAVORITE_LIVE
                50L -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_FAVORITES
                200L -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_MOVIES
                201L -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_SERIES
                202L -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_LIVE
                500L -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_DVR
                600L -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_IMPORTED
                else -> com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_EVERYTHING
            }
        }
        return com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_EVERYTHING
    }

    private fun updateRowPositionIndicator(rowPos: Int, cardPos: Int) {
        val grid = rowsSupportFragment?.verticalGridView ?: return
        if (!::rowsAdapter.isInitialized) return
        if (activeIndicatorRowPos >= 0 && activeIndicatorRowPos != rowPos && activeIndicatorRowPos < rowsAdapter.size()) {
            val prevRow = rowsAdapter.get(activeIndicatorRowPos) as? ListRow
            val prevVh = grid.findViewHolderForAdapterPosition(activeIndicatorRowPos)
            val prevHeaderTv = prevVh?.itemView?.let { resolveHeaderTextView(it) }
            if (prevRow != null && prevHeaderTv != null) {
                prevHeaderTv.text = prevRow.headerItem?.name ?: ""
            }
        }
        activeIndicatorRowPos = rowPos
        if (rowPos in 0 until rowsAdapter.size()) {
            val row = rowsAdapter.get(rowPos) as? ListRow ?: return
            val baseName = row.headerItem?.name ?: return
            val total = row.adapter?.size() ?: 0
            val headerVh = grid.findViewHolderForAdapterPosition(rowPos)
            val headerTv = headerVh?.itemView?.let { resolveHeaderTextView(it) } ?: return
            if (DeviceModeManager.isTv(requireContext()) && total >= ROW_POSITION_INDICATOR_MIN_ITEMS && cardPos in 0 until total) {
                headerTv.text = "$baseName  •  ${cardPos + 1} / $total"
            } else {
                headerTv.text = baseName
            }
        }
    }

    fun captureContentFocusState() {
        val grid = rowsSupportFragment?.verticalGridView ?: return
        val rowPos = grid.selectedPosition
        if (rowPos >= 0) {
            lastFocusedRowPos = rowPos
        }
        val focused = activity?.currentFocus ?: view?.findFocus()
        val enclosing = findEnclosingHorizontalGrid(focused)
        if (enclosing != null) {
            val (hGrid, directChild) = enclosing
            val pos = hGrid.getChildAdapterPosition(directChild)
            val resolvedPos = if (pos >= 0) pos else hGrid.selectedPosition
            if (resolvedPos >= 0) {
                lastFocusedCardPos = resolvedPos
                if (::rowsAdapter.isInitialized && rowPos in 0 until rowsAdapter.size()) {
                    val headerId = (rowsAdapter.get(rowPos) as? ListRow)?.headerItem?.id
                    if (headerId != null) {
                        rowFocusMemory[headerId] = resolvedPos
                    }
                }
            }
        }
    }

    fun focusContentPane(): Boolean {
        val grid = rowsSupportFragment?.verticalGridView ?: return false
        if (!::rowsAdapter.isInitialized || rowsAdapter.size() == 0) {
            return grid.requestFocus()
        }
        val targetRowPos = lastFocusedRowPos.coerceIn(0, rowsAdapter.size() - 1)
        val targetRow = rowsAdapter.get(targetRowPos) as? ListRow
        val headerId = targetRow?.headerItem?.id
        val rowAdapter = targetRow?.adapter as? ArrayObjectAdapter
        val rememberedCardPos = headerId?.let { rowFocusMemory[it] } ?: lastFocusedCardPos
        val targetCardPos = if (rowAdapter != null && rowAdapter.size() > 0) {
            rememberedCardPos.coerceIn(0, rowAdapter.size() - 1)
        } else {
            0
        }
        val rowVh = grid.findViewHolderForAdapterPosition(targetRowPos)
        val hGrid = findHorizontalGridInView(rowVh?.itemView)
        if (hGrid != null) {
            val cardVh = hGrid.findViewHolderForAdapterPosition(targetCardPos)
            if (cardVh != null && cardVh.itemView.requestFocus()) {
                updateRowPositionIndicator(targetRowPos, targetCardPos)
                return true
            }
            hGrid.selectedPosition = targetCardPos
            if (hGrid.requestFocus()) {
                updateRowPositionIndicator(targetRowPos, targetCardPos)
                return true
            }
        }
        grid.selectedPosition = targetRowPos
        grid.post {
            val postRowVh = grid.findViewHolderForAdapterPosition(targetRowPos)
            val postHGrid = findHorizontalGridInView(postRowVh?.itemView)
            if (postHGrid != null) {
                postHGrid.selectedPosition = targetCardPos
                postHGrid.findViewHolderForAdapterPosition(targetCardPos)?.itemView?.requestFocus()
                    ?: postHGrid.requestFocus()
                updateRowPositionIndicator(targetRowPos, targetCardPos)
            } else {
                grid.requestFocus()
            }
        }
        return true
    }

    fun hasContentFocus(): Boolean {
        return view?.hasFocus() == true
    }

    fun isAtLeftEdgeOrTitle(): Boolean {
        if (titleView?.hasFocus() == true) return true
        val focused = activity?.currentFocus ?: view?.findFocus() ?: return false
        val enclosing = findEnclosingHorizontalGrid(focused) ?: return false
        val (hGrid, directChild) = enclosing
        var pos = hGrid.getChildAdapterPosition(directChild)
        if (pos == androidx.recyclerview.widget.RecyclerView.NO_POSITION) {
            pos = hGrid.selectedPosition
        }
        return pos == 0
    }

    private inline fun preservingRailFocus(block: () -> Unit) {
        val keepRailFocus = shouldPreserveRailFocus?.invoke() == true
        block()
        if (keepRailFocus) {
            view?.post {
                if (shouldPreserveRailFocus?.invoke() != true) {
                    onRestoreRailFocus?.invoke()
                }
            }
        }
    }

    private fun loadData() {
        activity?.let { act ->
            com.frank.cleantvplayer.update.AppUpdateChecker.cleanupOldCachedApks(act.applicationContext)
            com.frank.cleantvplayer.update.AppUpdateChecker.checkForUpdates(act, lifecycleScope, manual = false)
        }
        lifecycleScope.launch(Dispatchers.IO) {
            val token = authRepository.token
            val cardPresenter = tvCardPresenter()

            // 0. Continue Watching (if any)
            withContext(Dispatchers.Main) {
                refreshContinueWatchingRow()
                attachLeftEdgeKeyListener()
            }

            // 1. Featured / Home - Isolated per-call try/catch
            try {
                val categories = apiClient.getHome(token)
                loadedHomeCategories = categories
                withContext(Dispatchers.Main) {
                    if (categories.isNotEmpty()) {
                        val ordered = com.frank.cleantvplayer.data.PortalMirrorHelper.orderPortalCategories(categories)
                        ordered.forEachIndexed { index, category ->
                            if (com.frank.cleantvplayer.data.WatchLaterRepository.isWatchListHeader(category.header)) {
                                return@forEachIndexed
                            }
                            val displayItems = category.items
                            if (displayItems.isNotEmpty()) {
                                if (com.frank.cleantvplayer.util.NewEpisodesDialogHelper.isRecentEpisodesHeader(category.header)) {
                                    latestEpisodesItems = displayItems
                                }
                                val rowAdapter = ArrayObjectAdapter(cardPresenter)
                                val isLiveHomeRow = LiveGuideNavigator.isTvGuideOrPopularChannelRow(category.header)
                                var addedTvGuideAction = false
                                displayItems.forEach { item ->
                                    if (isLiveHomeRow && LiveGuideNavigator.isTvGuideItem(item)) {
                                        if (!addedTvGuideAction) {
                                            rowAdapter.add(com.frank.cleantvplayer.data.AllChannelsActionItem("TV Guide", category.header))
                                            addedTvGuideAction = true
                                        }
                                    } else {
                                        rowAdapter.add(item)
                                    }
                                }
                                if (isLiveHomeRow && !addedTvGuideAction) {
                                    rowAdapter.add(0, com.frank.cleantvplayer.data.AllChannelsActionItem("TV Guide", category.header))
                                }
                                val listRow = ListRow(HeaderItem((index + 100).toLong(), category.header), rowAdapter)
                                rowsAdapter.add(listRow)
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
                        rowAdapter.add(com.frank.cleantvplayer.data.CategorySearchActionItem("movies", "Movies"))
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
                        rowAdapter.add(com.frank.cleantvplayer.data.CategorySearchActionItem("series", "Shows & Series"))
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
                loadedLiveChannels = rawChannels
                com.frank.cleantvplayer.data.GlobalSearchHelper.updateCachedProviderChannels(rawChannels)
                val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(requireContext())
                val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext())
                favRepo.syncWithServer(token, rawChannels, loadedHomeCategories)
                val channels = chanPrefs.filterAndSort(rawChannels, favRepo)
                com.frank.cleantvplayer.dvr.DvrScheduler.syncSeriesRulesWithEpg(requireContext(), rawChannels)
                com.frank.cleantvplayer.dvr.DvrSeriesSyncWorker.schedule(requireContext())
                com.frank.cleantvplayer.tv.HomeScreenSyncManager.triggerSync(requireContext().applicationContext, "in_app_refresh")
                withContext(Dispatchers.Main) {
                    val channelCardPresenter = tvCardPresenter()
                    val rowAdapter = ArrayObjectAdapter(channelCardPresenter)
                    if (channels.isNotEmpty()) {
                        rowAdapter.add(com.frank.cleantvplayer.data.AllChannelsActionItem("TV Guide", "Live TV"))
                        rowAdapter.add(com.frank.cleantvplayer.data.CategorySearchActionItem("live", "Live Channels"))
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
                // 5. Favorite Live TV & Favorites
                refreshFavoriteLiveRow()
                refreshFavoritesRow()

                // 5.5 Watch Later
                refreshWatchLaterRow()

                // 6. DVR Recordings
                refreshDvrRow()

                // 7. Imported Channels (M3U)
                refreshImportedChannelsRow()
        if (authRepository.token.isNotBlank() && com.frank.cleantvplayer.data.EpgCategoryHelper.needsLaunchRefresh()) {
            lifecycleScope.launch(Dispatchers.IO) {
                com.frank.cleantvplayer.data.EpgCategoryHelper.preloadSnapshotIfEmpty(requireContext())
                val refreshed = com.frank.cleantvplayer.data.EpgCategoryHelper.loadGroupedChannels(
                    requireContext(),
                    apiClient,
                    authRepository.token
                )
                val flat = refreshed.flatMap { it.channels }.distinctBy { it.streamId }
                if (flat.isNotEmpty()) {
                    loadedLiveChannels = flat
                    com.frank.cleantvplayer.data.GlobalSearchHelper.updateCachedProviderChannels(flat)
                    withContext(Dispatchers.Main) {
                        if (isAdded && !isDetached) {
                            refreshFavoriteLiveRow()
                        }
                    }
                }
            }
        }

                // 8. Settings, Account, Categories & Diagnostics (Phone mode only; TV exposes all 15 on the left rail)
                if (!DeviceModeManager.isTv(requireContext())) {
                    val settingsAdapter = ArrayObjectAdapter(cardPresenter)
                    val knownVc = com.frank.cleantvplayer.util.FallbackPreferences.getLastKnownUpdateVersionCode(requireContext())
                    val knownVn = com.frank.cleantvplayer.util.FallbackPreferences.getLastKnownUpdateVersionName(requireContext())
                    val checkUpdateLabel = if (knownVc > com.frank.cleantvplayer.BuildConfig.VERSION_CODE && knownVn.isNotBlank()) {
                        "Check for Updates — v$knownVn available"
                    } else {
                        "Check for Updates"
                    }
                    settingsAdapter.add(checkUpdateLabel)
                    settingsAdapter.add("Account & Subscription")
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
                    settingsAdapter.add(com.frank.cleantvplayer.util.BugReportHelper.MENU_LABEL)
                    settingsAdapter.add("Server Settings")
                    settingsAdapter.add("Subtitle API Keys (SubDL / OpenSubtitles / Gemini)")
                    settingsAdapter.add("Clear Saved Login")
                    settingsAdapter.add("Logout")
                    settingsAdapter.add(AppExitHelper.MENU_LABEL)
                    settingsAdapter.add(com.frank.cleantvplayer.util.AppVersionHelper.formatVersionLabel(requireContext()))
                    rowsAdapter.add(ListRow(HeaderItem(999, "Options & Settings"), settingsAdapter))
                }
            }
        }
    }

    private fun resumePlaybackPosition(pos: PlaybackPosition) {
        val healed = com.frank.cleantvplayer.data.PlaybackPositionRepository
            .getInstance(requireContext())
            .healPoisonedEntryIfNeeded(pos)
        val isSeries = healed.type.equals("SERIES", ignoreCase = true)
        val targetMediaId = if (isSeries && healed.streamId > 0 && healed.season != null && healed.episode != null &&
            healed.season >= 0 && healed.episode >= 0
        ) {
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                healed.streamId, healed.season, healed.episode
            )
        } else {
            healed.id
        }
        val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
            if (!isSeries) {
                putExtra(PlaybackActivity.EXTRA_STREAM_URL, healed.streamUrl)
            }
            putExtra(PlaybackActivity.EXTRA_TITLE, healed.title)
            putExtra(PlaybackActivity.EXTRA_STREAM_ID, healed.streamId)
            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, targetMediaId)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, healed.type)
            putExtra(PlaybackActivity.EXTRA_POSTER_URL, healed.posterUrl)
            putExtra(PlaybackActivity.EXTRA_TMDB_ID, healed.tmdbId)
            putExtra(PlaybackActivity.EXTRA_IMDB_ID, healed.imdbId)
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                this, healed.type, healed.title, healed.season, healed.episode
            )
        }
        startActivity(intent)
    }

    private fun tvCardPresenter(
        longClickHandler: (Any?) -> Boolean = createCardLongClickHandler()
    ): CardPresenter = CardPresenter(longClickHandler, createFavoriteToggleHandler())

    private fun itemFavoriteId(item: Any?): String? = when (item) {
        is Channel -> item.id
        is com.frank.cleantvplayer.data.ImportedChannel -> item.id
        is MediaItem -> item.id
        else -> null
    }

    private fun refreshAllVisibleFavoriteBadges(targetId: String? = null, animateView: View? = null) {
        val ctx = context ?: return
        val grid = rowsSupportFragment?.verticalGridView ?: return
        if (!::rowsAdapter.isInitialized) return
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(ctx)
        for (i in 0 until rowsAdapter.size()) {
            val row = rowsAdapter.get(i) as? ListRow ?: continue
            val rowAdapter = row.adapter as? ArrayObjectAdapter ?: continue
            val rowVh = grid.findViewHolderForAdapterPosition(i) ?: continue
            val hGrid = findHorizontalGridInView(rowVh.itemView) ?: continue
            for (j in 0 until rowAdapter.size()) {
                val rowItem = rowAdapter.get(j) ?: continue
                val id = itemFavoriteId(rowItem) ?: continue
                if (targetId != null && id != targetId) continue
                val cardVh = hGrid.findViewHolderForAdapterPosition(j) ?: continue
                val cardView = cardVh.itemView as? ViewGroup ?: continue
                val favType = when (rowItem) {
                    is MediaItem -> rowItem.type
                    else -> "LIVE"
                }
                val isFav = favRepo.isFavorite(favType, id)
                com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(
                    cardView,
                    isFav,
                    animate = (cardView === animateView)
                )
                val baseTitle = when (rowItem) {
                    is Channel -> com.frank.cleantvplayer.data.EpgSanitizer.displayChannelName(rowItem)
                    is com.frank.cleantvplayer.data.ImportedChannel -> rowItem.name
                    is MediaItem -> rowItem.title
                    else -> ""
                }
                if (baseTitle.isNotEmpty()) {
                    com.frank.cleantvplayer.util.FavoriteToggleHelper.applyAccessibility(cardView, baseTitle, isFav) {
                        createFavoriteToggleHandler().invoke(rowItem, cardView)
                    }
                }
            }
        }
    }

    private fun createFavoriteToggleHandler(): (Any?, View) -> Boolean = { item, triggerView ->
        val ctx = context
        if (ctx == null || item == null) {
            false
        } else {
            when (item) {
                is Channel -> {
                    captureContentFocusState()
                    com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleChannel(ctx, item, triggerView) { nowFav ->
                        (triggerView as? ViewGroup)?.let {
                            com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(it, nowFav, animate = true)
                        }
                        refreshAllVisibleFavoriteBadges(item.id, triggerView)
                        refreshFavoriteLiveRow()
                        refreshFavoritesRow()
                    }
                    true
                }
                is com.frank.cleantvplayer.data.ImportedChannel -> {
                    captureContentFocusState()
                    com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleImportedChannel(ctx, item, triggerView) { nowFav ->
                        (triggerView as? ViewGroup)?.let {
                            com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(it, nowFav, animate = true)
                        }
                        refreshAllVisibleFavoriteBadges(item.id, triggerView)
                        refreshFavoriteLiveRow()
                        refreshFavoritesRow()
                    }
                    true
                }
                is MediaItem -> {
                    captureContentFocusState()
                    com.frank.cleantvplayer.util.FavoriteToggleHelper.toggleMedia(ctx, item, triggerView = triggerView) { nowFav ->
                        (triggerView as? ViewGroup)?.let {
                            com.frank.cleantvplayer.util.FavoriteToggleHelper.bindStarBadge(it, nowFav, animate = true)
                        }
                        refreshAllVisibleFavoriteBadges(item.id, triggerView)
                        refreshFavoritesRow()
                    }
                    true
                }
                else -> false
            }
        }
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
                    val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(act)
                    val extras = mutableListOf<Pair<String, () -> Unit>>()
                    if (favRepo.isFavorite(item.type, item.id)) {
                        extras.add("Remove from Favorites" to {
                            favRepo.removeFavorite(item.id, authRepository.token)
                            refreshFavoritesRow()
                            refreshFavoriteLiveRow()
                            Toast.makeText(act, "Removed ${item.title} from Favorites", Toast.LENGTH_SHORT).show()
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
                            refreshFavoriteLiveRow()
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
                                    repo.clearCanonicalAndLegacy(item.streamId ?: -1, item.id)
                                    refreshContinueWatchingRow()
                                    com.frank.cleantvplayer.tv.HomeScreenSyncManager.triggerSync(requireContext().applicationContext, "cw_remove")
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

    private fun refreshContinueWatchingRow() = preservingRailFocus {
        refreshContinueWatchingRowInternal()
    }

    private fun refreshContinueWatchingRowInternal() {
        val repo = PlaybackPositionRepository.getInstance(requireContext())
        val cwItems = repo.getAllContinueWatching()
        val cardPresenter = tvCardPresenter()
        val cwRowAdapter = ArrayObjectAdapter(cardPresenter)
        if (cwItems.isNotEmpty()) {
            cwRowAdapter.add(com.frank.cleantvplayer.data.CategorySearchActionItem("continue_watching", "Continue Watching"))
        }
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
            val grid = rowsSupportFragment?.verticalGridView
            val removedId = (rowsAdapter.get(existingIndex) as? ListRow)?.headerItem?.id
            val wasFocusedInRow = shouldPreserveRailFocus?.invoke() != true && grid?.selectedPosition == existingIndex
            rowsAdapter.removeItems(existingIndex, 1)
            if (removedId != null) rowFocusMemory.remove(removedId)
            if (wasFocusedInRow) {
                grid?.post {
                    if (rowsAdapter.size() > 0) {
                        lastFocusedRowPos = existingIndex.coerceIn(0, rowsAdapter.size() - 1)
                        lastFocusedCardPos = 0
                        focusContentPane()
                    } else {
                        onRestoreRailFocus?.invoke()
                    }
                }
            }
        }
    }

    private fun refreshDvrRow() = preservingRailFocus {
        refreshDvrRowInternal()
    }

    private fun refreshDvrRowInternal() {
        if (!::rowsAdapter.isInitialized) return
        val ctx = requireContext()
        val recordings = DvrManager.getRecordings(ctx)
        val activeSnapshot = com.frank.cleantvplayer.dvr.DvrServiceState.getSnapshot()
        val activeCount = activeSnapshot.size
        val scheduledCount = com.frank.cleantvplayer.dvr.DvrScheduler.getScheduledJobs(ctx).size
        val cardPresenter = tvCardPresenter()
        val dvrRowAdapter = ArrayObjectAdapter(cardPresenter)
        dvrRowAdapter.add(com.frank.cleantvplayer.data.CategorySearchActionItem("dvr", "DVR & Downloads"))
        dvrRowAdapter.add(
            com.frank.cleantvplayer.data.DvrSchedulerActionItem(
                activeCount = activeCount,
                scheduledCount = scheduledCount,
                recordedCount = recordings.size
            )
        )
        activeSnapshot.filter { !it.isDownload && !it.filePath.isNullOrBlank() }
            .filter { act -> recordings.none { it.filePath == act.filePath } }
            .forEach { act ->
                dvrRowAdapter.add(
                    DvrRecording(
                        id = act.recordingKey,
                        title = "● RECORDING • ${act.title}",
                        filePath = act.filePath!!,
                        timestamp = act.startedAtMs,
                        durationMs = act.durationMs,
                        isLive = true,
                        source = "ACTIVE_RECORDING",
                        sizeBytes = act.bytesWritten
                    )
                )
            }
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
        if (recording.source == "ACTIVE_RECORDING") {
            AlertDialog.Builder(requireContext())
                .setTitle(recording.title)
                .setItems(arrayOf("Watch from Start (Chase-Play)", "Cancel")) { dialog, which ->
                    if (which == 0) {
                        val intent = Intent(requireContext(), PlaybackActivity::class.java).apply {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, recording.filePath)
                            putExtra(PlaybackActivity.EXTRA_TITLE, recording.title.removePrefix("● RECORDING • "))
                            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, recording.id)
                            putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "RECORDING")
                        }
                        startActivity(intent)
                    } else {
                        dialog.dismiss()
                    }
                }
                .show()
            return
        }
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
            "Browse by Category" -> {
                LiveGuideNavigator.openCategories(requireContext()) { captureContentFocusState() }
            }
            "Customer Support" -> {
                showCustomerSupportDialog()
            }
            "Clear Saved Login" -> {
                DialogManager.showConfirm(
                    activity = requireActivity(),
                    title = "Clear Saved Login?",
                    message = "Remove saved username and password from this device? Your current session stays signed in until you log out.",
                    positiveLabel = "Clear",
                    negativeLabel = "Cancel",
                    isDestructive = true
                ) {
                    authRepository.clearSavedCredentials()
                    Toast.makeText(requireContext(), "Saved login cleared", Toast.LENGTH_SHORT).show()
                }
            }
            "Logout" -> {
                authRepository.logout()
                val intent = Intent(requireContext(), LoginActivity::class.java).apply {
                    putExtra(LoginActivity.EXTRA_FROM_LOGOUT, true)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(intent)
                requireActivity().finish()
            }
            AppExitHelper.MENU_LABEL -> {
                AppExitHelper.showExitConfirmDialog(requireActivity())
            }
            "Live TV EPG Guide" -> {
                LiveGuideNavigator.openCategories(requireContext()) { captureContentFocusState() }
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
            "Subtitle API Keys (SubDL / OpenSubtitles / Gemini)" -> {
                com.frank.cleantvplayer.subtitles.SubtitleApiKeyStore.showApiKeysDialog(requireContext())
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
            else -> {
                if (action == com.frank.cleantvplayer.util.BugReportHelper.MENU_LABEL) {
                    activity?.let { act ->
                        com.frank.cleantvplayer.util.BugReportHelper.showDialog(
                            activity = act,
                            screenContext = "TV Home / Options & Settings",
                            voiceLauncher = bugReportVoiceLauncher,
                            diagnosticsProvider = {
                                "EPG: ${com.frank.cleantvplayer.data.EpgCategoryHelper.formatDiagnosticsSummary()}\n" +
                                    com.frank.cleantvplayer.util.BufferDiagnosticsTracker.getDiagnosticsReport()
                            }
                        )
                    }
                } else if (action.startsWith("Check for Updates", ignoreCase = true)) {
                    activity?.let { act ->
                        com.frank.cleantvplayer.update.AppUpdateChecker.checkForUpdates(act, lifecycleScope, manual = true)
                    }
                } else if (action.startsWith("App Version:") || action.startsWith("DaoTV v")) {
                    com.frank.cleantvplayer.util.AppVersionHelper.showBuildDetailsDialog(requireContext(), isPhone = false)
                } else {
                    android.util.Log.w("MainBrowseFragment", "Unhandled menu action: $action")
                    Toast.makeText(requireContext(), "Not available yet", Toast.LENGTH_SHORT).show()
                }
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

    private fun refreshFavoriteLiveRow() = preservingRailFocus {
        refreshFavoriteLiveRowInternal()
    }

    private fun refreshFavoriteLiveRowInternal() {
        if (!::rowsAdapter.isInitialized) return
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext())
        val favChannels = com.frank.cleantvplayer.data.EpgCategoryHelper.enrichChannelsWithCachedEpg(
            favRepo.getFavoriteLiveChannels()
        )
        val cardPresenter = tvCardPresenter()
        val rowAdapter = ArrayObjectAdapter(cardPresenter)
        rowAdapter.add(com.frank.cleantvplayer.data.CategorySearchActionItem("favorite_live", "Favorite Live TV"))
        favChannels.forEach { rowAdapter.add(it) }
        rowAdapter.add(com.frank.cleantvplayer.data.FavoriteLiveManageActionItem(favChannels.size))

        var existingIndex = -1
        for (i in 0 until rowsAdapter.size()) {
            val row = rowsAdapter.get(i) as? ListRow
            if (row?.headerItem?.id == 49L) {
                existingIndex = i
                break
            }
        }

        val listRow = ListRow(HeaderItem(49L, "Favorite Live TV (${favChannels.size})"), rowAdapter)
        if (existingIndex >= 0) {
            val grid = rowsSupportFragment?.verticalGridView
                val wasFocusedInRow = shouldPreserveRailFocus?.invoke() != true && grid?.selectedPosition == existingIndex
                val savedCardPos = rowFocusMemory[49L] ?: lastFocusedCardPos
            rowsAdapter.replace(existingIndex, listRow)
            if (wasFocusedInRow) {
                grid?.post {
                    val rowVh = grid.findViewHolderForAdapterPosition(existingIndex)
                    val hGrid = findHorizontalGridInView(rowVh?.itemView)
                    if (hGrid != null && rowAdapter.size() > 0) {
                        val pos = savedCardPos.coerceIn(0, rowAdapter.size() - 1)
                        hGrid.selectedPosition = pos
                        hGrid.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
                            ?: hGrid.requestFocus()
                    }
                }
            }
        } else {
            val favIndex = (0 until rowsAdapter.size()).firstOrNull {
                (rowsAdapter.get(it) as? ListRow)?.headerItem?.id == 50L
            } ?: -1
            val cwIndex = (0 until rowsAdapter.size()).firstOrNull {
                (rowsAdapter.get(it) as? ListRow)?.headerItem?.id == 10L
            } ?: -1
            val insertAt = when {
                favIndex >= 0 -> favIndex
                cwIndex >= 0 -> cwIndex + 1
                else -> 0
            }
            rowsAdapter.add(insertAt.coerceIn(0, rowsAdapter.size()), listRow)
        }
    }

    private fun showManageFavoriteLiveChannelsDialog() {
        val ctx = requireContext()
        val channels = loadedLiveChannels.sortedWith(compareBy<Channel, String>(String.CASE_INSENSITIVE_ORDER) { it.name.trim() })
        if (channels.isEmpty()) {
            Toast.makeText(ctx, "Live channels are still loading", Toast.LENGTH_SHORT).show()
            return
        }
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(ctx)
        val checked = BooleanArray(channels.size) { idx -> favRepo.isFavorite("LIVE", channels[idx].id) }
        val initialChecked = checked.copyOf()

        val density = ctx.resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }

        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }

        val etFilter = EditText(ctx).apply {
            hint = "🔍 Filter channels (name, city, callsign, #)..."
            setTextColor(android.graphics.Color.WHITE)
            setHintTextColor(android.graphics.Color.parseColor("#9AA4B2"))
            textSize = 14f
            isSingleLine = true
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(ContextCompat.getColor(ctx, R.color.card_background))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        body.addView(etFilter)

        val visibleIndices = channels.indices.toMutableList()
        val displayItems = mutableListOf<String>()
        channels.forEachIndexed { idx, ch -> displayItems.add(ch.name) }

        val listView = android.widget.ListView(ctx).apply {
            choiceMode = android.widget.ListView.CHOICE_MODE_MULTIPLE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(300)
            )
        }
        val listAdapter = object : android.widget.ArrayAdapter<String>(
            ctx,
            android.R.layout.simple_list_item_multiple_choice,
            displayItems
        ) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent)
                (v as? TextView)?.setTextColor(android.graphics.Color.WHITE)
                return v
            }
        }
        listView.adapter = listAdapter

        fun syncListCheckMarks() {
            visibleIndices.forEachIndexed { pos, chanIdx ->
                listView.setItemChecked(pos, checked[chanIdx])
            }
        }
        syncListCheckMarks()

        listView.setOnItemClickListener { _, _, pos, _ ->
            val chanIdx = visibleIndices.getOrNull(pos) ?: return@setOnItemClickListener
            checked[chanIdx] = listView.isItemChecked(pos)
        }

        etFilter.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s?.toString()?.trim().orEmpty()
                visibleIndices.clear()
                displayItems.clear()
                channels.forEachIndexed { idx, ch ->
                    if (q.isBlank() || com.frank.cleantvplayer.data.SearchMatcher.matchesChannel(ch, q, idx + 1)) {
                        visibleIndices.add(idx)
                        displayItems.add(ch.name)
                    }
                }
                listAdapter.notifyDataSetChanged()
                syncListCheckMarks()
            }
        })

        body.addView(listView)

        var syncJob: kotlinx.coroutines.Job? = null
        com.frank.cleantvplayer.util.TvActionBarDialogHelper.showWithStickyActionBar(
            context = ctx,
            title = "Manage Favorite Live TV (${channels.size})",
            bodyView = body,
            wrapInScrollView = false,
            syncLabel = "Sync with server",
            saveLabel = "Save",
            cancelLabel = "Cancel",
            isDirty = { !checked.contentEquals(initialChecked) },
            onSync = { handle ->
                handle.btnSync?.isEnabled = false
                handle.btnSync?.text = "Syncing..."
                handle.btnSave?.isEnabled = false
                syncJob = lifecycleScope.launch(Dispatchers.IO) {
                    val summary = favRepo.syncWithServer(authRepository.token, loadedLiveChannels, loadedHomeCategories)
                    withContext(Dispatchers.Main) {
                        if (!isAdded) return@withContext
                        handle.btnSync?.isEnabled = true
                        handle.btnSync?.text = "Sync with server"
                        handle.btnSave?.isEnabled = true
                        channels.forEachIndexed { idx, ch ->
                            val isFav = favRepo.isFavorite("LIVE", ch.id)
                            checked[idx] = isFav
                            initialChecked[idx] = isFav
                        }
                        syncListCheckMarks()
                        refreshFavoriteLiveRow()
                        refreshFavoritesRow()
                        val msg = when {
                            summary.localOnly -> "Local-only favorites mode is enabled in Labs"
                            summary.errorMessage != null && !summary.isAuthoritativePull -> "Server sync failed: ${summary.errorMessage}"
                            summary.changed -> "Synced with server (+${summary.addedCount} / -${summary.removedCount})"
                            else -> "Synced with server (up to date)"
                        }
                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                        (handle.btnSave ?: handle.btnCancel).requestFocus()
                    }
                }
            },
            onSave = { handle ->
                val token = authRepository.token
                channels.forEachIndexed { idx, ch ->
                    if (checked[idx] != initialChecked[idx]) {
                        if (checked[idx]) {
                            favRepo.addFavoriteChannel(ch, token)
                        } else {
                            favRepo.removeFavorite(ch.id, token)
                        }
                    }
                }
                refreshFavoriteLiveRow()
                refreshFavoritesRow()
                Toast.makeText(ctx, "Updated Favorite Live TV channels", Toast.LENGTH_SHORT).show()
                handle.dialog.dismiss()
            },
            onCancel = { handle ->
                syncJob?.cancel()
                handle.dialog.dismiss()
            }
        )
    }

    private fun refreshFavoritesRow() = preservingRailFocus {
        refreshFavoritesRowInternal()
    }

    private fun refreshFavoritesRowInternal() {
        if (!::rowsAdapter.isInitialized) return
        val favRepo = com.frank.cleantvplayer.data.FavoritesRepository.getInstance(requireContext())
        val favItems = favRepo.getNonLiveFavoriteMediaItems()
        val cardPresenter = tvCardPresenter()
        val favRowAdapter = ArrayObjectAdapter(cardPresenter)
        if (favItems.isNotEmpty()) {
            favRowAdapter.add(com.frank.cleantvplayer.data.CategorySearchActionItem("favorites", "Favorites"))
        }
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
                val grid = rowsSupportFragment?.verticalGridView
                val wasFocusedInRow = shouldPreserveRailFocus?.invoke() != true && grid?.selectedPosition == existingIndex
                val savedCardPos = rowFocusMemory[50L] ?: lastFocusedCardPos
                rowsAdapter.replace(existingIndex, listRow)
                if (wasFocusedInRow) {
                    grid?.post {
                        val rowVh = grid.findViewHolderForAdapterPosition(existingIndex)
                        val hGrid = findHorizontalGridInView(rowVh?.itemView)
                        if (hGrid != null && favRowAdapter.size() > 0) {
                            val pos = savedCardPos.coerceIn(0, favRowAdapter.size() - 1)
                            hGrid.selectedPosition = pos
                            hGrid.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus()
                                ?: hGrid.requestFocus()
                        }
                    }
                }
            } else {
                val favLiveIndex = (0 until rowsAdapter.size()).firstOrNull {
                    (rowsAdapter.get(it) as? ListRow)?.headerItem?.id == 49L
                } ?: -1
                val cwIndex = (0 until rowsAdapter.size()).firstOrNull {
                    (rowsAdapter.get(it) as? ListRow)?.headerItem?.id == 10L
                } ?: -1
                val insertAt = when {
                    favLiveIndex >= 0 -> favLiveIndex + 1
                    cwIndex >= 0 -> cwIndex + 1
                    else -> 0
                }
                rowsAdapter.add(insertAt.coerceIn(0, rowsAdapter.size()), listRow)
            }
        } else if (existingIndex >= 0) {
            val grid = rowsSupportFragment?.verticalGridView
            val removedId = (rowsAdapter.get(existingIndex) as? ListRow)?.headerItem?.id
            val wasFocusedInRow = shouldPreserveRailFocus?.invoke() != true && grid?.selectedPosition == existingIndex
            rowsAdapter.removeItems(existingIndex, 1)
            if (removedId != null) rowFocusMemory.remove(removedId)
            if (wasFocusedInRow) {
                grid?.post {
                    if (rowsAdapter.size() > 0) {
                        lastFocusedRowPos = existingIndex.coerceIn(0, rowsAdapter.size() - 1)
                        lastFocusedCardPos = 0
                        focusContentPane()
                    } else {
                        onRestoreRailFocus?.invoke()
                    }
                }
            }
        }
    }

    private fun refreshWatchLaterRow() = preservingRailFocus {
        refreshWatchLaterRowInternal()
    }

    private fun refreshWatchLaterRowInternal() {
        for (i in rowsAdapter.size() - 1 downTo 0) {
            val row = rowsAdapter.get(i) as? ListRow
            if (row?.headerItem?.id == 51L) {
                rowsAdapter.removeItems(i, 1)
            }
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
        AlertDialog.Builder(requireContext())
            .setTitle("Backup & Restore Settings")
            .setMessage(
                "Includes favorites, reminders, playback positions, DVR settings, and playback/autoplay preferences.\n\n" +
                    "Login credentials and subtitle API keys are excluded for security and must be re-entered on a new device."
            )
            .setPositiveButton("Export to File") { _, _ ->
                exportSettingsLauncher.launch("daotv_backup_${System.currentTimeMillis()}.json")
            }
            .setNeutralButton("Import from File") { _, _ ->
                importSettingsLauncher.launch(arrayOf("application/json", "text/*"))
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun refreshImportedChannelsRow() = preservingRailFocus {
        refreshImportedChannelsRowInternal()
    }

    private fun refreshImportedChannelsRowInternal() {
        val repo = com.frank.cleantvplayer.data.ImportedChannelRepository.getInstance(requireContext())
        val rawChannels = repo.getChannels()
        val chanPrefs = com.frank.cleantvplayer.data.ChannelPreferencesRepository.getInstance(requireContext())
        val channels = if (chanPrefs.getSortMode() == com.frank.cleantvplayer.data.ChannelSortMode.HEALTHY_FIRST) {
            com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.sortImportedHealthyFirst(rawChannels)
        } else {
            rawChannels
        }
        val channelCardPresenter = tvCardPresenter()
        val importedRowAdapter = ArrayObjectAdapter(channelCardPresenter)
        if (channels.isNotEmpty()) {
            importedRowAdapter.add(com.frank.cleantvplayer.data.CategorySearchActionItem("imported", "Imported Channels"))
        }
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
            val grid = rowsSupportFragment?.verticalGridView
            val removedId = (rowsAdapter.get(existingIndex) as? ListRow)?.headerItem?.id
            val wasFocusedInRow = shouldPreserveRailFocus?.invoke() != true && grid?.selectedPosition == existingIndex
            rowsAdapter.removeItems(existingIndex, 1)
            if (removedId != null) rowFocusMemory.remove(removedId)
            if (wasFocusedInRow) {
                grid?.post {
                    if (rowsAdapter.size() > 0) {
                        lastFocusedRowPos = existingIndex.coerceIn(0, rowsAdapter.size() - 1)
                        lastFocusedCardPos = 0
                        focusContentPane()
                    } else {
                        onRestoreRailFocus?.invoke()
                    }
                }
            }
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
                            refreshFavoriteLiveRow()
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
                            refreshFavoriteLiveRow()
                            refreshFavoritesRow()
                        }
                    }
                }
            }
            .show()
    }

    private fun showHamburgerMenuDialog() {
        val labels = arrayOf(
            "Show Thai subtitle search in CC menu",
            "Thai Voice Search (th-TH)",
            "Aggressive Client Retry & Dialogs",
            "Local-only favorites (pause provider sync)",
            "Background DVR Engine",
            "Home-screen Channels (Android TV)",
            "Live TV Timeshift Buffer (uses extra RAM; applies on next playback start)",
            "Automatic update check",
            "Use DNS-over-HTTPS (Cloudflare 1.1.1.1)",
            "Hardware Video Tunneling (applies on next playback)",
            "Third-Party Metadata Enrichment (TMDB / TVMaze / iptv-org)",
            "CMCD Streaming Telemetry Headers (CTA-5004, default OFF)"
        )
        val checked = booleanArrayOf(
            com.frank.cleantvplayer.util.FallbackPreferences.isThaiSubtitlesEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isThaiVoiceSearchEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isAggressiveRetryEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isLocalFavoritesCacheEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isDvrEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isHomeScreenChannelsEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isLiveTimeshiftBufferEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isAutoUpdateCheckEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isDnsOverHttpsEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isTunnelingEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isThirdPartyMetadataEnabled(requireContext()),
            com.frank.cleantvplayer.util.FallbackPreferences.isCmcdEnabled(requireContext())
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
                    6 -> com.frank.cleantvplayer.util.FallbackPreferences.setLiveTimeshiftBufferEnabled(requireContext(), isChecked)
                    7 -> com.frank.cleantvplayer.util.FallbackPreferences.setAutoUpdateCheckEnabled(requireContext(), isChecked)
                    8 -> com.frank.cleantvplayer.util.FallbackPreferences.setDnsOverHttpsEnabled(requireContext(), isChecked)
                    9 -> com.frank.cleantvplayer.util.FallbackPreferences.setTunnelingEnabled(requireContext(), isChecked)
                    10 -> com.frank.cleantvplayer.util.FallbackPreferences.setThirdPartyMetadataEnabled(requireContext(), isChecked)
                    11 -> com.frank.cleantvplayer.util.FallbackPreferences.setCmcdEnabled(requireContext(), isChecked)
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

    private fun showDeviceTierOverrideDialog() {
        val ctx = requireContext()
        val options = arrayOf(
            "Auto (Hardware Detected)",
            "T0 — Constrained (1 GB / 720p, no Multiview)",
            "T1 — Low (1.5 GB / 1080p main, 720p Pane 2)",
            "T2 — Standard (≥2 GB TV, ABR Auto)",
            "T3 — Phone / Tablet (ABR Auto)"
        )
        val keys = arrayOf("auto", "t0", "t1", "t2", "t3")
        val current = com.frank.cleantvplayer.util.FallbackPreferences.getDeviceTierOverride(ctx).lowercase()
        val checkedIdx = keys.indexOf(current).coerceAtLeast(0)
        AlertDialog.Builder(ctx)
            .setTitle("Device Tier Override")
            .setSingleChoiceItems(options, checkedIdx) { dlg, which ->
                com.frank.cleantvplayer.util.FallbackPreferences.setDeviceTierOverride(ctx, keys[which])
                com.frank.cleantvplayer.util.DeviceCapabilities.invalidate()
                runCatching { com.bumptech.glide.Glide.get(ctx.applicationContext).clearMemory() }
                val updated = com.frank.cleantvplayer.util.DeviceCapabilities.get(ctx)
                Toast.makeText(
                    ctx,
                    "Tier: ${updated.tier.name} (detected=${updated.autoDetectedTier.name})",
                    Toast.LENGTH_SHORT
                ).show()
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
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
                Toast.makeText(requireContext(), "Playback buffer set to: $chosen (applies on next playback start)", Toast.LENGTH_SHORT).show()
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

        val caps = com.frank.cleantvplayer.util.DeviceCapabilities.get(requireContext())
        val tierOverrideBadge = if (caps.isOverridden) " [OVERRIDE]" else ""
        val bufferPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(requireContext())
        sb.append("Device Tier: ").append(caps.tier.name).append(tierOverrideBadge)
            .append(" (detected=").append(caps.autoDetectedTier.name)
            .append(", isLowRam=").append(caps.isLowRam).append(", memClass=").append(caps.memoryClassMb).append("MB, totalRam=").append(caps.totalRamMb).append("MB, widthPx=").append(caps.uiWidthPx).append(", lastErr=").append(com.frank.cleantvplayer.util.DeviceCapabilities.lastErrorClass).append(")\n")
        sb.append("Playback buffer: ").append(bufferPreset).append("\n")
        sb.append("EPG cache: ").append(com.frank.cleantvplayer.data.EpgCategoryHelper.formatDiagnosticsSummary()).append("\n")
        sb.append("Mapping: ").append(com.frank.cleantvplayer.data.ChannelIdentityMapper.diagnosticsSummary(requireContext()))
            .append(" iptvOrgCache=").append(com.frank.cleantvplayer.data.IptvOrgMetadataEnricher.cacheSize()).append("\n")
        sb.append("Credits: ").append(com.frank.cleantvplayer.data.IptvOrgMetadataEnricher.ATTRIBUTION_NOTICE).append(" ")
            .append(com.frank.cleantvplayer.data.TvMazeEnricher.ATTRIBUTION_NOTICE).append(" ")
            .append(com.frank.cleantvplayer.data.TmdbByokEnricher.ATTRIBUTION_NOTICE).append(" ")
            .append(com.frank.cleantvplayer.util.SubtitleScorer.ATTRIBUTION_NOTICE).append("\n")
        sb.append("Keys: ").append(com.frank.cleantvplayer.util.ByokKeyStore.diagnosticsStatus(requireContext())).append("\n\n")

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

        sb.append(com.frank.cleantvplayer.util.BufferDiagnosticsTracker.getDiagnosticsReport()).append("\n")
        sb.append(com.frank.cleantvplayer.util.HlsDiagnosticsHelper.getDiagnosticsReport()).append("\n")

        val fullReport = sb.toString().trimEnd()
        val scrollView = ScrollView(requireContext()).apply {
            val tv = TextView(requireContext()).apply {
                text = fullReport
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
            .setNeutralButton("Copy") { _, _ ->
                val redacted = com.frank.cleantvplayer.util.AppVersionHelper.sanitizeDiagnosticsForClipboard(fullReport)
                val cm = requireContext().getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("DaoTV Diagnostics", redacted))
                Toast.makeText(requireContext(), "Diagnostics copied", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Tier Override") { _, _ ->
                showDeviceTierOverrideDialog()
            }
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

        com.frank.cleantvplayer.util.TvActionBarDialogHelper.showWithStickyActionBar(
            context = requireContext(),
            title = "Provider Server Settings",
            bodyView = layout,
            wrapInScrollView = true,
            saveLabel = "Save",
            cancelLabel = "Cancel",
            isDirty = {
                etBaseUrl.text.toString().trim() != config.baseUrl ||
                    etUserAgent.text.toString().trim() != config.userAgent
            },
            onSave = { handle ->
                val newUrl = etBaseUrl.text.toString().trim()
                val newUa = etUserAgent.text.toString().trim()
                val ctx = requireContext()
                com.frank.cleantvplayer.data.ProviderConfigLoader.confirmBaseUrlChangeIfNeeded(
                    ctx,
                    config.baseUrl,
                    newUrl
                ) {
                    ProviderConfig.saveOverrides(ctx, newUrl, newUa)
                    MediaApiClient.getInstance(ctx).reloadConfig()
                    Toast.makeText(ctx, "Settings saved. Refreshing...", Toast.LENGTH_SHORT).show()
                    rowsAdapter.clear()
                    loadData()
                    handle.dialog.dismiss()
                }
            }
        )
    }
}
