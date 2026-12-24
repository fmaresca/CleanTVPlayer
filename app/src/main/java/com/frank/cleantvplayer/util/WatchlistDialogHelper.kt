package com.frank.cleantvplayer.util

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.LazyHeaders
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.data.WatchLaterRepository

/**
 * Shared Watchlist dialog for both Phone and TV modes.
 * Displays saved Watch Later items (poster, title, type) with open-detail and remove actions.
 */
object WatchlistDialogHelper {

    fun show(
        context: Context,
        onOpenDetails: (MediaItem) -> Unit,
        onChanged: () -> Unit,
        onRestoreHiddenPortal: (() -> Unit)? = null
    ) {
        val repo = WatchLaterRepository.getInstance(context)
        val items = repo.getAll()
        val dismissedCount = repo.getDismissedPortalWatchlistCount()
        if (items.isEmpty()) {
            val emptyBuilder = AlertDialog.Builder(context)
                .setTitle("My Watch List")
                .setMessage("Your Watch List is empty.\n\nUse \"+ Watch later\" on any movie or series detail page to save it here.")
                .setPositiveButton("OK", null)
            if (dismissedCount > 0 && onRestoreHiddenPortal != null) {
                emptyBuilder.setNeutralButton("Restore Hidden Portal Items ($dismissedCount)") { _, _ ->
                    repo.clearDismissedPortalWatchlist()
                    onRestoreHiddenPortal()
                    Toast.makeText(context, "Restored $dismissedCount hidden portal item(s)", Toast.LENGTH_SHORT).show()
                }
            }
            emptyBuilder.show()
            return
        }

        val density = context.resources.displayMetrics.density
        val dp = { v: Int -> (v * density).toInt() }
        val navyBg = ContextCompat.getColor(context, R.color.primary_dark)
        val cardBg = ContextCompat.getColor(context, R.color.card_background)
        val goldColor = ContextCompat.getColor(context, R.color.accent_gold)
        val whiteColor = ContextCompat.getColor(context, R.color.text_white)
        val userAgent = ProviderConfig.load(context).userAgent

        val scrollView = ScrollView(context).apply {
            setBackgroundColor(navyBg)
        }
        val listContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        scrollView.addView(listContainer)

        val dialogBuilder = AlertDialog.Builder(context)
            .setTitle("My Watch List (${items.size})")
            .setView(scrollView)
            .setNeutralButton("Clear All", null)
            .setNegativeButton("Close", null)
        if (dismissedCount > 0 && onRestoreHiddenPortal != null) {
            dialogBuilder.setPositiveButton("Restore Hidden Portal Items ($dismissedCount)") { _, _ ->
                repo.clearDismissedPortalWatchlist()
                onRestoreHiddenPortal()
                Toast.makeText(context, "Restored $dismissedCount hidden portal item(s)", Toast.LENGTH_SHORT).show()
            }
        }
        val dialog = dialogBuilder.create()

        fun populateRows() {
            listContainer.removeAllViews()
            val currentItems = repo.getAll()
            if (currentItems.isEmpty()) {
                dialog.dismiss()
                Toast.makeText(context, "Watchlist is now empty", Toast.LENGTH_SHORT).show()
                return
            }
            dialog.setTitle("My Watch List (${currentItems.size})")

            currentItems.forEach { item ->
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
                        .override(144, 210)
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
                    text = item.title
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(whiteColor)
                    maxLines = 2
                }
                val tvType = TextView(context).apply {
                    text = item.type
                    textSize = 12f
                    setTextColor(goldColor)
                    setPadding(0, dp(2), 0, 0)
                }
                textCol.addView(tvTitle)
                textCol.addView(tvType)
                row.addView(textCol)

                val btnRemove = Button(context).apply {
                    text = "Remove"
                    textSize = 12f
                    setTextColor(navyBg)
                    setBackgroundColor(goldColor)
                    minHeight = 0
                    minWidth = 0
                    setPadding(dp(12), dp(6), dp(12), dp(6))
                    setOnClickListener {
                        repo.remove(item.id)
                        onChanged()
                        populateRows()
                    }
                }
                row.addView(btnRemove)

                row.setOnClickListener {
                    dialog.dismiss()
                    onOpenDetails(item)
                }

                listContainer.addView(row)
            }
        }

        populateRows()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setOnClickListener {
                AlertDialog.Builder(context)
                    .setTitle("Clear My Watch List?")
                    .setMessage("Remove all ${repo.getAll().size} items from your Watch List?")
                    .setPositiveButton("Clear All") { _, _ ->
                        repo.clearAll()
                        onChanged()
                        dialog.dismiss()
                        Toast.makeText(context, "Watchlist cleared", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        dialog.show()
    }
}
