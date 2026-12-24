package com.frank.cleantvplayer.util

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.frank.cleantvplayer.R

/**
 * Reusable TV/Phone dialog builder with a sticky non-scrolling bottom action bar,
 * high-contrast 10-foot focus rings, KEYCODE_MENU 1-hop jump, and dirty-form Back guard.
 */
object TvActionBarDialogHelper {

    data class ActionBarHandle(
        val dialog: AlertDialog,
        val btnSync: Button?,
        val btnSave: Button?,
        val btnCancel: Button
    )

    fun showWithStickyActionBar(
        context: Context,
        title: String,
        bodyView: View,
        wrapInScrollView: Boolean = true,
        syncLabel: String? = null,
        saveLabel: String? = "Save",
        cancelLabel: String = "Cancel",
        isDirty: () -> Boolean = { false },
        onSync: ((ActionBarHandle) -> Unit)? = null,
        onSave: ((ActionBarHandle) -> Unit)? = null,
        onCancel: ((ActionBarHandle) -> Unit)? = null
    ): ActionBarHandle {
        fun dp(v: Int) = (v * context.resources.displayMetrics.density).toInt()

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ContextCompat.getColor(context, R.color.background_dark))
            setPadding(dp(16), dp(14), dp(16), dp(12))
        }

        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val tvTitle = TextView(context).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvHint = TextView(context).apply {
            text = "MENU: Jump to actions"
            setTextColor(Color.parseColor("#9AA4B2"))
            textSize = 11f
        }
        headerRow.addView(tvTitle)
        headerRow.addView(tvHint)
        root.addView(headerRow)

        val contentHolder: View = if (wrapInScrollView) {
            ScrollView(context).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
                addView(bodyView)
            }
        } else {
            bodyView.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }
        }
        root.addView(contentHolder)

        val divider = View(context).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
                topMargin = dp(8)
                bottomMargin = dp(8)
            }
            setBackgroundColor(Color.parseColor("#33FFFFFF"))
        }
        root.addView(divider)

        val actionBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
        }

        fun makeActionBtn(label: String, bgHex: String, textColor: Int): Button {
            return Button(context).apply {
                text = label
                textSize = 14f
                isAllCaps = false
                setTypeface(null, Typeface.BOLD)
                setTextColor(textColor)
                minHeight = dp(42)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                isFocusable = true
                isFocusableInTouchMode = false
                val idleColor = Color.parseColor(bgHex)
                val drawable = GradientDrawable().apply {
                    setColor(idleColor)
                    cornerRadius = dp(8).toFloat()
                    setStroke(dp(1), Color.parseColor("#33FFFFFF"))
                }
                background = drawable
                setOnFocusChangeListener { v, hasFocus ->
                    drawable.setStroke(
                        dp(if (hasFocus) 3 else 1),
                        if (hasFocus) ContextCompat.getColor(context, R.color.accent_gold) else Color.parseColor("#33FFFFFF")
                    )
                    v.scaleX = if (hasFocus) 1.05f else 1.0f
                    v.scaleY = if (hasFocus) 1.05f else 1.0f
                    v.elevation = if (hasFocus) dp(6).toFloat() else 0f
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(10) }
            }
        }

        val btnSync = if (syncLabel != null && onSync != null) {
            makeActionBtn(syncLabel, "#1E3A5F", Color.WHITE).also { actionBar.addView(it) }
        } else null

        val btnCancel = makeActionBtn(cancelLabel, "#374151", Color.WHITE).also { actionBar.addView(it) }

        val btnSave = if (saveLabel != null && onSave != null) {
            makeActionBtn(saveLabel, "#FFD54F", Color.BLACK).also { actionBar.addView(it) }
        } else null

        root.addView(actionBar)

        val dialog = AlertDialog.Builder(context)
            .setView(root)
            .setCancelable(false)
            .create()

        val handle = ActionBarHandle(dialog, btnSync, btnSave, btnCancel)

        btnSync?.setOnClickListener { onSync?.invoke(handle) }
        btnSave?.setOnClickListener { onSave?.invoke(handle) }
        btnCancel.setOnClickListener {
            if (onCancel != null) {
                onCancel.invoke(handle)
            } else {
                dialog.dismiss()
            }
        }

        fun promptDirtyGuard() {
            AlertDialog.Builder(context)
                .setTitle("Discard changes?")
                .setMessage("You have unsaved changes. Would you like to save before closing?")
                .setPositiveButton("Save") { _, _ ->
                    onSave?.invoke(handle) ?: dialog.dismiss()
                }
                .setNegativeButton("Discard") { _, _ ->
                    onCancel?.invoke(handle) ?: dialog.dismiss()
                }
                .setNeutralButton("Keep editing", null)
                .show()
        }

        dialog.setOnKeyListener { _, keyCode, event ->
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (keyCode) {
                    KeyEvent.KEYCODE_MENU -> {
                        val target = btnSave ?: btnSync ?: btnCancel
                        target.requestFocus()
                        return@setOnKeyListener true
                    }
                    KeyEvent.KEYCODE_BACK -> {
                        if (isDirty()) {
                            promptDirtyGuard()
                        } else {
                            onCancel?.invoke(handle) ?: dialog.dismiss()
                        }
                        return@setOnKeyListener true
                    }
                }
            }
            false
        }

        dialog.show()
        return handle
    }
}
