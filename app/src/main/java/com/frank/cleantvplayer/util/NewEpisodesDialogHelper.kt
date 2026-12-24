package com.frank.cleantvplayer.util

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.ui.phone.PhoneMediaAdapter

/**
 * Shared New Episodes feed dialog for both TV and Phone modes.
 * Backed by the /4/home/ "Latest TV Episodes" row data.
 */
object NewEpisodesDialogHelper {

    fun isRecentEpisodesHeader(header: String?): Boolean {
        val key = header?.trim()?.lowercase() ?: return false
        return key == "latest tv episodes" ||
            key == "recent episodes" ||
            key.contains("latest tv episodes") ||
            key.contains("recent episodes") ||
            key.contains("new episode") ||
            key.contains("latest episode") ||
            key.contains("recent tv")
    }

    fun show(
        context: Context,
        items: List<MediaItem>,
        onOpenSeries: (MediaItem) -> Unit
    ) {
        val resolvedItems = if (items.isNotEmpty()) {
            items
        } else {
            emptyList()
        }
        val density = context.resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }

        val navyBg = ContextCompat.getColor(context, R.color.primary_dark)
        val cardBg = ContextCompat.getColor(context, R.color.card_background)
        val goldColor = ContextCompat.getColor(context, R.color.accent_gold)
        val whiteColor = ContextCompat.getColor(context, R.color.text_white)
        val grayColor = Color.parseColor("#B0B0B0")
        val badgeBlue = Color.parseColor("#1976D2")
        val userAgent = ProviderConfig.load(context).userAgent

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(navyBg)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }

        val searchBox = EditText(context).apply {
            hint = "Search series..."
            setHintTextColor(grayColor)
            setTextColor(whiteColor)
            setBackgroundColor(cardBg)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            isSingleLine = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(10)
            }
        }
        root.addView(searchBox)

        val scrollView = ScrollView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(440)
            )
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        scrollView.addView(listContainer)
        root.addView(scrollView)

        val dialog = AlertDialog.Builder(context)
            .setTitle("New Episodes")
            .setView(root)
            .setNegativeButton("Close", null)
            .create()

        fun populateRows(query: String) {
            listContainer.removeAllViews()
            val trimmed = query.trim()
            val filtered = if (trimmed.isEmpty()) {
                items
            } else {
                items.filter { it.title.contains(trimmed, ignoreCase = true) }
            }

            if (filtered.isEmpty()) {
                val emptyText = TextView(context).apply {
                    text = if (items.isEmpty()) "No new episodes available." else "No matching episodes."
                    textSize = 15f
                    setTextColor(grayColor)
                    gravity = Gravity.CENTER
                    setPadding(dp(16), dp(48), dp(16), dp(48))
                }
                listContainer.addView(emptyText)
                return
            }

            filtered.forEach { item ->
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
                val imageUrl = item.posterUrl ?: item.backdropUrl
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
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }

                val tvTitle = TextView(context).apply {
                    text = item.title
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(whiteColor)
                    maxLines = 2
                }
                textCol.addView(tvTitle)

                val metaRow = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(4), 0, 0)
                }

                if (item.episodeNumber != null) {
                    val sNum = item.seasonNumber ?: 1
                    val tvEp = TextView(context).apply {
                        text = "S${sNum}E${item.episodeNumber}"
                        textSize = 11f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(whiteColor)
                        setBackgroundColor(badgeBlue)
                        setPadding(dp(6), dp(2), dp(6), dp(2))
                    }
                    metaRow.addView(tvEp)
                }

                val recency = PhoneMediaAdapter.formatRecency(item.publishedAt)
                if (recency != null) {
                    val tvTime = TextView(context).apply {
                        text = recency.uppercase()
                        textSize = 11f
                        setTextColor(goldColor)
                        setPadding(dp(8), 0, 0, 0)
                    }
                    metaRow.addView(tvTime)
                }

                if (metaRow.childCount > 0) {
                    textCol.addView(metaRow)
                }

                row.addView(textCol)
                row.setOnClickListener {
                    dialog.dismiss()
                    onOpenSeries(item)
                }
                listContainer.addView(row)
            }
        }

        searchBox.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                populateRows(s?.toString() ?: "")
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        populateRows("")
        dialog.show()
    }
}
