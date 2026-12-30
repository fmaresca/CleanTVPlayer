package com.frank.cleantvplayer.playback

import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters

/**
 * Pure-Kotlin Player Extras helpers (Tier 1 #4, ZERO LoadControl impact):
 * - Audio-only mode toggle via ExoPlayer TrackSelectionParameters
 * - Bounded exponential-backoff auto-reconnect policy
 * - Read-only stream health badge formatter
 */
object PlayerExtrasHelper {
    const val MAX_RECONNECT_ATTEMPTS = 3
    private const val BASE_BACKOFF_MS = 1_500L
    private const val MAX_BACKOFF_MS = 12_000L

    /** Applies or clears audio-only mode (disables VIDEO track without touching LoadControl). */
    fun applyAudioOnly(params: TrackSelectionParameters, audioOnly: Boolean): TrackSelectionParameters =
        params.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, audioOnly)
            .build()

    fun shouldRetryReconnect(attemptIndex: Int): Boolean =
        attemptIndex in 0 until MAX_RECONNECT_ATTEMPTS

    fun reconnectDelayMs(attemptIndex: Int): Long {
        if (attemptIndex < 0) return BASE_BACKOFF_MS
        val shift = attemptIndex.coerceAtMost(4)
        return (BASE_BACKOFF_MS * (1L shl shift)).coerceAtMost(MAX_BACKOFF_MS)
    }

    /** Read-only stream health label based on dropped frames & video bitrate. */
    fun formatHealthBadge(droppedFrames: Int, videoBitrateKbps: Int): String {
        val status = when {
            droppedFrames >= 30 || (videoBitrateKbps in 1..400) -> "Poor"
            droppedFrames >= 10 || (videoBitrateKbps in 401..1000) -> "Fair"
            else -> "Good"
        }
        return if (videoBitrateKbps > 0) {
            "Health: $status (${videoBitrateKbps} kbps, $droppedFrames drop)"
        } else {
            "Health: $status ($droppedFrames drop)"
        }
    }
}
