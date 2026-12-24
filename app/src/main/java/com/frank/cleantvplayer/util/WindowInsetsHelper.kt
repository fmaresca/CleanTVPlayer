package com.frank.cleantvplayer.util

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

object WindowInsetsHelper {

    /**
     * Enables edge-to-edge on Phone activities and applies statusBars + displayCutout padding
     * to [topBar] and navigationBars bottom padding to [bottomContainer].
     */
    fun applyEdgeToEdge(
        activity: Activity,
        rootView: View,
        topBar: View? = null,
        bottomContainer: View? = null
    ) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)

        val topTarget = topBar ?: rootView
        val origTopLeft = topTarget.paddingLeft
        val origTopTop = topTarget.paddingTop
        val origTopRight = topTarget.paddingRight
        val origTopBottom = topTarget.paddingBottom
        val origTopHeight = topTarget.layoutParams?.height ?: ViewGroup.LayoutParams.WRAP_CONTENT

        val bottomTarget = bottomContainer ?: rootView
        val origBotLeft = bottomTarget.paddingLeft
        val origBotTop = bottomTarget.paddingTop
        val origBotRight = bottomTarget.paddingRight
        val origBotBottom = bottomTarget.paddingBottom
        if (bottomTarget is ViewGroup) {
            bottomTarget.clipToPadding = false
        }

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, windowInsets ->
            val topInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val navInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            )

            if (topTarget === bottomTarget) {
                topTarget.setPadding(
                    origTopLeft + maxOf(topInsets.left, navInsets.left),
                    origTopTop + topInsets.top,
                    origTopRight + maxOf(topInsets.right, navInsets.right),
                    origTopBottom + navInsets.bottom
                )
            } else {
                if (origTopHeight > 0) {
                    topTarget.layoutParams?.let { lp ->
                        lp.height = origTopHeight + topInsets.top
                        topTarget.layoutParams = lp
                    }
                }
                topTarget.setPadding(
                    origTopLeft + topInsets.left,
                    origTopTop + topInsets.top,
                    origTopRight + topInsets.right,
                    origTopBottom
                )
                bottomTarget.setPadding(
                    origBotLeft + navInsets.left,
                    origBotTop,
                    origBotRight + navInsets.right,
                    origBotBottom + navInsets.bottom
                )
            }
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootView)
    }

    /**
     * Configures immersive fullscreen playback and applies displayCutout + systemBars safe margins
     * to overlay containers so buttons/cards never clip under notches or rounded corners.
     */
    fun applyPlaybackImmersiveInsets(
        activity: Activity,
        rootView: View,
        topControlsContainer: View,
        bottomEndOverlay: View? = null
    ) {
        WindowCompat.setDecorFitsSystemWindows(activity.window, false)
        val controller = WindowInsetsControllerCompat(activity.window, activity.window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())

        val topLp = topControlsContainer.layoutParams as? ViewGroup.MarginLayoutParams
        val origTopMarginTop = topLp?.topMargin ?: 0
        val origTopMarginRight = topLp?.rightMargin ?: 0
        val origTopMarginLeft = topLp?.leftMargin ?: 0

        val botLp = bottomEndOverlay?.layoutParams as? ViewGroup.MarginLayoutParams
        val origBotMarginBottom = botLp?.bottomMargin ?: 0
        val origBotMarginRight = botLp?.rightMargin ?: 0

        ViewCompat.setOnApplyWindowInsetsListener(rootView) { _, windowInsets ->
            val safeInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.systemBars()
            )
            topLp?.let { lp ->
                lp.topMargin = origTopMarginTop + safeInsets.top
                lp.rightMargin = origTopMarginRight + safeInsets.right
                lp.leftMargin = origTopMarginLeft + safeInsets.left
                topControlsContainer.layoutParams = lp
            }
            botLp?.let { lp ->
                lp.bottomMargin = origBotMarginBottom + safeInsets.bottom
                lp.rightMargin = origBotMarginRight + safeInsets.right
                bottomEndOverlay?.layoutParams = lp
            }
            windowInsets
        }
        ViewCompat.requestApplyInsets(rootView)
    }
}
