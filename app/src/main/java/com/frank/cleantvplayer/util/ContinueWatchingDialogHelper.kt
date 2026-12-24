package com.frank.cleantvplayer.util

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.ProviderConfig
import java.util.Calendar

/**
 * Shared full Continue Watching screen/dialog for both TV and Phone modes.
 * Driven by local PlaybackPositionRepository with optional background reconciliation
 * via MediaApiClient.getHistoryPosition when an auth token is present.
 */
object ContinueWatchingDialogHelper {

    enum class TimeFilter(val label: String, val monthsBack: Int?) {
        THREE_MONTHS("3 Months", 3),
        SIX_MONTHS("6 Months", 6),
        TWELVE_MONTHS("12 Months", 12),
        ALL_TIME("Beginning of time", null)
    }

    fun computeSinceMs(filter: TimeFilter, nowMs: Long = System.currentTimeMillis()): Long? {
        val months = filter.monthsBack ?: return null
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            add(Calendar.MONTH, -months)
        }
        return cal.timeInMillis
    }

    fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hrs = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hrs > 0) {
            String.format("%d:%02d:%02d", hrs, mins, secs)
        } else {
            String.format("%02d:%02d", mins, secs)
        }
    }

    fun show(
        context: Context,
        onResume: (PlaybackPosition) -> Unit,
        onChanged: () -> Unit
    ) {
        val repo = PlaybackPositionRepository.getInstance(context)
        val density = context.resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }

        val navyBg = ContextCompat.getColor(context, R.color.primary_dark)
        val cardBg = ContextCompat.getColor(context, R.color.card_background)
        val goldColor = ContextCompat.getColor(context, R.color.accent_gold)
        val whiteColor = ContextCompat.getColor(context, R.color.text_white)
        val grayColor = Color.parseColor("#B0B0B0")
        val redColor = Color.parseColor("#C62828")
        val userAgent = ProviderConfig.load(context).userAgent

        var activeFilter = TimeFilter.THREE_MONTHS

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(navyBg)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }

        // Top bar: Time filter spinner (left) + red Delete all button (right)
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }

        val filterOptions = TimeFilter.values()
        val spinnerAdapter = ArrayAdapter(
            context,
            android.R.layout.simple_spinner_item,
            filterOptions.map { it.label }
        ).apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }

        val filterSpinner = Spinner(context).apply {
            adapter = spinnerAdapter
            setSelection(0, false)
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }

        val btnDeleteAll = Button(context).apply {
            text = "Delete All"
            textSize = 12f
            setTextColor(whiteColor)
            setBackgroundColor(redColor)
            minHeight = 0
            minWidth = 0
            isFocusable = true
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }

        topBar.addView(filterSpinner)
        topBar.addView(btnDeleteAll)
        root.addView(topBar)

        val scrollView = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(420)
            )
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scrollView.addView(listContainer)
        root.addView(scrollView)

        val dialog = AlertDialog.Builder(context)
            .setTitle("Continue Watching")
            .setView(root)
            .setNegativeButton("Close", null)
            .create()

        fun populateRows() {
            listContainer.removeAllViews()
            val sinceMs = computeSinceMs(activeFilter)
            val entries = repo.getContinueWatching(sinceMs)

            if (entries.isEmpty()) {
                val emptyText = TextView(context).apply {
                    text = "Nothing in progress yet."
                    textSize = 15f
                    setTextColor(grayColor)
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(48), dp(16), dp(48))
                }
                listContainer.addView(emptyText)
                return
            }

            entries.forEach { entry ->
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundColor(cardBg)
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = dp(8)
                    }
                    isFocusable = true
                    isClickable = true
                }

                val poster = ImageView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(70)).apply {
                        marginEnd = dp(12)
                    }
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(navyBg)
                }
                val imageUrl = entry.posterUrl
                if (!imageUrl.isNullOrBlank()) {
                    val model: Any = if (imageUrl.startsWith("http://", true) || imageUrl.startsWith("https://", true)) {
                        GlideUrl(imageUrl, LazyHeaders.Builder().addHeader("User-Agent", userAgent).build())
                    } else {
                        imageUrl
                    }
                    Glide.with(context)
                        .load(model)
                        .override(240, 360)
                        .placeholder(R.color.primary_dark)
                        .error(R.color.primary_dark)
                        .into(poster)
                }
                row.addView(poster)

                val textCol = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(8)
                    }
                }

                val tvTitle = TextView(context).apply {
                    text = entry.title.ifBlank { "Resume" }
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(whiteColor)
                    maxLines = 2
                }
                textCol.addView(tvTitle)

                val posStr = formatDuration(entry.positionMs)
                val infoStr = if (entry.durationMs > 0) {
                    val pct = ((entry.positionMs * 100) / entry.durationMs).toInt().coerceIn(1, 99)
                    "$pct% • $posStr / ${formatDuration(entry.durationMs)}"
                } else {
                    "Paused at $posStr"
                }
                val tvInfo = TextView(context).apply {
                    text = infoStr
                    textSize = 12f
                    setTextColor(goldColor)
                    setPadding(0, dp(2), 0, dp(4))
                }
                textCol.addView(tvInfo)

                if (entry.durationMs > 0) {
                    val pb = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                        max = 100
                        progress = ((entry.positionMs * 100) / entry.durationMs).toInt().coerceIn(1, 99)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            dp(4)
                        )
                    }
                    textCol.addView(pb)
                }

                row.addView(textCol)

                fun removeEntry() {
                    repo.clearPosition(entry.id)
                    onChanged()
                    populateRows()
                }

                val btnRemove = Button(context).apply {
                    text = "Remove"
                    textSize = 12f
                    setTextColor(navyBg)
                    setBackgroundColor(goldColor)
                    minHeight = 0
                    minWidth = 0
                    isFocusable = true
                    setPadding(dp(10), dp(6), dp(10), dp(6))
                    setOnClickListener { removeEntry() }
                }
                row.addView(btnRemove)

                row.setOnClickListener {
                    dialog.dismiss()
                    onResume(entry)
                }

                row.setOnLongClickListener {
                    AlertDialog.Builder(context)
                        .setTitle(entry.title.ifBlank { "Continue Watching" })
                        .setItems(arrayOf("Resume", "Remove from Continue Watching")) { _, which ->
                            when (which) {
                                0 -> {
                                    dialog.dismiss()
                                    onResume(entry)
                                }
                                1 -> removeEntry()
                            }
                        }
                        .show()
                    true
                }

                listContainer.addView(row)
            }
        }

        filterSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                (view as? TextView)?.setTextColor(whiteColor)
                val selected = filterOptions.getOrElse(position) { TimeFilter.THREE_MONTHS }
                if (selected != activeFilter) {
                    activeFilter = selected
                    populateRows()
                }
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        btnDeleteAll.setOnClickListener {
            AlertDialog.Builder(context)
                .setTitle("Delete All Continue Watching")
                .setMessage("Delete all Continue Watching entries? This cannot be undone.")
                .setPositiveButton("Delete") { _, _ ->
                    repo.clearAllPositions()
                    onChanged()
                    populateRows()
                    Toast.makeText(context, "Continue Watching cleared", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        populateRows()
        dialog.show()

        // Optional background reconciliation with server-side history (b)(ii)
        val token = AuthRepository(context).getToken()
        if (token.isNotBlank()) {
            val mainHandler = Handler(Looper.getMainLooper())
            val localEntries = repo.getContinueWatching(sinceMs = null)
            if (localEntries.isNotEmpty()) {
                Thread {
                    val api = MediaApiClient.getInstance(context)
                    var updatedAny = false
                    for (entry in localEntries) {
                        if (!dialog.isShowing) break
                        if (entry.streamId <= 0) continue
                        val typeInt = if (entry.type.equals("SERIES", ignoreCase = true) ||
                            entry.type.equals("EPISODE", ignoreCase = true)
                        ) 2 else 1
                        val serverPos = api.getHistoryPosition(token, typeInt, entry.streamId, 0)
                        if (serverPos != null && serverPos > 0L) {
                            if (repo.reconcileServerPosition(entry.id, serverPos)) {
                                updatedAny = true
                            }
                        }
                    }
                    if (updatedAny) {
                        mainHandler.post {
                            if (dialog.isShowing) {
                                populateRows()
                                onChanged()
                            }
                        }
                    }
                }.start()
            }
        }
    }
}
