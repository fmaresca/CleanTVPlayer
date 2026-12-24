package com.frank.cleantvplayer.ui.search

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.AttributeSet
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatImageButton
import androidx.core.content.ContextCompat
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.SearchHistoryRepository

/**
 * Reusable D-pad-native Voice + Text search bar with scope toggle (This category / Everything),
 * live result counter, quick-filter chips, per-scope recent searches, and empty-state actions.
 */
class CategorySearchBarView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    enum class SearchScope(val label: String) {
        THIS_CATEGORY("This category"),
        EVERYTHING("Everything")
    }

    val etQuery: EditText
    val btnVoice: AppCompatImageButton
    val btnClear: Button
    val btnScopeToggle: Button
    val tvStatus: TextView
    private val quickChipsScroll: HorizontalScrollView
    private val quickChipsContainer: LinearLayout
    private val recentChipsScroll: HorizontalScrollView
    private val recentChipsContainer: LinearLayout
    private val emptyStateContainer: LinearLayout
    private val tvEmptyMessage: TextView
    private val btnEmptyClear: Button
    private val btnEmptyEverything: Button

    private val handler = Handler(Looper.getMainLooper())
    private var pendingDebounce: Runnable? = null
    private var suppressWatcher = false

    private var categoryLabel: String = "Category"
    private var historyScopeKey: String = "default"
    private var currentScope: SearchScope = SearchScope.THIS_CATEGORY
    private var allowEverythingScope: Boolean = true
    private var activeQuickChip: String? = null
    private var quickChips: List<String> = emptyList()

    var onQueryChanged: ((query: String, scope: SearchScope, isSubmit: Boolean) -> Unit)? = null
    var onVoiceRequested: ((prompt: String) -> Unit)? = null
    var onBackCleared: (() -> Unit)? = null

    init {
        orientation = VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
        setBackgroundColor(ContextCompat.getColor(context, R.color.primary_dark))

        // Row 1: Search input + Voice + Clear + Scope Toggle
        val barRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        etQuery = EditText(context).apply {
            hint = "🔍 Search..."
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#9AA4B2"))
            textSize = 15f
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(ContextCompat.getColor(context, R.color.card_background))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
            isFocusable = true
            isFocusableInTouchMode = true
        }
        etQuery.setOnFocusChangeListener { v, hasFocus ->
            (v.background as? GradientDrawable)?.setStroke(
                dp(if (hasFocus) 3 else 1),
                if (hasFocus) ContextCompat.getColor(context, R.color.accent_gold) else Color.parseColor("#33FFFFFF")
            )
        }
        barRow.addView(etQuery)

        btnVoice = AppCompatImageButton(context).apply {
            setImageResource(R.drawable.ic_mic_voice)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            val pad = dp(10)
            setPadding(pad, pad, pad, pad)
            contentDescription = "Voice Search"
            isFocusable = true
            isFocusableInTouchMode = false
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#253042"))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#44FFFFFF"))
            }
            layoutParams = LayoutParams(dp(44), dp(44), 0f).apply {
                marginStart = dp(6)
            }
            setOnFocusChangeListener { v, hasFocus ->
                (v.background as? GradientDrawable)?.setStroke(
                    dp(if (hasFocus) 3 else 1),
                    if (hasFocus) ContextCompat.getColor(context, R.color.accent_gold) else Color.parseColor("#44FFFFFF")
                )
                v.scaleX = if (hasFocus) 1.08f else 1.0f
                v.scaleY = if (hasFocus) 1.08f else 1.0f
            }
            setOnClickListener {
                onVoiceRequested?.invoke("Search $categoryLabel...")
            }
        }
        barRow.addView(btnVoice)

        btnClear = makeActionButton("✕ Clear", "#3A2525", Color.WHITE).apply {
            visibility = View.GONE
            (layoutParams as LayoutParams).apply {
                weight = 0f
                marginStart = dp(6)
            }
            setOnClickListener { clearQueryAndNotify() }
        }
        barRow.addView(btnClear)

        btnScopeToggle = makeActionButton("This category", "#1E293B", Color.parseColor("#FFD54F")).apply {
            (layoutParams as LayoutParams).apply {
                weight = 0f
                marginStart = dp(6)
            }
            setOnClickListener { toggleScope() }
        }
        barRow.addView(btnScopeToggle)

        addView(barRow)

        // Row 2: Active scope & result counter
        tvStatus = TextView(context).apply {
            setTextColor(Color.parseColor("#B8C2CC"))
            textSize = 12f
            setPadding(dp(4), dp(4), dp(4), dp(2))
            visibility = View.GONE
        }
        addView(tvStatus)

        // Row 3: Quick-filter chips (e.g., New York, Los Angeles, News, Sports)
        quickChipsContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        quickChipsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            setPadding(0, dp(4), 0, dp(2))
            addView(quickChipsContainer)
        }
        addView(quickChipsScroll)

        // Row 4: Recent searches per scope
        recentChipsContainer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        recentChipsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            setPadding(0, dp(4), 0, dp(2))
            addView(recentChipsContainer)
        }
        addView(recentChipsScroll)

        // Row 5: Empty state with Clear search + Search everything
        emptyStateContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
            setPadding(dp(12), dp(12), dp(12), dp(8))
        }
        tvEmptyMessage = TextView(context).apply {
            setTextColor(Color.parseColor("#E0E6ED"))
            textSize = 14f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(8))
        }
        emptyStateContainer.addView(tvEmptyMessage)

        val emptyBtnRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        btnEmptyClear = makeActionButton("Clear search", "#374151", Color.WHITE).apply {
            setOnClickListener {
                clearQueryAndNotify()
                etQuery.requestFocus()
            }
        }
        btnEmptyEverything = makeActionButton("Search everything", "#FFD54F", Color.BLACK).apply {
            (layoutParams as MarginLayoutParams).marginStart = dp(10)
            setOnClickListener {
                setScope(SearchScope.EVERYTHING)
                notifyQuery(isSubmit = true)
            }
        }
        emptyBtnRow.addView(btnEmptyClear)
        emptyBtnRow.addView(btnEmptyEverything)
        emptyStateContainer.addView(emptyBtnRow)
        addView(emptyStateContainer)

        wireTextAndKeys()
    }

    fun configure(
        categoryLabel: String,
        historyScopeKey: String,
        hintText: String = "🔍 Search $categoryLabel...",
        allowEverythingScope: Boolean = true,
        quickChips: List<String> = emptyList()
    ) {
        this.categoryLabel = categoryLabel
        this.historyScopeKey = historyScopeKey
        this.allowEverythingScope = allowEverythingScope
        this.quickChips = quickChips
        etQuery.hint = hintText
        btnScopeToggle.visibility = if (allowEverythingScope) View.VISIBLE else View.GONE
        btnEmptyEverything.visibility = if (allowEverythingScope) View.VISIBLE else View.GONE
        updateScopeButtonLabel()
        renderQuickChips()
        renderRecentChips()
    }

    fun setQuickChips(chips: List<String>) {
        this.quickChips = chips
        renderQuickChips()
    }

    fun getQuery(): String = etQuery.text?.toString()?.trim().orEmpty()

    fun getScope(): SearchScope = currentScope

    fun isSearchActive(): Boolean = getQuery().isNotEmpty() || currentScope == SearchScope.EVERYTHING

    fun setQueryText(query: String, triggerSearch: Boolean = true, isSubmit: Boolean = false) {
        pendingDebounce?.let { handler.removeCallbacks(it) }
        suppressWatcher = true
        etQuery.setText(query)
        etQuery.setSelection(query.length)
        suppressWatcher = false
        btnClear.visibility = if (query.isNotBlank()) View.VISIBLE else View.GONE
        renderRecentChips()
        if (triggerSearch) {
            if (isSubmit && query.isNotBlank()) {
                SearchHistoryRepository.getInstance(context).addSearch(query, historyScopeKey)
                renderRecentChips()
            }
            onQueryChanged?.invoke(query.trim(), currentScope, isSubmit)
        }
    }

    fun setScope(scope: SearchScope) {
        if (!allowEverythingScope && scope == SearchScope.EVERYTHING) return
        currentScope = scope
        updateScopeButtonLabel()
    }

    fun updateResultStatus(resultCount: Int, noun: String = "results") {
        val q = getQuery()
        val scopeName = if (currentScope == SearchScope.EVERYTHING) "Everything" else categoryLabel
        if (q.isBlank() && currentScope == SearchScope.THIS_CATEGORY) {
            tvStatus.visibility = View.GONE
            emptyStateContainer.visibility = View.GONE
            return
        }
        tvStatus.visibility = View.VISIBLE
        tvStatus.text = if (q.isNotBlank()) {
            "$resultCount $noun in $scopeName matching \"$q\""
        } else {
            "Showing $scopeName ($resultCount $noun)"
        }
        if (q.isNotBlank() && resultCount == 0) {
            emptyStateContainer.visibility = View.VISIBLE
            tvEmptyMessage.text = "No $noun in $scopeName for \"$q\""
            btnEmptyEverything.visibility =
                if (allowEverythingScope && currentScope == SearchScope.THIS_CATEGORY) View.VISIBLE else View.GONE
        } else {
            emptyStateContainer.visibility = View.GONE
        }
    }

    fun clearQueryAndNotify() {
        activeQuickChip = null
        currentScope = SearchScope.THIS_CATEGORY
        updateScopeButtonLabel()
        renderQuickChips()
        setQueryText("", triggerSearch = true, isSubmit = false)
        tvStatus.visibility = View.GONE
        emptyStateContainer.visibility = View.GONE
    }

    fun focusSearchInput() {
        etQuery.requestFocus()
    }

    fun handleBackPress(): Boolean {
        if (isSearchActive()) {
            clearQueryAndNotify()
            onBackCleared?.invoke()
            return true
        }
        return false
    }

    private fun toggleScope() {
        currentScope = if (currentScope == SearchScope.THIS_CATEGORY) {
            SearchScope.EVERYTHING
        } else {
            SearchScope.THIS_CATEGORY
        }
        updateScopeButtonLabel()
        notifyQuery(isSubmit = false)
    }

    private fun updateScopeButtonLabel() {
        btnScopeToggle.text = if (currentScope == SearchScope.EVERYTHING) {
            "Scope: Everything"
        } else {
            "Scope: $categoryLabel"
        }
    }

    private fun wireTextAndKeys() {
        etQuery.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (suppressWatcher) return
                val q = s?.toString()?.trim().orEmpty()
                btnClear.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
                if (activeQuickChip != null && !q.equals(activeQuickChip, ignoreCase = true)) {
                    activeQuickChip = null
                    renderQuickChips()
                }
                renderRecentChips()
                pendingDebounce?.let { handler.removeCallbacks(it) }
                val runnable = Runnable {
                    onQueryChanged?.invoke(q, currentScope, false)
                }
                pendingDebounce = runnable
                handler.postDelayed(runnable, 180L)
            }
        })

        etQuery.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                notifyQuery(isSubmit = true)
                true
            } else {
                false
            }
        }
    }

    private fun notifyQuery(isSubmit: Boolean) {
        pendingDebounce?.let { handler.removeCallbacks(it) }
        val q = getQuery()
        if (isSubmit && q.isNotBlank()) {
            SearchHistoryRepository.getInstance(context).addSearch(q, historyScopeKey)
            renderRecentChips()
        }
        onQueryChanged?.invoke(q, currentScope, isSubmit)
    }

    private fun renderQuickChips() {
        quickChipsContainer.removeAllViews()
        if (quickChips.isEmpty()) {
            quickChipsScroll.visibility = View.GONE
            return
        }
        quickChipsScroll.visibility = View.VISIBLE
        quickChips.forEach { chip ->
            val selected = chip.equals(activeQuickChip, ignoreCase = true)
            val btn = makeChipButton(
                label = chip,
                bgHex = if (selected) "#FFD54F" else "#1E293B",
                textColor = if (selected) Color.BLACK else Color.WHITE
            ).apply {
                setOnClickListener {
                    if (selected) {
                        activeQuickChip = null
                        setQueryText("", triggerSearch = true, isSubmit = false)
                    } else {
                        activeQuickChip = chip
                        setQueryText(chip, triggerSearch = true, isSubmit = true)
                    }
                    renderQuickChips()
                }
            }
            quickChipsContainer.addView(btn)
        }
    }

    private fun renderRecentChips() {
        recentChipsContainer.removeAllViews()
        if (getQuery().isNotEmpty()) {
            recentChipsScroll.visibility = View.GONE
            return
        }
        val recents = SearchHistoryRepository.getInstance(context).getRecentSearches(historyScopeKey)
        if (recents.isEmpty()) {
            recentChipsScroll.visibility = View.GONE
            return
        }
        recentChipsScroll.visibility = View.VISIBLE
        val label = TextView(context).apply {
            text = "Recent:"
            setTextColor(Color.parseColor("#9AA4B2"))
            textSize = 12f
            setPadding(0, 0, dp(6), 0)
        }
        recentChipsContainer.addView(label)

        recents.forEach { term ->
            val btn = makeChipButton(term, "#253042", Color.parseColor("#E0E6ED")).apply {
                setOnClickListener {
                    setQueryText(term, triggerSearch = true, isSubmit = true)
                }
            }
            recentChipsContainer.addView(btn)
        }

        val clearBtn = makeChipButton("Clear history", "#3A2525", Color.parseColor("#FFCDD2")).apply {
            setOnClickListener {
                SearchHistoryRepository.getInstance(context).clearAll(historyScopeKey)
                renderRecentChips()
            }
        }
        recentChipsContainer.addView(clearBtn)
    }

    private fun makeActionButton(label: String, bgHex: String, textColor: Int): Button {
        return Button(context).apply {
            text = label
            textSize = 12f
            isAllCaps = false
            setTextColor(textColor)
            setTypeface(null, Typeface.BOLD)
            minHeight = dp(38)
            minWidth = 0
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = dp(8).toFloat()
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            isFocusable = true
            isFocusableInTouchMode = false
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            setOnFocusChangeListener { v, hasFocus ->
                (v.background as? GradientDrawable)?.setStroke(
                    dp(if (hasFocus) 3 else 1),
                    if (hasFocus) ContextCompat.getColor(context, R.color.accent_gold) else Color.parseColor("#33FFFFFF")
                )
                v.scaleX = if (hasFocus) 1.06f else 1.0f
                v.scaleY = if (hasFocus) 1.06f else 1.0f
            }
        }
    }

    private fun makeChipButton(label: String, bgHex: String, textColor: Int): Button {
        return makeActionButton(label, bgHex, textColor).apply {
            textSize = 11f
            minHeight = dp(32)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            (layoutParams as MarginLayoutParams).marginEnd = dp(6)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
