package com.frank.cleantvplayer.util

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Tracks
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.BandwidthMeter
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Locale

/**
 * Tracks redacted buffering diagnostics for main and split-screen players.
 * Never stores or logs stream URLs, tokens, or credentials.
 */
object BufferDiagnosticsTracker {
    private const val TAG = "BufferDiag"

    data class SessionStats(
        val playerLabel: String,
        val preset: String,
        val isImported: Boolean = false,
        val minBufferMs: Int,
        val maxBufferMs: Int,
        val playbackMs: Int,
        val afterRebufferMs: Int,
        val liveTargetOffsetMs: Long? = null,
        val backBufferMs: Int = 0,
        val prioritizeTimeOverSize: Boolean = false,
        val targetBufferBytes: Int = -1,
        val rawBufTime: Int? = null,
        val rawMaxBufTime: Int? = null,
        val rawRebufTime: Int? = null,
        val rawReconnectBufTime: Int? = null,
        var behindLiveWindowRecoveries: Int = 0,
        var behindLive1002Count: Int = 0,
        var stallCount: Int = 0,
        var totalStallDurationMs: Long = 0L,
        var lastStallDurationMs: Long = 0L,
        var activePlayDurationMs: Long = 0L,
        var activePlayStartMs: Long = 0L,
        var lastBufferedAheadSec: Double = 0.0,
        var bufAheadAtLastStallSec: Double = 0.0,
        var lastSegmentDurationSec: Double? = null,
        var lastLiveEdgeOffsetSec: Double? = null,
        var liveOffsetAtLastStallSec: Double? = null,
        var lastThroughputKbps: Long = -1L,
        var hasStartedOnce: Boolean = false,
        var activeStallStartMs: Long = 0L,
        var prepareStartElapsedMs: Long = 0L,
        var ttffMs: Long? = null,
        var availableVideoVariants: Int = 0,
        var selectedVideoBitrateKbps: Int = -1,
        var selectedVideoResolution: String? = null,
        var variantSwitchCount: Int = 0,
        var lastSegmentLoadMs: Long = -1L,
        var avgSegmentLoadMs: Long = -1L,
        var maxSegmentLoadMs: Long = -1L,
        var lastSegmentBytes: Long = -1L,
        var lastManifestLoadMs: Long = -1L,
        var segmentLoadCount: Int = 0,
        var totalSegmentLoadMs: Long = 0L,
        var http404Count: Int = 0,
        var http5xxCount: Int = 0,
        var http401_403Count: Int = 0,
        var ioTimeoutCount: Int = 0,
        var lastErrorSummary: String? = null,
        var videoDecoderName: String? = null,
        var isSoftwareDecoder: Boolean = false,
        var droppedVideoFrames: Long = 0L
    )

    @Volatile
    private var lastMainStats: SessionStats? = null

    @Volatile
    private var lastSplitStats: SessionStats? = null

    fun startSession(
        playerLabel: String,
        preset: String,
        isImported: Boolean = false,
        minBufferMs: Int,
        maxBufferMs: Int,
        playbackMs: Int,
        afterRebufferMs: Int,
        liveTargetOffsetMs: Long? = null,
        backBufferMs: Int = 0,
        prioritizeTimeOverSize: Boolean = false,
        targetBufferBytes: Int = -1,
        rawBufTime: Int? = null,
        rawMaxBufTime: Int? = null,
        rawRebufTime: Int? = null,
        rawReconnectBufTime: Int? = null
    ): SessionStats {
        val stats = SessionStats(
            playerLabel = playerLabel,
            preset = preset,
            isImported = isImported,
            minBufferMs = minBufferMs,
            maxBufferMs = maxBufferMs,
            playbackMs = playbackMs,
            afterRebufferMs = afterRebufferMs,
            liveTargetOffsetMs = liveTargetOffsetMs,
            backBufferMs = backBufferMs,
            prioritizeTimeOverSize = prioritizeTimeOverSize,
            targetBufferBytes = targetBufferBytes,
            rawBufTime = rawBufTime,
            rawMaxBufTime = rawMaxBufTime,
            rawRebufTime = rawRebufTime,
            rawReconnectBufTime = rawReconnectBufTime
        )
        if (playerLabel == "split-screen") {
            lastSplitStats = stats
        } else {
            lastMainStats = stats
        }
        runCatching {
            Log.i(
                TAG,
                "init[$playerLabel] preset=$preset min=${minBufferMs}ms max=${maxBufferMs}ms " +
                    "start=${playbackMs}ms rebuf=${afterRebufferMs}ms liveTarget=${liveTargetOffsetMs ?: -1}ms " +
                    "backBufferMs=$backBufferMs prioritizeTimeOverSize=$prioritizeTimeOverSize targetBufferBytes=$targetBufferBytes " +
                    "rawProvider=(buf=${rawBufTime ?: -1},max=${rawMaxBufTime ?: -1},rebuf=${rawRebufTime ?: -1},reconn=${rawReconnectBufTime ?: -1})"
            )
        }
        return stats
    }

    fun onBehindLiveWindowRecovery(stats: SessionStats?) {
        if (stats == null) return
        stats.behindLiveWindowRecoveries += 1
        stats.behindLive1002Count += 1
        stats.lastErrorSummary = "code=1002"
        runCatching {
            Log.i(TAG, "behindLiveWindow[${stats.playerLabel}] recoveries=${stats.behindLiveWindowRecoveries}")
        }
    }

    private fun safeElapsedRealtime(): Long {
        return try {
            SystemClock.elapsedRealtime()
        } catch (_: Throwable) {
            System.nanoTime() / 1_000_000L
        }
    }

    fun onPrepareStart(stats: SessionStats?, elapsedMs: Long = safeElapsedRealtime()) {
        if (stats == null) return
        stats.prepareStartElapsedMs = elapsedMs
        stats.ttffMs = null
    }

    fun onRenderedFirstFrame(stats: SessionStats?, elapsedMs: Long = safeElapsedRealtime()) {
        if (stats == null) return
        if (stats.ttffMs == null && stats.prepareStartElapsedMs > 0L) {
            stats.ttffMs = (elapsedMs - stats.prepareStartElapsedMs).coerceAtLeast(0L)
            runCatching {
                Log.i(TAG, "ttff[${stats.playerLabel}]=${stats.ttffMs}ms")
            }
        }
    }

    fun computeStallRatioPct(stats: SessionStats, nowMs: Long = safeElapsedRealtime()): Double {
        val currentPlay = if (stats.activePlayStartMs > 0L) {
            stats.activePlayDurationMs + (nowMs - stats.activePlayStartMs).coerceAtLeast(0L)
        } else {
            stats.activePlayDurationMs
        }
        val denom = maxOf(1L, currentPlay + stats.totalStallDurationMs)
        return (stats.totalStallDurationMs.toDouble() / denom.toDouble()) * 100.0
    }

    fun onTracksChanged(stats: SessionStats?, tracks: Tracks) {
        if (stats == null) return
        var videoFormats = 0
        for (group in tracks.groups) {
            if (group.type == C.TRACK_TYPE_VIDEO) {
                videoFormats += group.length
            }
        }
        stats.availableVideoVariants = videoFormats
    }

    fun onVideoFormatChanged(stats: SessionStats?, format: Format?) {
        if (stats == null || format == null) return
        val bitrateKbps = if (format.bitrate > 0) format.bitrate / 1000 else -1
        val resolution = if (format.width > 0 && format.height > 0) "${format.width}x${format.height}" else null
        val hadPrevious = stats.selectedVideoBitrateKbps > 0 || stats.selectedVideoResolution != null
        val changed = (bitrateKbps > 0 && bitrateKbps != stats.selectedVideoBitrateKbps) ||
            (resolution != null && resolution != stats.selectedVideoResolution)
        if (hadPrevious && changed) {
            stats.variantSwitchCount += 1
        }
        if (bitrateKbps > 0) stats.selectedVideoBitrateKbps = bitrateKbps
        if (resolution != null) stats.selectedVideoResolution = resolution
    }

    fun onLoadCompleted(stats: SessionStats?, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) {
        recordLoadMetrics(stats, mediaLoadData.dataType, loadEventInfo.loadDurationMs, loadEventInfo.bytesLoaded)
    }

    fun recordLoadMetrics(stats: SessionStats?, dataType: Int, loadDurationMs: Long, bytesLoaded: Long) {
        if (stats == null) return
        val durMs = loadDurationMs.coerceAtLeast(0L)
        when (dataType) {
            C.DATA_TYPE_MEDIA -> {
                stats.lastSegmentLoadMs = durMs
                stats.lastSegmentBytes = bytesLoaded.coerceAtLeast(0L)
                stats.segmentLoadCount += 1
                stats.totalSegmentLoadMs += durMs
                stats.avgSegmentLoadMs = stats.totalSegmentLoadMs / stats.segmentLoadCount
                if (durMs > stats.maxSegmentLoadMs) {
                    stats.maxSegmentLoadMs = durMs
                }
            }
            C.DATA_TYPE_MANIFEST -> {
                stats.lastManifestLoadMs = durMs
            }
        }
    }

    fun onLoadError(stats: SessionStats?, error: IOException) {
        if (stats == null) return
        stats.lastErrorSummary = classifyThrowableRedacted(stats, error)
    }

    fun onPlayerError(stats: SessionStats?, error: PlaybackException) {
        if (stats == null) return
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            stats.lastErrorSummary = "code=1002"
            return
        }
        val causeSummary = error.cause?.let { classifyThrowableRedacted(stats, it) }
        stats.lastErrorSummary = if (causeSummary != null) {
            "code=${error.errorCode} ($causeSummary)"
        } else {
            "code=${error.errorCode} (${error.errorCodeName})"
        }
    }

    private fun classifyThrowableRedacted(stats: SessionStats, throwable: Throwable): String {
        var cur: Throwable? = throwable
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur is HttpDataSource.InvalidResponseCodeException) {
                return recordHttpStatusCode(stats, cur.responseCode)
            }
            if (cur is SocketTimeoutException) {
                stats.ioTimeoutCount += 1
                return "IO_TIMEOUT"
            }
            cur = cur.cause
            depth++
        }
        return throwable.javaClass.simpleName.ifBlank { "IO_ERROR" }
    }

    fun recordHttpStatusCode(stats: SessionStats, code: Int): String {
        when (code) {
            404 -> stats.http404Count += 1
            401, 403 -> stats.http401_403Count += 1
            in 500..599 -> stats.http5xxCount += 1
        }
        return "HTTP $code"
    }

    fun onVideoDecoderInitialized(stats: SessionStats?, decoderName: String?) {
        if (stats == null || decoderName.isNullOrBlank()) return
        stats.videoDecoderName = decoderName
        stats.isSoftwareDecoder = decoderName.startsWith("c2.android.", ignoreCase = true) ||
            decoderName.startsWith("OMX.google.", ignoreCase = true)
    }

    fun onDroppedVideoFrames(stats: SessionStats?, droppedCount: Int) {
        if (stats == null || droppedCount <= 0) return
        stats.droppedVideoFrames += droppedCount
    }

    fun createAnalyticsListener(
        statsProvider: () -> SessionStats?
    ): AnalyticsListener {
        return object : AnalyticsListener {
            override fun onRenderedFirstFrame(
                eventTime: AnalyticsListener.EventTime,
                output: Any,
                renderTimeMs: Long
            ) {
                onRenderedFirstFrame(statsProvider())
            }

            override fun onTracksChanged(
                eventTime: AnalyticsListener.EventTime,
                tracks: Tracks
            ) {
                onTracksChanged(statsProvider(), tracks)
            }

            override fun onDownstreamFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                mediaLoadData: MediaLoadData
            ) {
                if (mediaLoadData.trackType == C.TRACK_TYPE_VIDEO) {
                    onVideoFormatChanged(statsProvider(), mediaLoadData.trackFormat)
                }
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
            ) {
                onVideoFormatChanged(statsProvider(), format)
            }

            override fun onLoadCompleted(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData
            ) {
                onLoadCompleted(statsProvider(), loadEventInfo, mediaLoadData)
            }

            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: LoadEventInfo,
                mediaLoadData: MediaLoadData,
                error: IOException,
                wasCanceled: Boolean
            ) {
                if (!wasCanceled) {
                    onLoadError(statsProvider(), error)
                }
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long
            ) {
                onVideoDecoderInitialized(statsProvider(), decoderName)
            }

            override fun onDroppedVideoFrames(
                eventTime: AnalyticsListener.EventTime,
                droppedFrames: Int,
                elapsedMs: Long
            ) {
                onDroppedVideoFrames(statsProvider(), droppedFrames)
            }
        }
    }

    fun onPlaybackState(
        stats: SessionStats?,
        playbackState: Int,
        player: ExoPlayer?,
        bandwidthMeter: BandwidthMeter?
    ) {
        if (stats == null) return
        val now = safeElapsedRealtime()
        updateTelemetry(stats, player, bandwidthMeter)

        if (playbackState == androidx.media3.common.Player.STATE_READY) {
            if (stats.activePlayStartMs == 0L) {
                stats.activePlayStartMs = now
            }
            if (!stats.hasStartedOnce) {
                stats.hasStartedOnce = true
            } else if (stats.activeStallStartMs > 0L) {
                val dur = (now - stats.activeStallStartMs).coerceAtLeast(0L)
                stats.totalStallDurationMs += dur
                stats.lastStallDurationMs = dur
                stats.activeStallStartMs = 0L
                runCatching {
                    Log.i(
                        TAG,
                        "stallEnd[${stats.playerLabel}] dur=${dur}ms totalStalls=${stats.stallCount} " +
                            "totalStallMs=${stats.totalStallDurationMs} ratio=${String.format(Locale.US, "%.2f", computeStallRatioPct(stats, now))}% " +
                            "bwKbps=${stats.lastThroughputKbps}"
                    )
                }
            }
        } else if (playbackState == androidx.media3.common.Player.STATE_BUFFERING) {
            if (stats.activePlayStartMs > 0L) {
                stats.activePlayDurationMs += (now - stats.activePlayStartMs).coerceAtLeast(0L)
                stats.activePlayStartMs = 0L
            }
            if (stats.hasStartedOnce && stats.activeStallStartMs == 0L) {
                stats.activeStallStartMs = now
                stats.stallCount += 1
                stats.bufAheadAtLastStallSec = stats.lastBufferedAheadSec
                stats.liveOffsetAtLastStallSec = stats.lastLiveEdgeOffsetSec
                runCatching {
                    Log.i(
                        TAG,
                        "stallStart[${stats.playerLabel}] #${stats.stallCount} preset=${stats.preset} " +
                            "bufAhead=${String.format(Locale.US, "%.2f", stats.bufAheadAtLastStallSec)}s " +
                            "segDur=${stats.lastSegmentDurationSec?.let { String.format(Locale.US, "%.1fs", it) } ?: "n/a"} " +
                            "liveOff=${stats.liveOffsetAtLastStallSec?.let { String.format(Locale.US, "%.1fs", it) } ?: "n/a"} " +
                            "bwKbps=${stats.lastThroughputKbps}"
                    )
                }
            }
        } else if (playbackState == androidx.media3.common.Player.STATE_ENDED ||
            playbackState == androidx.media3.common.Player.STATE_IDLE
        ) {
            if (stats.activePlayStartMs > 0L) {
                stats.activePlayDurationMs += (now - stats.activePlayStartMs).coerceAtLeast(0L)
                stats.activePlayStartMs = 0L
            }
            if (stats.activeStallStartMs > 0L) {
                val dur = (now - stats.activeStallStartMs).coerceAtLeast(0L)
                stats.totalStallDurationMs += dur
                stats.lastStallDurationMs = dur
                stats.activeStallStartMs = 0L
            }
        }
    }

    private fun updateTelemetry(
        stats: SessionStats,
        player: ExoPlayer?,
        bandwidthMeter: BandwidthMeter?
    ) {
        if (player != null) {
            val bufferedAheadMs = (player.bufferedPosition - player.currentPosition).coerceAtLeast(0L)
            stats.lastBufferedAheadSec = bufferedAheadMs / 1000.0
            val liveOffMs = player.currentLiveOffset
            stats.lastLiveEdgeOffsetSec = if (liveOffMs != C.TIME_UNSET && liveOffMs >= 0L) liveOffMs / 1000.0 else null
            stats.lastSegmentDurationSec = extractHlsTargetDurationSec(player)
        }
        if (bandwidthMeter != null) {
            val bps = bandwidthMeter.bitrateEstimate
            stats.lastThroughputKbps = if (bps > 0L) bps / 1000L else -1L
        }
    }

    private fun extractHlsTargetDurationSec(player: ExoPlayer): Double? {
        return try {
            val manifest = player.currentManifest ?: return null
            // Use reflection to avoid hard coupling if HLS module class is absent in unit tests
            val mediaPlaylistField = manifest.javaClass.getField("mediaPlaylist")
            val mediaPlaylist = mediaPlaylistField.get(manifest) ?: return null
            val targetDurField = mediaPlaylist.javaClass.getField("targetDurationUs")
            val targetDurUs = targetDurField.getLong(mediaPlaylist)
            if (targetDurUs > 0L && targetDurUs != C.TIME_UNSET) targetDurUs / 1_000_000.0 else null
        } catch (_: Throwable) {
            null
        }
    }

    private val QUERY_SECRET_REGEX = Regex("([?&](?:token|auth|sig|key|password|pass)=)[^&\\s]+", RegexOption.IGNORE_CASE)
    private val HEADER_SECRET_REGEX = Regex("((?:Authorization|Cookie)\\s*:\\s*)[^\\r\\n]+", RegexOption.IGNORE_CASE)

    fun redactSecrets(raw: String): String {
        return raw
            .replace(QUERY_SECRET_REGEX, "$1[REDACTED]")
            .replace(HEADER_SECRET_REGEX, "$1[REDACTED]")
    }

    fun getDiagnosticsReport(): String {
        val sb = StringBuilder()
        sb.append("--- Buffering Diagnostics (Redacted) ---\n")
        val main = lastMainStats
        val split = lastSplitStats
        if (main == null && split == null) {
            val hc = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.getHealthCounts()
            sb.append("• No playback session recorded yet.\n")
            sb.append("• StreamHealth: healthy=").append(hc.healthy)
                .append(", slow=").append(hc.slow)
                .append(", dead=").append(hc.dead)
                .append(", blocked=").append(hc.blocked)
                .append(", cleartext=").append(hc.cleartextIncompatible)
                .append("\n")
            val upd = com.frank.cleantvplayer.update.AppUpdateChecker.getDiagnosticsSnapshot()
            sb.append("• UpdateCheck: result=").append(upd.lastResult)
                .append(", ts=").append(upd.lastCheckMs)
                .append(", manifestVc=").append(upd.lastManifestVersionCode)
                .append("\n")
            return redactSecrets(sb.toString())
        }
        listOfNotNull(main, split).forEach { s ->
            val sourceLabel = if (s.isImported) "imported" else "provider"
            val ratioPct = computeStallRatioPct(s)
            sb.append("• [").append(s.playerLabel).append("] Preset=").append(s.preset)
                .append(" [").append(sourceLabel).append("]")
                .append(" (min=").append(s.minBufferMs / 1000).append("s")
                .append(", max=").append(s.maxBufferMs / 1000).append("s")
                .append(", start=").append(String.format(Locale.US, "%.1fs", s.playbackMs / 1000.0))
                .append(", rebuf=").append(String.format(Locale.US, "%.1fs", s.afterRebufferMs / 1000.0))
                .append(s.liveTargetOffsetMs?.let { ", liveTarget=${it / 1000}s" } ?: "")
                .append(", backBuffer=").append(s.backBufferMs / 1000).append("s")
                .append(")\n")
            if (s.rawBufTime != null || s.rawMaxBufTime != null || s.rawRebufTime != null || s.rawReconnectBufTime != null) {
                sb.append("  RawProviderHints=(buf=").append(s.rawBufTime ?: -1)
                    .append(", max=").append(s.rawMaxBufTime ?: -1)
                    .append(", rebuf=").append(s.rawRebufTime ?: -1)
                    .append(", reconn=").append(s.rawReconnectBufTime ?: -1)
                    .append(")\n")
            }
            sb.append("  TTFF=").append(s.ttffMs?.let { "${it}ms" } ?: "n/a")
                .append(" | Stalls=").append(s.stallCount)
                .append(" (total=").append(s.totalStallDurationMs).append("ms")
                .append(", last=").append(s.lastStallDurationMs).append("ms")
                .append(", ratio=").append(String.format(Locale.US, "%.2f%%", ratioPct))
                .append(", bufAhead@stall=").append(String.format(Locale.US, "%.2fs", s.bufAheadAtLastStallSec))
                .append(s.liveOffsetAtLastStallSec?.let { ", liveOff@stall=${String.format(Locale.US, "%.1fs", it)}" } ?: "")
                .append(")\n")
            sb.append("  ABR: variants=").append(s.availableVideoVariants)
                .append(" | res=").append(s.selectedVideoResolution ?: "n/a")
                .append(" | bitrate=").append(if (s.selectedVideoBitrateKbps > 0) "${s.selectedVideoBitrateKbps} kbps" else "n/a")
                .append(" | switches=").append(s.variantSwitchCount)
                .append("\n")
            sb.append("  Net: bwEst=").append(if (s.lastThroughputKbps > 0) "${s.lastThroughputKbps} kbps" else "n/a")
                .append(" | segMs(last/avg/max)=")
                .append(if (s.lastSegmentLoadMs >= 0) "${s.lastSegmentLoadMs}" else "n/a").append("/")
                .append(if (s.avgSegmentLoadMs >= 0) "${s.avgSegmentLoadMs}" else "n/a").append("/")
                .append(if (s.maxSegmentLoadMs >= 0) "${s.maxSegmentLoadMs}" else "n/a")
                .append(" | segBytes=").append(if (s.lastSegmentBytes >= 0) "${s.lastSegmentBytes}" else "n/a")
                .append(" | manMs=").append(if (s.lastManifestLoadMs >= 0) "${s.lastManifestLoadMs}" else "n/a")
                .append("\n")
            sb.append("  Errors: 404=").append(s.http404Count)
                .append(", 5xx=").append(s.http5xxCount)
                .append(", 401/403=").append(s.http401_403Count)
                .append(", ioTimeout=").append(s.ioTimeoutCount)
                .append(", 1002=").append(s.behindLive1002Count)
                .append(s.lastErrorSummary?.let { " | last=$it" } ?: "")
                .append("\n")
            sb.append("  Decoder=").append(s.videoDecoderName ?: "n/a")
                .append(" (sw=").append(s.isSoftwareDecoder).append(")")
                .append(" | droppedFrames=").append(s.droppedVideoFrames)
                .append(" | SegDur=").append(s.lastSegmentDurationSec?.let { String.format(Locale.US, "%.1fs", it) } ?: "n/a")
                .append(s.lastLiveEdgeOffsetSec?.let { " | LiveOffset=${String.format(Locale.US, "%.1fs", it)}" } ?: "")
                .append("\n")
        }
        val hc = com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.getHealthCounts()
        sb.append("• StreamHealth: healthy=").append(hc.healthy)
            .append(", slow=").append(hc.slow)
            .append(", dead=").append(hc.dead)
            .append(", blocked=").append(hc.blocked)
            .append(", cleartext=").append(hc.cleartextIncompatible)
            .append("\n")
        val upd = com.frank.cleantvplayer.update.AppUpdateChecker.getDiagnosticsSnapshot()
        sb.append("• UpdateCheck: result=").append(upd.lastResult)
            .append(", ts=").append(upd.lastCheckMs)
            .append(", manifestVc=").append(upd.lastManifestVersionCode)
            .append("\n")
        return redactSecrets(sb.toString())
    }
}
