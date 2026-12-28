package com.frank.cleantvplayer.ui

import android.app.AlarmManager
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.GlobalSearchHelper
import com.frank.cleantvplayer.data.ImportedChannel
import com.frank.cleantvplayer.data.ImportedChannelRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.dvr.DvrManager
import com.frank.cleantvplayer.dvr.DvrScheduler
import com.frank.cleantvplayer.dvr.DvrSeriesSyncWorker
import com.frank.cleantvplayer.dvr.DvrServiceState
import com.frank.cleantvplayer.dvr.DvrUiDialogs
import com.frank.cleantvplayer.dvr.RetentionWorker
import com.frank.cleantvplayer.util.FallbackPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

class DvrSchedulerActivity : AppCompatActivity() {

    private enum class Tab(val label: String) {
        NOW_RECORDING("Now Recording"),
        TODO_LIST("To-Do List"),
        SERIES_PASSES("Series Passes"),
        RECORDED("Recorded"),
        SETTINGS("Settings")
    }

    private enum class RecordedFilter(val label: String) {
        ALL("All"),
        SHOWS("Shows"),
        MOVIES("Movies"),
        LIVE("Live TV")
    }

    private data class ChannelChoice(
        val label: String,
        val channelId: String?,
        val channelName: String,
        val streamId: Int,
        val streamUrl: String?
    )

    private var currentTab = Tab.TODO_LIST
    private var recordedFilter = RecordedFilter.ALL

    private lateinit var contentContainer: LinearLayout
    private lateinit var dvrSearchBar: com.frank.cleantvplayer.ui.search.CategorySearchBarView
    private var dvrSearchQuery: String = ""
    private val dvrVoiceLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val spoken = com.frank.cleantvplayer.ui.search.VoiceSearchHelper.extractQuery(result)
        if (spoken != null) {
            dvrSearchBar.setQueryText(spoken, triggerSearch = true, isSubmit = true)
        } else {
            dvrSearchBar.focusSearchInput()
        }
    }
    private lateinit var tvEngineStatusBtn: Button
    private lateinit var btnExactAlarm: Button
    private lateinit var tvTunerBadge: TextView
    private lateinit var tvStorageText: TextView
    private lateinit var pbStorage: ProgressBar
    private val tabButtons = mutableMapOf<Tab, Button>()

    private var cachedChannels: List<Channel> = emptyList()
    private var cachedImported: List<ImportedChannel> = emptyList()
    private var renderedActiveKeys: List<String> = emptyList()
    private val activeMetaViews = mutableMapOf<String, TextView>()

    private val dvrChangeListener: () -> Unit = {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                refreshHeader()
                renderActiveTab()
            }
        }
    }

    companion object {
        const val EXTRA_INITIAL_TAB = "extra_initial_tab"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.getStringExtra(EXTRA_INITIAL_TAB).equals("RECORDED", ignoreCase = true)) {
            currentTab = Tab.RECORDED
        }
        buildRootUi()
        loadChannelsForPickers()
        DvrSeriesSyncWorker.schedule(this)

        DvrScheduler.addChangeListener(dvrChangeListener)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                DvrServiceState.activeRecordings.collect {
                    refreshHeader()
                    if (currentTab == Tab.NOW_RECORDING || currentTab == Tab.TODO_LIST) {
                        renderActiveTab()
                    }
                }
            }
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(1000L)
                    if (currentTab == Tab.NOW_RECORDING && DvrServiceState.getSnapshot().isNotEmpty()) {
                        updateNowRecordingMetricsInPlace()
                    }
                }
            }
        }
    }

    private var lastFocusedTabChildIndex: Int = -1
    private var shouldRestoreTabFocus: Boolean = false

    override fun onPause() {
        shouldRestoreTabFocus = false
        val focused = currentFocus
        if (focused != null && ::contentContainer.isInitialized) {
            var idx = -1
            for (i in 0 until contentContainer.childCount) {
                val child = contentContainer.getChildAt(i)
                if (child === focused || (child is ViewGroup && child.findFocus() != null)) {
                    idx = i
                    break
                }
            }
            if (idx >= 0) {
                lastFocusedTabChildIndex = idx
                shouldRestoreTabFocus = true
            }
        }
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        refreshHeader()
        renderActiveTab()
        if (shouldRestoreTabFocus && ::contentContainer.isInitialized && contentContainer.childCount > 0) {
            shouldRestoreTabFocus = false
            val targetIdx = lastFocusedTabChildIndex.coerceIn(0, contentContainer.childCount - 1)
            contentContainer.post {
                val child = contentContainer.getChildAt(targetIdx)
                if (child != null && child.visibility == View.VISIBLE) {
                    if (!child.requestFocus()) {
                        (child as? ViewGroup)?.let { vg ->
                            for (j in 0 until vg.childCount) {
                                val sub = vg.getChildAt(j)
                                if (sub.isFocusable && sub.requestFocus()) break
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        DvrScheduler.removeChangeListener(dvrChangeListener)
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun styleCard(view: View, strokeColor: Int = Color.parseColor("#2A3240")) {
        val drawable = GradientDrawable().apply {
            setColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.card_background))
            cornerRadius = dp(8).toFloat()
            setStroke(dp(1), strokeColor)
        }
        view.background = drawable
    }

    private fun styleFocusableButton(btn: Button, bgColor: Int, textColor: Int) {
        btn.isFocusable = true
        btn.isFocusableInTouchMode = false
        btn.setTextColor(textColor)
        btn.backgroundTintList = android.content.res.ColorStateList.valueOf(bgColor)
        btn.setOnFocusChangeListener { v, hasFocus ->
            v.scaleX = if (hasFocus) 1.04f else 1.0f
            v.scaleY = if (hasFocus) 1.04f else 1.0f
        }
    }

    private fun buildRootUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.background_dark))
            setPadding(dp(16), dp(14), dp(16), dp(16))
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }

        val btnBack = Button(this).apply {
            text = "Back"
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { finish() }
        }
        styleFocusableButton(btnBack, Color.parseColor("#252D3B"), Color.WHITE)
        topBar.addView(btnBack)

        val tvTitle = TextView(this).apply {
            text = "DVR Scheduler & Manager"
            setTextColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.accent_gold))
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setPadding(dp(12), 0, dp(12), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(tvTitle)

        tvEngineStatusBtn = Button(this).apply {
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener {
                val next = !FallbackPreferences.isDvrEnabled(this@DvrSchedulerActivity)
                FallbackPreferences.setDvrEnabled(this@DvrSchedulerActivity, next)
                refreshHeader()
                Toast.makeText(
                    this@DvrSchedulerActivity,
                    if (next) "DVR Engine Enabled" else "DVR Engine Disabled",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        topBar.addView(tvEngineStatusBtn)
        root.addView(topBar)

        // Status & Storage Card
        val statusCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        styleCard(statusCard)

        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        tvTunerBadge = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        statusRow.addView(tvTunerBadge)

        btnExactAlarm = Button(this).apply {
            textSize = 12f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { openExactAlarmSettings() }
        }
        statusRow.addView(btnExactAlarm)
        statusCard.addView(statusRow)

        tvStorageText = TextView(this).apply {
            setTextColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.text_muted))
            textSize = 12f
            setPadding(0, dp(6), 0, dp(4))
        }
        statusCard.addView(tvStorageText)

        pbStorage = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(6))
        }
        statusCard.addView(pbStorage)

        val statusLp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        }
        root.addView(statusCard, statusLp)

        // Tab Strip
        val tabStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, dp(10))
        }
        Tab.values().forEach { tab ->
            val btn = Button(this).apply {
                text = tab.label
                textSize = 12f
                isAllCaps = false
                setPadding(dp(8), dp(6), dp(8), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4)
                }
                setOnClickListener {
                    currentTab = tab
                    updateTabSelection()
                    renderActiveTab()
                }
            }
            tabButtons[tab] = btn
            tabStrip.addView(btn)
        }
        root.addView(tabStrip)

        dvrSearchBar = com.frank.cleantvplayer.ui.search.CategorySearchBarView(this).apply {
            configure(
                categoryLabel = "DVR & Downloads",
                historyScopeKey = "dvr",
                hintText = "🔍 Search DVR recordings, passes & timers...",
                allowEverythingScope = true
            )
            onVoiceRequested = { prompt ->
                com.frank.cleantvplayer.ui.search.VoiceSearchHelper.launch(
                    this@DvrSchedulerActivity,
                    dvrVoiceLauncher,
                    prompt,
                    etQuery
                )
            }
            onQueryChanged = { q, scope, isSubmit ->
                if (scope == com.frank.cleantvplayer.ui.search.CategorySearchBarView.SearchScope.EVERYTHING && q.isNotBlank()) {
                    startActivity(
                        com.frank.cleantvplayer.ui.search.ScopedSearchActivity.createIntent(
                            this@DvrSchedulerActivity,
                            com.frank.cleantvplayer.ui.search.ScopedSearchActivity.CAT_EVERYTHING,
                            q
                        )
                    )
                    setScope(com.frank.cleantvplayer.ui.search.CategorySearchBarView.SearchScope.THIS_CATEGORY)
                } else {
                    dvrSearchQuery = q
                    applyDvrSearchFilter(moveFocusToFirst = isSubmit)
                }
            }
            onBackCleared = {
                dvrSearchQuery = ""
                applyDvrSearchFilter(moveFocusToFirst = false)
            }
        }
        root.addView(dvrSearchBar)

        // Scrollable Tab Content
        val scrollView = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                0,
                1f
            )
        }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(2), 0, dp(24))
        }
        scrollView.addView(contentContainer)
        root.addView(scrollView)

        setContentView(root)
        if (!com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)) {
            com.frank.cleantvplayer.util.WindowInsetsHelper.applyEdgeToEdge(
                this,
                root,
                root.getChildAt(0),
                scrollView
            )
        }
        updateTabSelection()
        refreshHeader()
        renderActiveTab()
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::dvrSearchBar.isInitialized && dvrSearchBar.handleBackPress()) return
                isEnabled = false
                onBackPressedDispatcher.onBackPressed()
            }
        })
    }

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_SEARCH && ::dvrSearchBar.isInitialized) {
            dvrSearchBar.focusSearchInput()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    private fun collectViewText(v: View, out: StringBuilder) {
        if (v is TextView) {
            out.append(' ').append(v.text ?: "")
        } else if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                collectViewText(v.getChildAt(i), out)
            }
        }
    }

    private fun applyDvrSearchFilter(moveFocusToFirst: Boolean = false) {
        if (!::dvrSearchBar.isInitialized || !::contentContainer.isInitialized) return
        val q = dvrSearchQuery.trim()
        var visibleCount = 0
        var firstVisible: View? = null
        for (i in 0 until contentContainer.childCount) {
            val child = contentContainer.getChildAt(i)
            if (q.isBlank()) {
                child.visibility = View.VISIBLE
                visibleCount++
            } else {
                val sb = StringBuilder()
                collectViewText(child, sb)
                val matches = com.frank.cleantvplayer.data.SearchMatcher.matchesText(q, sb.toString())
                child.visibility = if (matches) View.VISIBLE else View.GONE
                if (matches) {
                    visibleCount++
                    if (firstVisible == null) firstVisible = child
                }
            }
        }
        dvrSearchBar.updateResultStatus(visibleCount, "items")
        if (moveFocusToFirst && q.isNotBlank() && firstVisible != null) {
            firstVisible.requestFocus()
        }
    }

    private fun updateTabSelection() {
        val gold = ContextCompat.getColor(this, R.color.accent_gold)
        val dark = ContextCompat.getColor(this, R.color.background_dark)
        val idleBg = Color.parseColor("#1F2633")
        tabButtons.forEach { (tab, btn) ->
            if (tab == currentTab) {
                styleFocusableButton(btn, gold, dark)
            } else {
                styleFocusableButton(btn, idleBg, Color.WHITE)
            }
        }
    }

    private fun refreshHeader() {
        val dvrEnabled = FallbackPreferences.isDvrEnabled(this)
        tvEngineStatusBtn.text = if (dvrEnabled) "DVR: ON" else "DVR: OFF"
        styleFocusableButton(
            tvEngineStatusBtn,
            if (dvrEnabled) Color.parseColor("#2E7D32") else Color.parseColor("#8E2424"),
            Color.WHITE
        )

        val activeCount = DvrServiceState.getSnapshot().count { !it.isDownload }
        val maxTuners = DvrScheduler.getMaxConcurrentTuners(this)
        val scheduledCount = DvrScheduler.getScheduledJobs(this).size
        tvTunerBadge.text = "$activeCount/$maxTuners Active Tuners • $scheduledCount Scheduled"

        val alarmManager = getSystemService(ALARM_SERVICE) as AlarmManager
        val exactAllowed = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
        if (exactAllowed) {
            btnExactAlarm.text = "Exact Alarms: OK"
            styleFocusableButton(btnExactAlarm, Color.parseColor("#1F3A2B"), Color.parseColor("#81C784"))
        } else {
            btnExactAlarm.text = "Grant Exact Alarms"
            styleFocusableButton(btnExactAlarm, Color.parseColor("#B71C1C"), Color.WHITE)
        }

        val stats = DvrScheduler.getDvrStorageStats(this)
        val freeStr = if (stats.freeBytes == Long.MAX_VALUE) "Unknown" else DvrUiDialogs.formatBytes(stats.freeBytes)
        tvStorageText.text = "DVR Storage: ${DvrUiDialogs.formatBytes(stats.usedBytes)} used (${stats.fileCount} files) • $freeStr free"
        if (stats.freeBytes != Long.MAX_VALUE && (stats.usedBytes + stats.freeBytes) > 0L) {
            val pct = ((stats.usedBytes * 100L) / (stats.usedBytes + stats.freeBytes)).toInt().coerceIn(0, 100)
            pbStorage.progress = pct
        } else {
            pbStorage.progress = 0
        }
    }

    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                        data = Uri.parse("package:$packageName")
                    }
                )
            } catch (_: Exception) {
                Toast.makeText(this, "Open system Settings -> Apps -> DaoTV -> Alarms & reminders", Toast.LENGTH_LONG).show()
            }
        } else {
            Toast.makeText(this, "Exact alarms are automatically allowed on this Android version", Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderActiveTab() {
        if (!::contentContainer.isInitialized) return
        if (currentTab == Tab.NOW_RECORDING) {
            val active = DvrServiceState.getSnapshot()
            val keys = active.map { it.recordingKey }
            if (keys.isNotEmpty() && keys == renderedActiveKeys && activeMetaViews.keys.containsAll(keys)) {
                updateNowRecordingMetricsInPlace(active)
                return
            }
        }
        renderedActiveKeys = emptyList()
        activeMetaViews.clear()
        contentContainer.removeAllViews()
        when (currentTab) {
            Tab.NOW_RECORDING -> renderNowRecordingTab()
            Tab.TODO_LIST -> renderTodoListTab()
            Tab.SERIES_PASSES -> renderSeriesPassesTab()
            Tab.RECORDED -> renderRecordedTab()
            Tab.SETTINGS -> renderSettingsTab()
        }
        if (dvrSearchQuery.isNotBlank()) {
            applyDvrSearchFilter(moveFocusToFirst = false)
        }
    }

    private fun updateNowRecordingMetricsInPlace(active: List<DvrServiceState.ActiveRecordingInfo> = DvrServiceState.getSnapshot()) {
        val now = System.currentTimeMillis()
        if (active.map { it.recordingKey } != renderedActiveKeys) {
            renderActiveTab()
            return
        }
        active.forEach { info ->
            val tvMeta = activeMetaViews[info.recordingKey] ?: return@forEach
            val elapsedSec = ((now - info.startedAtMs) / 1000L).coerceAtLeast(0L)
            val totalSec = (info.durationMs / 1000L).coerceAtLeast(1L)
            val remSec = (totalSec - elapsedSec).coerceAtLeast(0L)
            tvMeta.text = "${info.statusText} • ${formatDuration(elapsedSec)} elapsed / ${formatDuration(remSec)} left • ${DvrUiDialogs.formatBytes(info.bytesWritten)}"
        }
    }

    // --- Tab 1: Now Recording ---

    private fun renderNowRecordingTab() {
        val active = DvrServiceState.getSnapshot()
        if (active.isEmpty()) {
            renderedActiveKeys = emptyList()
            activeMetaViews.clear()
            addEmptyState("No recordings or downloads in progress.")
            return
        }
        renderedActiveKeys = active.map { it.recordingKey }
        activeMetaViews.clear()
        val now = System.currentTimeMillis()
        active.forEach { info ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            }
            styleCard(card, Color.parseColor("#D32F2F"))

            val elapsedSec = ((now - info.startedAtMs) / 1000L).coerceAtLeast(0L)
            val totalSec = (info.durationMs / 1000L).coerceAtLeast(1L)
            val remSec = (totalSec - elapsedSec).coerceAtLeast(0L)

            val tvHead = TextView(this).apply {
                text = "● ${info.title}${info.channelName?.let { " ($it)" } ?: ""}"
                setTextColor(Color.WHITE)
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
            }
            card.addView(tvHead)

            val tvMeta = TextView(this).apply {
                text = "${info.statusText} • ${formatDuration(elapsedSec)} elapsed / ${formatDuration(remSec)} left • ${DvrUiDialogs.formatBytes(info.bytesWritten)}"
                setTextColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.text_muted))
                textSize = 13f
                setPadding(0, dp(4), 0, dp(8))
            }
            activeMetaViews[info.recordingKey] = tvMeta
            card.addView(tvMeta)

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            if (!info.isDownload) {
                val btnStopSave = Button(this).apply {
                    text = "Stop & Save"
                    setOnClickListener {
                        DvrScheduler.stopActiveRecording(this@DvrSchedulerActivity, info.recordingKey, keepPartial = true)
                        Toast.makeText(this@DvrSchedulerActivity, "Stopping & saving ${info.title}", Toast.LENGTH_SHORT).show()
                    }
                }
                styleFocusableButton(btnStopSave, ContextCompat.getColor(this, R.color.accent_gold), Color.BLACK)
                btnRow.addView(btnStopSave, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                })
            }

            val btnCancel = Button(this).apply {
                text = "Cancel & Discard"
                setOnClickListener {
                    DvrScheduler.stopActiveRecording(this@DvrSchedulerActivity, info.recordingKey, keepPartial = false)
                    Toast.makeText(this@DvrSchedulerActivity, "Cancelling ${info.title}", Toast.LENGTH_SHORT).show()
                }
            }
            styleFocusableButton(btnCancel, Color.parseColor("#8E2424"), Color.WHITE)
            btnRow.addView(btnCancel)

            card.addView(btnRow)
            contentContainer.addView(card)
        }
    }

    // --- Tab 2: To-Do List ---

    private fun renderTodoListTab() {
        val btnNew = Button(this).apply {
            text = "+ Manual Schedule"
            setOnClickListener { showManualScheduleDialog(null) }
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        styleFocusableButton(btnNew, ContextCompat.getColor(this, R.color.accent_gold), Color.BLACK)
        contentContainer.addView(btnNew)

        val jobs = DvrScheduler.getScheduledJobs(this)
        if (jobs.isEmpty()) {
            addEmptyState("No scheduled DVR timers. Tap \"+ Manual Schedule\" or schedule from the EPG.")
            return
        }

        val fmt = SimpleDateFormat("EEE MMM d, HH:mm", Locale.getDefault())
        jobs.forEach { job ->
            val conflictResult = DvrScheduler.findConflictResult(
                this,
                job.effectiveStartMs,
                job.effectiveEndMs,
                excludeKey = job.recordingKey
            )
            val hasConflict = !conflictResult.isEmpty
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            }
            styleCard(card, if (hasConflict) Color.parseColor("#E53935") else Color.parseColor("#2A3240"))

            val badges = mutableListOf<String>()
            if (job.prePaddingMs > 0 || job.postPaddingMs > 0) {
                badges.add("-${job.prePaddingMs / 60000}m/+${job.postPaddingMs / 60000}m")
            }
            if (job.recurrence != DvrScheduler.Recurrence.ONCE) {
                badges.add(job.recurrence.name)
            }
            if (!job.seriesRuleId.isNullOrBlank()) {
                badges.add("SERIES")
            }
            badges.add(if (job.isExactAlarm) "EXACT" else "INEXACT")

            val tvTitle = TextView(this).apply {
                text = "${job.title}${job.channelName?.let { " • $it" } ?: ""}"
                setTextColor(Color.WHITE)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
            }
            card.addView(tvTitle)

            val tvSub = TextView(this).apply {
                text = "${fmt.format(Date(job.startEpochMs))} (${job.durationMs / 60000}m) • ${badges.joinToString(" • ")}"
                setTextColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.text_muted))
                textSize = 12f
                setPadding(0, dp(4), 0, dp(4))
            }
            card.addView(tvSub)

            if (hasConflict) {
                val tvConflict = TextView(this).apply {
                    text = "CONFLICT with: ${conflictResult.summary()}"
                    setTextColor(Color.parseColor("#FF8A80"))
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, 0, 0, dp(6))
                }
                card.addView(tvConflict)
            }

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val btnEdit = Button(this).apply {
                text = "Edit"
                setOnClickListener { showManualScheduleDialog(job) }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
            }
            styleFocusableButton(btnEdit, Color.parseColor("#2A3548"), Color.WHITE)
            btnRow.addView(btnEdit)

            val btnCancel = Button(this).apply {
                text = "Cancel Timer"
                setOnClickListener {
                    DvrScheduler.cancelScheduledJob(this@DvrSchedulerActivity, job.recordingKey)
                    Toast.makeText(this@DvrSchedulerActivity, "Cancelled ${job.title}", Toast.LENGTH_SHORT).show()
                    refreshHeader()
                    renderActiveTab()
                }
            }
            styleFocusableButton(btnCancel, Color.parseColor("#8E2424"), Color.WHITE)
            btnRow.addView(btnCancel)

            card.addView(btnRow)
            contentContainer.addView(card)
        }
    }

    // --- Tab 3: Series Passes ---

    private fun renderSeriesPassesTab() {
        val btnRowTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val btnNew = Button(this).apply {
            text = "+ New Series Pass"
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { showSeriesPassDialog(null) }
        }
        styleFocusableButton(btnNew, ContextCompat.getColor(this, R.color.accent_gold), Color.BLACK)
        btnRowTop.addView(btnNew)

        val btnSync = Button(this).apply {
            text = "Sync EPG Now"
            setOnClickListener {
                lifecycleScope.launch(Dispatchers.IO) {
                    val channels = if (cachedChannels.isNotEmpty()) cachedChannels else {
                        try {
                            MediaApiClient.getInstance(this@DvrSchedulerActivity)
                                .getLiveChannels(AuthRepository(this@DvrSchedulerActivity).getToken())
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                    val added = DvrScheduler.syncSeriesRulesWithEpg(this@DvrSchedulerActivity, channels)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@DvrSchedulerActivity, "EPG Sync scheduled $added episode(s)", Toast.LENGTH_SHORT).show()
                        refreshHeader()
                        renderActiveTab()
                    }
                }
            }
        }
        styleFocusableButton(btnSync, Color.parseColor("#2A3548"), Color.WHITE)
        btnRowTop.addView(btnSync)
        contentContainer.addView(btnRowTop)

        val rules = DvrScheduler.getSeriesRules(this)
        if (rules.isEmpty()) {
            addEmptyState("No Series Passes yet. Tap \"+ New Series Pass\" to auto-record upcoming episodes.")
            return
        }

        rules.forEachIndexed { idx, rule ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
            }
            styleCard(card)

            val topRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val tvTitle = TextView(this).apply {
                text = "#${idx + 1} ${rule.queryTitle}"
                setTextColor(Color.WHITE)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            topRow.addView(tvTitle)

            val sw = Switch(this).apply {
                isChecked = rule.enabled
                isFocusable = true
                setOnCheckedChangeListener { _, checked ->
                    DvrScheduler.saveSeriesRule(this@DvrSchedulerActivity, rule.copy(enabled = checked))
                }
            }
            topRow.addView(sw)
            card.addView(topRow)

            val keepText = when (rule.keepPolicy) {
                DvrScheduler.KeepPolicy.KEEP_LAST_N -> "Keep Last ${rule.keepCount}"
                DvrScheduler.KeepPolicy.UNTIL_SPACE_NEEDED -> "Until Space Needed"
                DvrScheduler.KeepPolicy.UNTIL_DELETED -> "Keep Until Deleted"
            }
            val tvSub = TextView(this).apply {
                text = "Channel: ${rule.channelName ?: "Any Channel"} • -${rule.prePaddingMs / 60000}m/+${rule.postPaddingMs / 60000}m • $keepText"
                setTextColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.text_muted))
                textSize = 12f
                setPadding(0, dp(4), 0, dp(8))
            }
            card.addView(tvSub)

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val btnUp = Button(this).apply {
                text = "Up"
                isEnabled = idx > 0
                setOnClickListener {
                    DvrScheduler.moveSeriesRulePriority(this@DvrSchedulerActivity, rule.ruleId, -1)
                    renderActiveTab()
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
            }
            styleFocusableButton(btnUp, Color.parseColor("#2A3548"), Color.WHITE)
            btnRow.addView(btnUp)

            val btnDown = Button(this).apply {
                text = "Down"
                isEnabled = idx < rules.lastIndex
                setOnClickListener {
                    DvrScheduler.moveSeriesRulePriority(this@DvrSchedulerActivity, rule.ruleId, 1)
                    renderActiveTab()
                }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
            }
            styleFocusableButton(btnDown, Color.parseColor("#2A3548"), Color.WHITE)
            btnRow.addView(btnDown)

            val btnEdit = Button(this).apply {
                text = "Edit"
                setOnClickListener { showSeriesPassDialog(rule) }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(6)
                }
            }
            styleFocusableButton(btnEdit, Color.parseColor("#2A3548"), Color.WHITE)
            btnRow.addView(btnEdit)

            val btnDel = Button(this).apply {
                text = "Delete"
                setOnClickListener {
                    DvrScheduler.deleteSeriesRule(this@DvrSchedulerActivity, rule.ruleId)
                    renderActiveTab()
                }
            }
            styleFocusableButton(btnDel, Color.parseColor("#8E2424"), Color.WHITE)
            btnRow.addView(btnDel)

            card.addView(btnRow)
            contentContainer.addView(card)
        }
    }

    // --- Tab 4: Recorded Library ---

    private fun renderRecordedTab() {
        val filterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            }
        }
        val gold = ContextCompat.getColor(this, R.color.accent_gold)
        val dark = ContextCompat.getColor(this, R.color.background_dark)
        RecordedFilter.values().forEach { filter ->
            val btn = Button(this).apply {
                text = filter.label
                textSize = 12f
                isAllCaps = false
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(4)
                }
                setOnClickListener {
                    recordedFilter = filter
                    renderActiveTab()
                }
            }
            styleFocusableButton(btn, if (filter == recordedFilter) gold else Color.parseColor("#1F2633"), if (filter == recordedFilter) dark else Color.WHITE)
            filterRow.addView(btn)
        }
        contentContainer.addView(filterRow)

        val allLocal = DvrManager.getRecordings(this)
        val cloudDb = com.frank.cleantvplayer.cloud.CloudUploadDb.getInstance(this)
        val uploadJobsByRecId = cloudDb.getAllJobs().associateBy { it.recordingId }
        val localIds = allLocal.map { it.id }.toSet()
        val cloudOnlyRecs = cloudDb.getCloudRecordings()
            .filter { it.recordingId !in localIds }
            .map { e ->
                DvrRecording(
                    id = e.recordingId,
                    title = e.title,
                    filePath = "${com.frank.cleantvplayer.cloud.CloudDriveDataSource.SCHEME}://${e.remoteFileId}",
                    timestamp = e.timestampMs,
                    durationMs = e.durationMs,
                    isLive = e.isLive,
                    source = "CLOUD",
                    quality = e.quality,
                    mediaType = e.mediaType,
                    sizeBytes = e.sizeBytes,
                    channelName = e.channelName,
                    sha256 = e.sha256,
                    providerFileId = e.remoteFileId,
                    cloudStatus = "CLOUD_ONLY"
                )
            }
        val allRecordings = (allLocal + cloudOnlyRecs).sortedByDescending { it.timestamp }
        val filtered = allRecordings.filter { rec ->
            when (recordedFilter) {
                RecordedFilter.ALL -> true
                RecordedFilter.SHOWS -> rec.mediaType.equals("SERIES", ignoreCase = true) || !rec.seriesRuleId.isNullOrBlank()
                RecordedFilter.MOVIES -> !rec.isLive && !rec.mediaType.equals("SERIES", ignoreCase = true) && rec.seriesRuleId.isNullOrBlank()
                RecordedFilter.LIVE -> rec.isLive || rec.mediaType.equals("LIVE", ignoreCase = true)
            }
        }

        val lastCloudErr = com.frank.cleantvplayer.cloud.CloudPreferences.getLastError(this)
        if (!lastCloudErr.isNullOrBlank()) {
            val tvErr = TextView(this).apply {
                text = "Cloud notice: $lastCloudErr"
                setTextColor(Color.parseColor("#FFB300"))
                textSize = 12f
                setPadding(dp(4), dp(2), dp(4), dp(6))
            }
            contentContainer.addView(tvErr)
        }

        if (filtered.isEmpty()) {
            addEmptyState("No recorded items in ${recordedFilter.label}.")
            return
        }

        // Bulk delete button
        val btnBulkDelete = Button(this).apply {
            text = "Bulk Delete (${filtered.size})"
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
            setOnClickListener {
                AlertDialog.Builder(this@DvrSchedulerActivity)
                    .setTitle("Delete ${filtered.size} Recording(s)?")
                    .setMessage("Removes visible items in ${recordedFilter.label} (local and/or cached cloud list).")
                    .setPositiveButton("Delete All") { _, _ ->
                        filtered.forEach { rec ->
                            if (rec.source == "CLOUD" && !rec.providerFileId.isNullOrBlank()) {
                                cloudDb.deleteCloudRecording(rec.providerFileId)
                            } else {
                                DvrManager.deleteRecording(rec, this@DvrSchedulerActivity)
                            }
                            cloudDb.deleteJobByRecordingId(rec.id)
                        }
                        refreshHeader()
                        renderActiveTab()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        styleFocusableButton(btnBulkDelete, Color.parseColor("#5C1F1F"), Color.WHITE)
        contentContainer.addView(btnBulkDelete)

        val fmt = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault())
        filtered.forEach { rec ->
            val job = uploadJobsByRecId[rec.id]
            val isCloudOnly = rec.source == "CLOUD"
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                }
                setOnClickListener { playRecording(rec) }
                setOnLongClickListener {
                    if (isCloudOnly) {
                        AlertDialog.Builder(this@DvrSchedulerActivity)
                            .setTitle("Remove Cloud Recording?")
                            .setMessage("${rec.title}\nRemove from local cloud list?")
                            .setPositiveButton("Remove") { _, _ ->
                                rec.providerFileId?.let { cloudDb.deleteCloudRecording(it) }
                                refreshHeader()
                                renderActiveTab()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    } else {
                        DvrUiDialogs.confirmDeleteRecording(this@DvrSchedulerActivity, rec) {
                            refreshHeader()
                            renderActiveTab()
                        }
                    }
                    true
                }
            }
            styleCard(card)

            val file = if (!isCloudOnly) File(rec.filePath) else null
            val sizeBytes = if (file != null && file.exists()) file.length() else rec.sizeBytes
            val sizeStr = DvrUiDialogs.formatBytes(sizeBytes)
            val badge = when {
                isCloudOnly -> " [CLOUD]"
                job?.status == com.frank.cleantvplayer.cloud.UploadStatus.COMPLETED -> " [LOCAL + CLOUD]"
                job?.status == com.frank.cleantvplayer.cloud.UploadStatus.UPLOADING -> {
                    val p = if (job.totalBytes > 0L) ((job.uploadedBytes * 100L) / job.totalBytes).toInt() else 0
                    " [UPLOADING $p%]"
                }
                job?.status == com.frank.cleantvplayer.cloud.UploadStatus.QUEUED -> " [QUEUED]"
                job?.status == com.frank.cleantvplayer.cloud.UploadStatus.PAUSED -> " [PAUSED]"
                job?.status == com.frank.cleantvplayer.cloud.UploadStatus.FAILED -> " [UPLOAD FAILED]"
                else -> " [LOCAL]"
            }
            val tvTitle = TextView(this).apply {
                text = rec.title + badge
                setTextColor(Color.WHITE)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
            }
            card.addView(tvTitle)

            val tvMeta = TextView(this).apply {
                text = "${fmt.format(Date(rec.timestamp))} • $sizeStr • ${rec.source}${rec.quality?.let { " ($it)" } ?: ""}"
                setTextColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.text_muted))
                textSize = 12f
                setPadding(0, dp(4), 0, dp(4))
            }
            card.addView(tvMeta)

            if (!job?.failureReason.isNullOrBlank()) {
                val tvFail = TextView(this).apply {
                    text = "Upload status: ${job?.failureReason}"
                    setTextColor(Color.parseColor("#FFB300"))
                    textSize = 12f
                    setPadding(0, 0, 0, dp(6))
                }
                card.addView(tvFail)
            }

            val lastMod = file?.lastModified()?.takeIf { it > 0L } ?: rec.timestamp
            val expBadge = if (!isCloudOnly) RetentionWorker.formatExpirationBadge(lastMod) else null
            if (expBadge != null) {
                val tvExpire = TextView(this).apply {
                    text = expBadge.first
                    setTextColor(Color.parseColor(if (expBadge.second) "#FF5252" else "#FFB300"))
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setPadding(0, 0, 0, dp(8))
                }
                card.addView(tvExpire)
            } else {
                tvMeta.setPadding(0, dp(4), 0, dp(8))
            }

            val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val btnPlay = Button(this).apply {
                text = "Play"
                setOnClickListener { playRecording(rec) }
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
            }
            styleFocusableButton(btnPlay, gold, dark)
            btnRow.addView(btnPlay)

            if (job != null && (job.status == com.frank.cleantvplayer.cloud.UploadStatus.UPLOADING || job.status == com.frank.cleantvplayer.cloud.UploadStatus.QUEUED)) {
                val btnPause = Button(this).apply {
                    text = "Pause"
                    setOnClickListener {
                        com.frank.cleantvplayer.cloud.CloudUploadService.pauseJob(this@DvrSchedulerActivity, job.id)
                        renderActiveTab()
                    }
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8)
                    }
                }
                styleFocusableButton(btnPause, Color.parseColor("#37474F"), Color.WHITE)
                btnRow.addView(btnPause)
            } else if (job != null && (job.status == com.frank.cleantvplayer.cloud.UploadStatus.PAUSED || job.status == com.frank.cleantvplayer.cloud.UploadStatus.FAILED)) {
                val btnResume = Button(this).apply {
                    text = "Resume"
                    setOnClickListener {
                        com.frank.cleantvplayer.cloud.CloudUploadService.resumeJob(this@DvrSchedulerActivity, job.id)
                        renderActiveTab()
                    }
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8)
                    }
                }
                styleFocusableButton(btnResume, Color.parseColor("#2E7D32"), Color.WHITE)
                btnRow.addView(btnResume)
            }

            if (job != null && job.status != com.frank.cleantvplayer.cloud.UploadStatus.COMPLETED && job.status != com.frank.cleantvplayer.cloud.UploadStatus.CANCELLED) {
                val btnCancel = Button(this).apply {
                    text = "Cancel"
                    setOnClickListener {
                        com.frank.cleantvplayer.cloud.CloudUploadService.cancelJob(this@DvrSchedulerActivity, job.id)
                        renderActiveTab()
                    }
                    layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = dp(8)
                    }
                }
                styleFocusableButton(btnCancel, Color.parseColor("#6D4C41"), Color.WHITE)
                btnRow.addView(btnCancel)
            }

            val btnDelete = Button(this).apply {
                text = "Delete"
                setOnClickListener {
                    if (isCloudOnly) {
                        rec.providerFileId?.let { cloudDb.deleteCloudRecording(it) }
                        refreshHeader()
                        renderActiveTab()
                    } else {
                        DvrUiDialogs.confirmDeleteRecording(this@DvrSchedulerActivity, rec) {
                            cloudDb.deleteJobByRecordingId(rec.id)
                            refreshHeader()
                            renderActiveTab()
                        }
                    }
                }
            }
            styleFocusableButton(btnDelete, Color.parseColor("#8E2424"), Color.WHITE)
            btnRow.addView(btnDelete)

            card.addView(btnRow)
            contentContainer.addView(card)
        }
    }

    private fun playRecording(rec: DvrRecording) {
        val intent = Intent(this, PlaybackActivity::class.java).apply {
            putExtra(PlaybackActivity.EXTRA_STREAM_URL, rec.filePath)
            putExtra(PlaybackActivity.EXTRA_TITLE, rec.title)
            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, rec.id)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "RECORDING")
        }
        startActivity(intent)
    }

    // --- Tab 5: Settings ---

    private fun renderSettingsTab() {
        val preOptions = listOf(0, 1, 2, 5, 10)
        val postOptions = listOf(0, 2, 5, 10, 15, 30)
        val currentPreMin = (DvrScheduler.getDefaultPrePaddingMs(this) / 60000L).toInt()
        val currentPostMin = (DvrScheduler.getDefaultPostPaddingMs(this) / 60000L).toInt()
        val currentTuners = DvrScheduler.getMaxConcurrentTuners(this)
        val currentMinFreeMb = (DvrScheduler.getMinFreeSpaceBytes(this) / (1024L * 1024L)).toInt()

        addSettingButton("Default Start Padding (Pre): $currentPreMin min") {
            val labels = preOptions.map { "$it min" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Default Start Padding")
                .setItems(labels) { _, which ->
                    DvrScheduler.setDefaultPrePaddingMs(this, preOptions[which] * 60_000L)
                    renderActiveTab()
                }
                .show()
        }

        addSettingButton("Default End Padding (Post): $currentPostMin min") {
            val labels = postOptions.map { "$it min" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("Default End Padding")
                .setItems(labels) { _, which ->
                    DvrScheduler.setDefaultPostPaddingMs(this, postOptions[which] * 60_000L)
                    renderActiveTab()
                }
                .show()
        }

        addSettingButton("Max Concurrent Recordings (Tuners): $currentTuners") {
            AlertDialog.Builder(this)
                .setTitle("Max Concurrent Tuners")
                .setItems(arrayOf("1 Tuner (Serialized - Recommended)", "2 Tuners (Concurrent)")) { _, which ->
                    DvrScheduler.setMaxConcurrentTuners(this, if (which == 1) 2 else 1)
                    refreshHeader()
                    renderActiveTab()
                }
                .show()
        }

        addSettingButton("Minimum Free Space Floor: ${if (currentMinFreeMb >= 1024) "${currentMinFreeMb / 1024} GB" else "$currentMinFreeMb MB"}") {
            val sizesMb = listOf(500, 1024, 2048)
            AlertDialog.Builder(this)
                .setTitle("Auto-Cleanup Free Space Floor")
                .setItems(arrayOf("500 MB", "1 GB", "2 GB")) { _, which ->
                    DvrScheduler.setMinFreeSpaceBytes(this, sizesMb[which] * 1024L * 1024L)
                    renderActiveTab()
                }
                .show()
        }

        val currentProfile = DvrScheduler.getCompressionProfile(this)
        addSettingButton("Recording Compression: ${currentProfile.label}") {
            val profiles = DvrScheduler.CompressionProfile.values()
            AlertDialog.Builder(this)
                .setTitle("Recording Compression")
                .setItems(profiles.map { it.label }.toTypedArray()) { _, which ->
                    DvrScheduler.setCompressionProfile(this, profiles[which])
                    renderActiveTab()
                }
                .show()
        }

        val onlyWhenIdle = DvrScheduler.isCompressOnlyWhenIdle(this)
        addSettingButton("Only compress when no recording is active: ${if (onlyWhenIdle) "ON" else "OFF"}") {
            DvrScheduler.setCompressOnlyWhenIdle(this, !onlyWhenIdle)
            renderActiveTab()
        }

        addSettingButton("Exact Alarm Permission Settings") {
            openExactAlarmSettings()
        }

        addSettingButton("Battery Optimization Settings") {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(this, "Open system Settings -> Battery to allow background DVR", Toast.LENGTH_LONG).show()
            }
        }

        // --- Cloud Backup & Google Drive (Phase 1) ---
        val cloudHeader = TextView(this).apply {
            text = "Cloud DVR & Google Drive Backup"
            setTextColor(Color.parseColor("#D4AF37"))
            textSize = 15f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(16), 0, dp(4))
        }
        contentContainer.addView(cloudHeader)

        val gdriveSignedIn = com.frank.cleantvplayer.cloud.CloudTokenStore.isSignedIn(
            this, com.frank.cleantvplayer.cloud.GoogleDriveProvider.providerId
        )
        val cachedQuota = com.frank.cleantvplayer.cloud.CloudPreferences.getCachedQuota(this)
        val tvCloudInfo = TextView(this).apply {
            text = if (gdriveSignedIn) {
                "Connected (scope: drive.file) • ${com.frank.cleantvplayer.cloud.CloudUiDialogs.formatQuotaSummary(cachedQuota)}"
            } else {
                "Not connected to Google Drive"
            }
            setTextColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.text_muted))
            textSize = 12f
            setPadding(0, 0, 0, dp(8))
        }
        contentContainer.addView(tvCloudInfo)

        if (!gdriveSignedIn) {
            addSettingButton("Sign in to Google Drive (TV Code)") {
                com.frank.cleantvplayer.cloud.CloudUiDialogs.showGoogleDriveSignInDialog(this) {
                    renderActiveTab()
                }
            }
        } else {
            addSettingButton("Refresh Drive Quota & Storage") {
                com.frank.cleantvplayer.cloud.CloudUiDialogs.refreshQuotaAsync(this) {
                    renderActiveTab()
                }
            }
            addSettingButton("Back Up Settings & Watchlist Now") {
                Toast.makeText(this, "Uploading backup to Google Drive...", Toast.LENGTH_SHORT).show()
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = com.frank.cleantvplayer.cloud.CloudBackupWorker.runBackupNow(this@DvrSchedulerActivity)
                    withContext(Dispatchers.Main) {
                        val msg = when (res) {
                            is com.frank.cleantvplayer.cloud.CloudResult.Ok -> "Backup saved: ${res.value.name}"
                            is com.frank.cleantvplayer.cloud.CloudResult.Err -> "Backup failed: ${res.message}"
                        }
                        Toast.makeText(this@DvrSchedulerActivity, msg, Toast.LENGTH_LONG).show()
                        renderActiveTab()
                    }
                }
            }
            addSettingButton("Restore Backup from Google Drive (Preview)") {
                com.frank.cleantvplayer.cloud.CloudUiDialogs.showRestoreFromDriveDialog(this) {
                    refreshHeader()
                    renderActiveTab()
                }
            }
            val wifiOnly = com.frank.cleantvplayer.cloud.CloudPreferences.isWifiOnly(this)
            addSettingButton("Wi-Fi-Only Upload: ${if (wifiOnly) "ON" else "OFF"}") {
                com.frank.cleantvplayer.cloud.CloudPreferences.setWifiOnly(this, !wifiOnly)
                com.frank.cleantvplayer.cloud.CloudBackupWorker.schedule(this)
                renderActiveTab()
            }
            val capOpts = listOf(0, 512, 1024, 2048, 4096)
            val curCap = com.frank.cleantvplayer.cloud.CloudPreferences.getBandwidthCapKbps(this)
            addSettingButton("Upload Bandwidth Cap: ${if (curCap == 0) "Unlimited" else "${curCap} KB/s"}") {
                val next = capOpts[(capOpts.indexOf(curCap).coerceAtLeast(0) + 1) % capOpts.size]
                com.frank.cleantvplayer.cloud.CloudPreferences.setBandwidthCapKbps(this, next)
                renderActiveTab()
            }
            val delLocal = com.frank.cleantvplayer.cloud.CloudPreferences.isDeleteLocalAfterVerifiedUpload(this)
            addSettingButton("Delete Local After Verified Upload: ${if (delLocal) "ON" else "OFF (Safe Default)"}") {
                com.frank.cleantvplayer.cloud.CloudPreferences.setDeleteLocalAfterVerifiedUpload(this, !delLocal)
                renderActiveTab()
            }
            val autoBackup = com.frank.cleantvplayer.cloud.CloudPreferences.isAutoBackupEnabled(this)
            val intervalDays = com.frank.cleantvplayer.cloud.CloudPreferences.getAutoBackupIntervalDays(this)
            addSettingButton("Auto-Backup: ${if (autoBackup) "Every $intervalDays day(s) (keep 5)" else "OFF"}") {
                val nextDays = if (!autoBackup) 1 else if (intervalDays >= 7) 0 else intervalDays + 1
                if (nextDays == 0) {
                    com.frank.cleantvplayer.cloud.CloudPreferences.setAutoBackupEnabled(this, false)
                } else {
                    com.frank.cleantvplayer.cloud.CloudPreferences.setAutoBackupEnabled(this, true)
                    com.frank.cleantvplayer.cloud.CloudPreferences.setAutoBackupIntervalDays(this, nextDays)
                }
                com.frank.cleantvplayer.cloud.CloudBackupWorker.schedule(this)
                renderActiveTab()
            }
            addSettingButton("Sign Out of Google Drive") {
                com.frank.cleantvplayer.cloud.CloudTokenStore.clear(
                    this, com.frank.cleantvplayer.cloud.GoogleDriveProvider.providerId
                )
                com.frank.cleantvplayer.cloud.CloudPreferences.clearAccountState(this)
                com.frank.cleantvplayer.cloud.CloudBackupWorker.schedule(this)
                renderActiveTab()
            }
        }
    }

    private fun addSettingButton(label: String, onClick: () -> Unit) {
        val btn = Button(this).apply {
            text = label
            isAllCaps = false
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
            setOnClickListener { onClick() }
        }
        styleFocusableButton(btn, Color.parseColor("#1F2633"), Color.WHITE)
        contentContainer.addView(btn)
    }

    private fun addEmptyState(message: String) {
        val tv = TextView(this).apply {
            text = message
            setTextColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.text_muted))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(32), dp(16), dp(32))
        }
        contentContainer.addView(tv)
    }

    // --- Dialogs: Manual Timer & Series Pass ---

    private fun buildChannelChoices(): List<ChannelChoice> {
        val list = mutableListOf<ChannelChoice>()
        cachedChannels.forEach { ch ->
            list.add(ChannelChoice(ch.name, ch.id, ch.name, ch.streamId, ch.streamUrl))
        }
        cachedImported.forEach { imp ->
            list.add(ChannelChoice("${imp.name} (Imported)", imp.id, imp.name, -1, imp.streamUrl))
        }
        return list
    }

    private fun loadChannelsForPickers() {
        cachedImported = ImportedChannelRepository.getInstance(this).getChannels()
        if (cachedChannels.isEmpty()) {
            lifecycleScope.launch(Dispatchers.IO) {
                val token = AuthRepository(this@DvrSchedulerActivity).getToken()
                if (token.isNotBlank()) {
                    val fetched = try {
                        MediaApiClient.getInstance(this@DvrSchedulerActivity).getLiveChannels(token)
                    } catch (_: Exception) {
                        emptyList()
                    }
                    if (fetched.isNotEmpty()) {
                        GlobalSearchHelper.updateCachedProviderChannels(fetched)
                        withContext(Dispatchers.Main) {
                            cachedChannels = fetched
                        }
                    }
                }
            }
        }
    }

    private fun showManualScheduleDialog(existing: DvrScheduler.ScheduledDvrJob?) {
        val choices = buildChannelChoices()
        if (choices.isEmpty() && existing == null) {
            Toast.makeText(this, "Channels still loading, try again in a moment", Toast.LENGTH_SHORT).show()
            return
        }

        val cal = Calendar.getInstance().apply {
            if (existing != null) {
                timeInMillis = existing.startEpochMs
            } else {
                add(Calendar.MINUTE, 10)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
        }
        var selectedChoice: ChannelChoice? = if (existing != null) {
            choices.firstOrNull {
                (existing.streamId > 0 && it.streamId == existing.streamId) ||
                    it.channelName.equals(existing.channelName, ignoreCase = true)
            } ?: ChannelChoice(existing.channelName ?: "Channel", existing.channelId, existing.channelName ?: "Channel", existing.streamId, existing.streamUrl)
        } else {
            choices.firstOrNull()
        }

        var durationMin = ((existing?.durationMs ?: 3600000L) / 60000L).toInt().coerceIn(15, 240)
        var preMin = ((existing?.prePaddingMs ?: DvrScheduler.getDefaultPrePaddingMs(this)) / 60000L).toInt()
        var postMin = ((existing?.postPaddingMs ?: DvrScheduler.getDefaultPostPaddingMs(this)) / 60000L).toInt()
        var recurrence = existing?.recurrence ?: DvrScheduler.Recurrence.ONCE
        var keepPolicy = existing?.keepPolicy ?: DvrScheduler.KeepPolicy.UNTIL_DELETED
        val selectedDays = (existing?.daysOfWeek ?: emptySet()).toMutableSet()

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }

        val etTitle = EditText(this).apply {
            hint = "Recording Title"
            setText(existing?.title ?: selectedChoice?.channelName ?: "")
        }
        layout.addView(etTitle)

        val btnChannel = Button(this).apply {
            text = "Channel: ${selectedChoice?.label ?: "Select Channel"}"
            isAllCaps = false
        }
        layout.addView(btnChannel)

        val fmt = SimpleDateFormat("EEE MMM d, HH:mm", Locale.getDefault())
        val tvTimeSummary = TextView(this).apply {
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(8), 0, dp(6))
        }
        layout.addView(tvTimeSummary)

        var btnPad: Button? = null
        fun updateSummary() {
            tvTimeSummary.text = "Start: ${fmt.format(Date(cal.timeInMillis))} • Duration: ${durationMin}m (-${preMin}m/+${postMin}m)"
            btnPad?.text = "Pad -${preMin}/+${postMin}"
        }
        updateSummary()

        btnChannel.setOnClickListener {
            if (choices.isEmpty()) return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle("Select Channel")
                .setItems(choices.map { it.label }.toTypedArray()) { _, idx ->
                    selectedChoice = choices[idx]
                    btnChannel.text = "Channel: ${selectedChoice!!.label}"
                    if (etTitle.text.isNullOrBlank()) {
                        etTitle.setText(selectedChoice!!.channelName)
                    }
                }
                .show()
        }

        // Date / Time Picker row (Phone touch + D-pad steppers)
        val timeStepRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(
            "-1h" to { cal.add(Calendar.HOUR_OF_DAY, -1); updateSummary() },
            "+1h" to { cal.add(Calendar.HOUR_OF_DAY, 1); updateSummary() },
            "-15m" to { cal.add(Calendar.MINUTE, -15); updateSummary() },
            "+15m" to { cal.add(Calendar.MINUTE, 15); updateSummary() },
            "Pick" to {
                if (com.frank.cleantvplayer.util.DeviceModeManager.isTv(this)) {
                    showTvDateTimeStepperDialog(cal) { newDurMin ->
                        if (newDurMin != null) durationMin = newDurMin
                        updateSummary()
                    }
                } else {
                    DatePickerDialog(this, { _, y, m, d ->
                        cal.set(Calendar.YEAR, y)
                        cal.set(Calendar.MONTH, m)
                        cal.set(Calendar.DAY_OF_MONTH, d)
                        TimePickerDialog(this, { _, h, min ->
                            cal.set(Calendar.HOUR_OF_DAY, h)
                            cal.set(Calendar.MINUTE, min)
                            updateSummary()
                        }, cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE), true).show()
                    }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
                }
            }
        ).forEach { (lbl, act) ->
            val b = Button(this).apply {
                text = lbl
                textSize = 11f
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { act() }
            }
            timeStepRow.addView(b)
        }
        layout.addView(timeStepRow)

        val durRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnDurMinus = Button(this).apply {
            text = "-15m Dur"
            textSize = 11f
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { durationMin = (durationMin - 15).coerceAtLeast(15); updateSummary() }
        }
        val btnDurPlus = Button(this).apply {
            text = "+15m Dur"
            textSize = 11f
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { durationMin = (durationMin + 15).coerceAtMost(240); updateSummary() }
        }
        btnPad = Button(this).apply {
            text = "Pad -${preMin}/+${postMin}"
            textSize = 11f
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val opts = arrayOf("0m / 0m", "1m / 2m", "2m / 5m", "5m / 10m", "10m / 15m")
                val vals = listOf(0 to 0, 1 to 2, 2 to 5, 5 to 10, 10 to 15)
                AlertDialog.Builder(this@DvrSchedulerActivity)
                    .setTitle("Pre / Post Padding")
                    .setItems(opts) { _, which ->
                        preMin = vals[which].first
                        postMin = vals[which].second
                        updateSummary()
                    }
                    .show()
            }
        }
        durRow.addView(btnDurMinus)
        durRow.addView(btnDurPlus)
        durRow.addView(btnPad)
        layout.addView(durRow)

        val btnRecurrence = Button(this).apply {
            text = "Recurrence: ${recurrence.name}"
            isAllCaps = false
        }
        val dayCheckboxesRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = if (recurrence == DvrScheduler.Recurrence.WEEKLY) View.VISIBLE else View.GONE
        }
        val dayPairs = listOf(
            "M" to Calendar.MONDAY, "T" to Calendar.TUESDAY, "W" to Calendar.WEDNESDAY,
            "T" to Calendar.THURSDAY, "F" to Calendar.FRIDAY, "S" to Calendar.SATURDAY, "S" to Calendar.SUNDAY
        )
        dayPairs.forEach { (lbl, calDay) ->
            val cb = CheckBox(this).apply {
                text = lbl
                textSize = 11f
                isChecked = calDay in selectedDays
                setOnCheckedChangeListener { _, checked ->
                    if (checked) selectedDays.add(calDay) else selectedDays.remove(calDay)
                }
            }
            dayCheckboxesRow.addView(cb)
        }
        btnRecurrence.setOnClickListener {
            val vals = DvrScheduler.Recurrence.values()
            AlertDialog.Builder(this)
                .setTitle("Recurrence")
                .setItems(vals.map { it.name }.toTypedArray()) { _, which ->
                    recurrence = vals[which]
                    btnRecurrence.text = "Recurrence: ${recurrence.name}"
                    dayCheckboxesRow.visibility = if (recurrence == DvrScheduler.Recurrence.WEEKLY) View.VISIBLE else View.GONE
                }
                .show()
        }
        layout.addView(btnRecurrence)
        layout.addView(dayCheckboxesRow)

        val btnKeep = Button(this).apply {
            text = "Keep Policy: ${keepPolicy.name}"
            isAllCaps = false
            setOnClickListener {
                val vals = DvrScheduler.KeepPolicy.values()
                AlertDialog.Builder(this@DvrSchedulerActivity)
                    .setTitle("Keep Policy")
                    .setItems(vals.map { it.name }.toTypedArray()) { _, which ->
                        keepPolicy = vals[which]
                        text = "Keep Policy: ${keepPolicy.name}"
                    }
                    .show()
            }
        }
        layout.addView(btnKeep)

        val scroll = ScrollView(this).apply { addView(layout) }

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "New Manual Recording" else "Edit Scheduled Timer")
            .setView(scroll)
            .setPositiveButton("Save Timer") { _, _ ->
                val ch = selectedChoice ?: return@setPositiveButton
                val titleStr = etTitle.text?.toString()?.trim()?.ifBlank { ch.channelName } ?: ch.channelName
                val startMs = cal.timeInMillis
                val newKey = existing?.recordingKey ?: "$titleStr|${ch.streamId}|$startMs"
                val job = DvrScheduler.ScheduledDvrJob(
                    recordingKey = newKey,
                    title = titleStr,
                    streamUrl = ch.streamUrl,
                    streamId = ch.streamId,
                    isLive = true,
                    startEpochMs = startMs,
                    durationMs = durationMin * 60_000L,
                    channelId = ch.channelId,
                    channelName = ch.channelName,
                    mediaType = "LIVE",
                    prePaddingMs = preMin * 60_000L,
                    postPaddingMs = postMin * 60_000L,
                    recurrence = recurrence,
                    daysOfWeek = if (recurrence == DvrScheduler.Recurrence.WEEKLY) selectedDays.toSet() else emptySet(),
                    keepPolicy = keepPolicy
                )
                val conflictResult = DvrScheduler.findConflictResult(this, job.effectiveStartMs, job.effectiveEndMs, excludeKey = existing?.recordingKey)
                if (conflictResult.isEmpty) {
                    if (existing != null) {
                        DvrScheduler.updateScheduledJob(this, existing.recordingKey, job)
                    } else {
                        DvrScheduler.scheduleJob(this, job)
                    }
                    refreshHeader()
                    renderActiveTab()
                } else {
                    val conflictNames = conflictResult.summary()
                    val builder = AlertDialog.Builder(this)
                        .setTitle("Timer Conflict")
                        .setMessage("Overlaps with: $conflictNames")
                        .setNeutralButton("Trim Padding") { _, _ ->
                            val (ts, te) = DvrScheduler.trimPaddingForConflicts(this, job.effectiveStartMs, job.effectiveEndMs, excludeKey = existing?.recordingKey)
                            val remaining = DvrScheduler.findConflictResult(this, ts, te, excludeKey = existing?.recordingKey)
                            if (!remaining.isEmpty) {
                                Toast.makeText(this, "Core window still overlaps with: ${remaining.summary()}", Toast.LENGTH_LONG).show()
                            } else {
                                val trimmed = job.copy(
                                    prePaddingMs = (job.startEpochMs - ts).coerceAtLeast(0L),
                                    postPaddingMs = (te - (job.startEpochMs + job.durationMs)).coerceAtLeast(0L)
                                )
                                if (existing != null) {
                                    DvrScheduler.updateScheduledJob(this, existing.recordingKey, trimmed)
                                } else {
                                    DvrScheduler.scheduleJob(this, trimmed)
                                }
                                refreshHeader()
                                renderActiveTab()
                            }
                        }
                        .setNegativeButton("Keep Existing", null)
                    if (DvrScheduler.canReplaceExisting(conflictResult)) {
                        builder.setPositiveButton("Replace Existing") { _, _ ->
                            conflictResult.conflictingJobs.forEach { DvrScheduler.cancelScheduledJob(this, it.recordingKey) }
                            if (existing != null) {
                                DvrScheduler.updateScheduledJob(this, existing.recordingKey, job)
                            } else {
                                DvrScheduler.scheduleJob(this, job)
                            }
                            refreshHeader()
                            renderActiveTab()
                        }
                    }
                    builder.show()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showSeriesPassDialog(existing: DvrScheduler.SeriesPassRule?) {
        val choices = buildChannelChoices()
        var selectedChannelId = existing?.channelId
        var selectedChannelName = existing?.channelName
        var selectedStreamId = existing?.streamId
        var selectedStreamUrl = existing?.streamUrl
        var preMin = ((existing?.prePaddingMs ?: DvrScheduler.getDefaultPrePaddingMs(this)) / 60000L).toInt()
        var postMin = ((existing?.postPaddingMs ?: DvrScheduler.getDefaultPostPaddingMs(this)) / 60000L).toInt()
        var keepPolicy = existing?.keepPolicy ?: DvrScheduler.KeepPolicy.KEEP_LAST_N
        var keepCount = existing?.keepCount ?: 5

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }

        val etQuery = EditText(this).apply {
            hint = "Show Title or Keyword"
            setText(existing?.queryTitle ?: "")
        }
        layout.addView(etQuery)

        val btnChannel = Button(this).apply {
            text = "Channel: ${selectedChannelName ?: "Any Channel"}"
            isAllCaps = false
            setOnClickListener {
                val labels = listOf("Any Channel") + choices.map { it.label }
                AlertDialog.Builder(this@DvrSchedulerActivity)
                    .setTitle("Channel Filter")
                    .setItems(labels.toTypedArray()) { _, idx ->
                        if (idx == 0) {
                            selectedChannelId = null
                            selectedChannelName = null
                            selectedStreamId = null
                            selectedStreamUrl = null
                        } else {
                            val ch = choices[idx - 1]
                            selectedChannelId = ch.channelId
                            selectedChannelName = ch.channelName
                            selectedStreamId = ch.streamId
                            selectedStreamUrl = ch.streamUrl
                        }
                        text = "Channel: ${selectedChannelName ?: "Any Channel"}"
                    }
                    .show()
            }
        }
        layout.addView(btnChannel)

        val btnPad = Button(this).apply {
            text = "Padding: -${preMin}m / +${postMin}m"
            isAllCaps = false
            setOnClickListener {
                val opts = arrayOf("0m / 0m", "1m / 2m", "2m / 5m", "5m / 10m", "10m / 15m")
                val vals = listOf(0 to 0, 1 to 2, 2 to 5, 5 to 10, 10 to 15)
                AlertDialog.Builder(this@DvrSchedulerActivity)
                    .setTitle("Pre / Post Padding")
                    .setItems(opts) { _, which ->
                        preMin = vals[which].first
                        postMin = vals[which].second
                        text = "Padding: -${preMin}m / +${postMin}m"
                    }
                    .show()
            }
        }
        layout.addView(btnPad)

        val etKeepCount = EditText(this).apply {
            hint = "Keep Last N Episodes"
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(keepCount.toString())
            visibility = if (keepPolicy == DvrScheduler.KeepPolicy.KEEP_LAST_N) View.VISIBLE else View.GONE
        }

        val btnKeep = Button(this).apply {
            text = "Keep Policy: ${keepPolicy.name}"
            isAllCaps = false
            setOnClickListener {
                val vals = DvrScheduler.KeepPolicy.values()
                AlertDialog.Builder(this@DvrSchedulerActivity)
                    .setTitle("Keep Policy")
                    .setItems(vals.map { it.name }.toTypedArray()) { _, which ->
                        keepPolicy = vals[which]
                        text = "Keep Policy: ${keepPolicy.name}"
                        etKeepCount.visibility = if (keepPolicy == DvrScheduler.KeepPolicy.KEEP_LAST_N) View.VISIBLE else View.GONE
                    }
                    .show()
            }
        }
        layout.addView(btnKeep)
        layout.addView(etKeepCount)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "New Series Pass" else "Edit Series Pass")
            .setView(layout)
            .setPositiveButton("Save Pass") { _, _ ->
                val query = etQuery.text?.toString()?.trim().orEmpty()
                if (query.isBlank()) {
                    Toast.makeText(this, "Enter a show title or keyword", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val parsedCount = etKeepCount.text?.toString()?.toIntOrNull()?.coerceIn(1, 50) ?: 5
                val priority = existing?.priority ?: (DvrScheduler.getSeriesRules(this).size + 1)
                val rule = DvrScheduler.SeriesPassRule(
                    ruleId = existing?.ruleId ?: java.util.UUID.randomUUID().toString(),
                    queryTitle = query,
                    channelId = selectedChannelId,
                    channelName = selectedChannelName,
                    streamId = selectedStreamId,
                    streamUrl = selectedStreamUrl,
                    prePaddingMs = preMin * 60_000L,
                    postPaddingMs = postMin * 60_000L,
                    priority = priority,
                    keepPolicy = keepPolicy,
                    keepCount = parsedCount,
                    enabled = existing?.enabled ?: true
                )
                DvrScheduler.saveSeriesRule(this, rule)
                if (cachedChannels.isNotEmpty()) {
                    DvrScheduler.syncSeriesRulesWithEpg(this, cachedChannels)
                }
                refreshHeader()
                renderActiveTab()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showTvDateTimeStepperDialog(
        cal: Calendar,
        onApplied: (durationMin: Int?) -> Unit
    ) {
        val working = (cal.clone() as Calendar).apply {
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayCal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        var selectedDurationPreset: Int? = null
        val dateFormat = SimpleDateFormat("EEE, MMM d", Locale.US)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(14))
        }

        val tvPreview = TextView(this).apply {
            textSize = 18f
            setTextColor(ContextCompat.getColor(this@DvrSchedulerActivity, R.color.accent_gold))
            setPadding(0, 0, 0, dp(12))
        }
        container.addView(tvPreview)

        fun refreshPreview() {
            val dateLabel = dateFormat.format(working.time)
            val hh = working.get(Calendar.HOUR_OF_DAY)
            val mm = working.get(Calendar.MINUTE)
            val durLabel = selectedDurationPreset?.let { " • Duration: ${it}m" } ?: ""
            tvPreview.text = String.format(Locale.US, "%s  %02d:%02d%s", dateLabel, hh, mm, durLabel)
        }

        fun addStepperRow(label: String, onMinus: () -> Unit, onPlus: () -> Unit): Pair<Button, Button> {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val tvLbl = TextView(this).apply {
                text = label
                textSize = 15f
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val btnMinus = Button(this).apply {
                id = View.generateViewId()
                text = " - "
                isFocusable = true
                setOnClickListener { onMinus(); refreshPreview() }
            }
            val btnPlus = Button(this).apply {
                id = View.generateViewId()
                text = " + "
                isFocusable = true
                setOnClickListener { onPlus(); refreshPreview() }
            }
            styleFocusableButton(btnMinus, Color.parseColor("#1F2633"), Color.WHITE)
            styleFocusableButton(btnPlus, Color.parseColor("#1F2633"), Color.WHITE)
            btnMinus.nextFocusRightId = btnPlus.id
            btnPlus.nextFocusLeftId = btnMinus.id
            row.addView(tvLbl)
            row.addView(btnMinus)
            row.addView(btnPlus)
            container.addView(row)
            return btnMinus to btnPlus
        }

        addStepperRow("Date (Today .. +14d)", onMinus = {
            val testCal = (working.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
            if (!testCal.before(todayCal)) working.add(Calendar.DAY_OF_YEAR, -1)
        }, onPlus = {
            val maxCal = (todayCal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 14) }
            if (working.before(maxCal)) working.add(Calendar.DAY_OF_YEAR, 1)
        })

        addStepperRow("Hour", onMinus = {
            working.add(Calendar.HOUR_OF_DAY, -1)
        }, onPlus = {
            working.add(Calendar.HOUR_OF_DAY, 1)
        })

        addStepperRow("Minute (5m steps)", onMinus = {
            working.add(Calendar.MINUTE, -5)
        }, onPlus = {
            working.add(Calendar.MINUTE, 5)
        })

        val presetTitle = TextView(this).apply {
            text = "Duration Preset"
            textSize = 14f
            setTextColor(Color.parseColor("#B0BEC5"))
            setPadding(0, dp(10), 0, dp(4))
        }
        container.addView(presetTitle)

        val presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val presets = listOf("30m" to 30, "1h" to 60, "2h" to 120, "3h" to 180)
        val presetButtons = mutableListOf<Button>()
        presets.forEach { (lbl, mins) ->
            val btn = Button(this).apply {
                id = View.generateViewId()
                text = lbl
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(6)
                }
                setOnClickListener {
                    selectedDurationPreset = mins
                    refreshPreview()
                }
            }
            styleFocusableButton(btn, Color.parseColor("#1F2633"), Color.WHITE)
            presetButtons.add(btn)
            presetRow.addView(btn)
        }
        for (i in presetButtons.indices) {
            if (i > 0) presetButtons[i].nextFocusLeftId = presetButtons[i - 1].id
            if (i < presetButtons.lastIndex) presetButtons[i].nextFocusRightId = presetButtons[i + 1].id
        }
        container.addView(presetRow)

        refreshPreview()
        AlertDialog.Builder(this)
            .setTitle("Select Date, Time & Duration")
            .setView(container)
            .setPositiveButton("Apply") { _, _ ->
                cal.timeInMillis = working.timeInMillis
                onApplied(selectedDurationPreset)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun formatDuration(totalSeconds: Long): String {
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }
}
