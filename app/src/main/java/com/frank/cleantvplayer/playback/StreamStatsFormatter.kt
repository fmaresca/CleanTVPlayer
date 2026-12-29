package com.frank.cleantvplayer.playback

import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/**
 * Pure read-only stream statistics HUD formatter (Phase 4).
 * Never mutates LoadControl or buffering behavior.
 */
@OptIn(UnstableApi::class)
object StreamStatsFormatter {
    fun format(player: ExoPlayer?): String {
        if (player == null) return "Player inactive"
        val vf: Format? = player.videoFormat
        val af: Format? = player.audioFormat
        val bufMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)

        val videoLine = if (vf != null) {
            val res = if (vf.width > 0 && vf.height > 0) "${vf.width}x${vf.height}" else "—"
            val fps = if (vf.frameRate > 0f) String.format("%.2f fps", vf.frameRate) else "—"
            val br = if (vf.bitrate > 0) "${vf.bitrate / 1000} kbps" else "—"
            val codec = vf.sampleMimeType ?: vf.codecs ?: "—"
            "Video: $res @ $fps • $br • $codec"
        } else {
            "Video: —"
        }

        val audioLine = if (af != null) {
            val ch = if (af.channelCount > 0) "${af.channelCount}ch" else "—"
            val sr = if (af.sampleRate > 0) "${af.sampleRate / 1000} kHz" else "—"
            val br = if (af.bitrate > 0) "${af.bitrate / 1000} kbps" else "—"
            val codec = af.sampleMimeType ?: af.codecs ?: "—"
            "Audio: $ch • $sr • $br • $codec"
        } else {
            "Audio: —"
        }

        return "$videoLine\n$audioLine\nBuffer: ${bufMs} ms • Speed: ${player.playbackParameters.speed}x"
    }
}
