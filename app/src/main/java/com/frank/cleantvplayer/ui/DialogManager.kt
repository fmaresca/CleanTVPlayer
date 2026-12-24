package com.frank.cleantvplayer.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Color
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.util.DeviceModeManager

/**
 * Step 2 (vc103): Centralized lifecycle-safe dialog helper for TV and Phone.
 * Enforces Theme.DaoTV.Dialog (gold listSelector), unified tv_focus_button_bg on TV,
 * sensible default button focus (e.g. Cancel on destructive/exit/logout confirmations),
 * and safe isFinishing/isDestroyed checks to prevent WindowLeaked exceptions.
 */
object DialogManager {

    fun canShow(isFinishing: Boolean, isDestroyed: Boolean): Boolean {
        return !isFinishing && !isDestroyed
    }

    fun resolveDefaultButton(isDestructive: Boolean): Int {
        return if (isDestructive) DialogInterface.BUTTON_NEGATIVE else DialogInterface.BUTTON_POSITIVE
    }

    fun builder(activity: Activity): AlertDialog.Builder {
        return AlertDialog.Builder(activity, R.style.Theme_DaoTV_Dialog)
    }

    fun applyTvButtonStyling(
        activity: Activity,
        dialog: AlertDialog,
        defaultFocusButton: Int = DialogInterface.BUTTON_POSITIVE
    ) {
        if (!DeviceModeManager.isTv(activity)) return
        val buttons = listOf(
            DialogInterface.BUTTON_POSITIVE,
            DialogInterface.BUTTON_NEGATIVE,
            DialogInterface.BUTTON_NEUTRAL
        )
        for (which in buttons) {
            val btn = dialog.getButton(which) ?: continue
            btn.isAllCaps = false
            btn.setTextColor(Color.WHITE)
            btn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, activity.resources.getDimension(R.dimen.daotv_text_button))
            btn.setBackgroundResource(R.drawable.tv_focus_button_bg)
        }
        dialog.getButton(defaultFocusButton)?.let { target ->
            target.post { target.requestFocus() }
        }
    }

    fun showSafely(
        activity: Activity,
        dialog: AlertDialog,
        defaultFocusButton: Int = DialogInterface.BUTTON_POSITIVE
    ): Boolean {
        if (!canShow(activity.isFinishing, activity.isDestroyed)) return false
        dialog.setOnShowListener {
            applyTvButtonStyling(activity, dialog, defaultFocusButton)
        }
        return runCatching {
            dialog.show()
            true
        }.getOrDefault(false)
    }

    fun showConfirm(
        activity: Activity,
        title: String,
        message: String,
        positiveLabel: String,
        negativeLabel: String = "Cancel",
        isDestructive: Boolean = true,
        onConfirm: () -> Unit
    ): AlertDialog? {
        if (!canShow(activity.isFinishing, activity.isDestroyed)) return null
        val dialog = builder(activity)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(positiveLabel) { _, _ -> onConfirm() }
            .setNegativeButton(negativeLabel, null)
            .create()
        val shown = showSafely(activity, dialog, resolveDefaultButton(isDestructive))
        return if (shown) dialog else null
    }

    fun dismissSafely(dialog: AlertDialog?) {
        runCatching {
            if (dialog != null && dialog.isShowing) {
                dialog.dismiss()
            }
        }
    }
}
