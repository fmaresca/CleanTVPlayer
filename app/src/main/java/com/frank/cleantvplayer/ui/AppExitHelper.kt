package com.frank.cleantvplayer.ui

import android.app.Activity
import android.os.Build

/**
 * Step 5 (vc102) + Step 2 (vc103): Shared clean Exit confirmation dialog routed through DialogManager.
 * Default focus on "Cancel" to prevent accidental exits; gold TV focus highlight on both buttons.
 * Preserves login session, favorites, watchlist, settings, and DVR data.
 * Uses finishAndRemoveTask() / finishAffinity() — NEVER System.exit(0) or Process.killProcess.
 */
object AppExitHelper {
    const val MENU_LABEL = "Exit"

    fun showExitConfirmDialog(activity: Activity) {
        DialogManager.showConfirm(
            activity = activity,
            title = "Exit DaoTV?",
            message = "Your login session, favorites, watchlist, and recordings will be preserved.",
            positiveLabel = "Exit",
            negativeLabel = "Cancel",
            isDestructive = true
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                activity.finishAndRemoveTask()
            } else {
                activity.finishAffinity()
            }
        }
    }
}
