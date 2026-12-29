package com.frank.cleantvplayer.playback

import android.content.Context
import android.view.accessibility.CaptioningManager
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView

/**
 * Step 3 (v1.52.0-vc117): Accessibility & playback polish helpers.
 * - TalkBack merged parent labels with state (starred, selected, playing).
 * - System CaptioningManager style/font-scale/locale honoring (in-app override wins).
 * - Descriptive-audio role flag (silent no-op if stream lacks the track).
 * - VOD playback speed (0.75x–2.0x with pitch correction; Live locked at 1.0x).
 */
object TalkBackLabelHelper {
    fun channelLabel(
        name: String,
        nowOrNext: String? = null,
        isStarred: Boolean = false,
        isPlaying: Boolean = false,
        isSelected: Boolean = false
    ): String {
        val parts = ArrayList<String>(4)
        parts.add(name)
        if (!nowOrNext.isNullOrBlank()) parts.add(nowOrNext)
        if (isStarred) parts.add("Favorited")
        if (isPlaying) parts.add("Playing")
        if (isSelected) parts.add("Selected")
        return parts.joinToString(", ")
    }

    fun mediaCardLabel(
        title: String,
        type: String,
        episodeCode: String? = null,
        isStarred: Boolean = false
    ): String {
        val parts = ArrayList<String>(4)
        parts.add(title)
        if (!episodeCode.isNullOrBlank()) parts.add(episodeCode)
        parts.add(type.lowercase().replaceFirstChar { it.uppercase() })
        if (isStarred) parts.add("Favorited")
        return parts.joinToString(", ")
    }
}

object SystemCaptionStyleHelper {
    fun applySystemStyleIfNoOverride(
        context: Context,
        subtitleView: SubtitleView?,
        hasInAppOverride: Boolean
    ): Boolean {
        if (subtitleView == null || hasInAppOverride) return false
        val mgr = context.getSystemService(Context.CAPTIONING_SERVICE) as? CaptioningManager ?: return false
        if (!mgr.isEnabled) return false
        subtitleView.setStyle(CaptionStyleCompat.createFromCaptionStyle(mgr.userStyle))
        val fontScale = mgr.fontScale.coerceIn(0.5f, 2.0f)
        subtitleView.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * fontScale)
        return true
    }
}

object DescriptiveAudioHelper {
    fun applyPreference(params: TrackSelectionParameters, enabled: Boolean): TrackSelectionParameters {
        val b = params.buildUpon()
        if (enabled) {
            b.setPreferredAudioRoleFlags(C.ROLE_FLAG_DESCRIBES_VIDEO)
        } else {
            b.setPreferredAudioRoleFlags(0)
        }
        return b.build()
    }
}

object VodPlaybackSpeedPolicy {
    val PRESETS = listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)

    fun resolveSpeed(isLive: Boolean, requestedSpeed: Float, isBehindLiveEdge: Boolean = false): Float =
        if (isLive && !isBehindLiveEdge) 1.0f else requestedSpeed.coerceIn(0.5f, 2.0f)

    fun playbackParameters(isLive: Boolean, requestedSpeed: Float, isBehindLiveEdge: Boolean = false): PlaybackParameters {
        val speed = resolveSpeed(isLive, requestedSpeed, isBehindLiveEdge)
        return PlaybackParameters(speed, 1.0f)
    }

    fun nextSpeedPreset(current: Float): Float {
        val idx = PRESETS.indexOfFirst { kotlin.math.abs(it - current) < 0.05f }
        return PRESETS[(idx + 1) % PRESETS.size]
    }
}
