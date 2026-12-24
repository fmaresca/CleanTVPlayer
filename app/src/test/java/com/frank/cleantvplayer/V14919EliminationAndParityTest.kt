package com.frank.cleantvplayer

import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import com.frank.cleantvplayer.data.StreamLinksResponse
import com.frank.cleantvplayer.ui.PlaybackActivity
import com.frank.cleantvplayer.util.BufferDiagnosticsTracker
import com.frank.cleantvplayer.util.FallbackPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V14919EliminationAndParityTest {

    @Test
    fun clampedBufferConfig_enforcesHysteresisFloorAndOrdering() {
        // Malformed provider response where bufferTime >= maxbufferTime
        val malformed = StreamLinksResponse(
            bufferTime = 90,
            maxbufferTime = 90,
            rebufferTime = 12,
            reconnectbufferTime = 6
        )
        val clamped = PlaybackActivity.resolveBufferConfig(
            FallbackPreferences.BUFFER_PRESET_STANDARD,
            streamLinks = malformed,
            isImported = false
        )
        assertTrue(clamped.bufferForPlaybackMs <= clamped.minBufferMs)
        assertTrue(clamped.bufferForPlaybackAfterRebufferMs <= clamped.minBufferMs)
        assertTrue(clamped.maxBufferMs >= clamped.minBufferMs)
        assertEquals(12_000, clamped.bufferForPlaybackMs)
        assertEquals(6_000, clamped.bufferForPlaybackAfterRebufferMs)
        assertEquals(90_000, clamped.minBufferMs)
        assertEquals(90_000, clamped.maxBufferMs)

        // Direct clampBufferDurations with inverted start/rebuffer/min/max
        val inverted = PlaybackActivity.clampBufferDurations(
            minBufferMs = 5_000,
            maxBufferMs = 4_000,
            bufferForPlaybackMs = 15_000,
            bufferForPlaybackAfterRebufferMs = 8_000
        )
        assertEquals(15_000, inverted.bufferForPlaybackMs)
        assertEquals(8_000, inverted.bufferForPlaybackAfterRebufferMs)
        assertEquals(15_000, inverted.minBufferMs)
        assertEquals(15_000, inverted.maxBufferMs)
    }

    @Test
    fun loadControl_prioritizesTimeOverSizeAndCapsBackBuffer() {
        val config = PlaybackActivity.resolveBufferConfig(
            FallbackPreferences.BUFFER_PRESET_STANDARD,
            streamLinks = null,
            isImported = false
        )
        val loadControl = PlaybackActivity.buildSharedLoadControl(
            config = config,
            timeshiftBackBufferMs = PlaybackActivity.computeLiveBackBufferMs(
                isLive = true,
                timeshiftEnabled = false
            )
        )
        assertNotNull(loadControl)

        // Verify default prioritizeTimeOverSizeThresholds == false and backBufferDurationUs == 0
        val prioritizeField = DefaultLoadControl::class.java.getDeclaredField("prioritizeTimeOverSizeThresholds")
        prioritizeField.isAccessible = true
        assertFalse(prioritizeField.getBoolean(loadControl))

        val backBufferField = DefaultLoadControl::class.java.getDeclaredField("backBufferDurationUs")
        backBufferField.isAccessible = true
        assertEquals(0L, backBufferField.getLong(loadControl))

        // Opt-in timeshift restores 600s on live main player; VOD stays 0
        assertEquals(
            600_000,
            PlaybackActivity.computeLiveBackBufferMs(isLive = true, timeshiftEnabled = true)
        )
        assertEquals(
            0,
            PlaybackActivity.computeLiveBackBufferMs(isLive = false, timeshiftEnabled = true)
        )
    }

    @Test
    fun behindLiveWindowGuard_boundsRollingWindowAndResetsOnSustainedReady() {
        val guard = PlaybackActivity.Companion.BehindLiveWindowRecoveryGuard(
            maxRecoveriesInWindow = 3,
            windowMs = 30_000L,
            sustainedResetMs = 15_000L
        )
        // 3 recoveries within 30s succeed; 4th escalates
        assertTrue(guard.tryRecordRecovery(1_000L))
        assertTrue(guard.tryRecordRecovery(5_000L))
        assertTrue(guard.tryRecordRecovery(10_000L))
        assertFalse(guard.tryRecordRecovery(12_000L))

        // Rolling window expiry allows another recovery after 30s from first
        assertTrue(guard.tryRecordRecovery(32_000L))

        // Sustained STATE_READY >= 15s resets counter completely
        guard.onPlaybackStateChanged(Player.STATE_READY, 40_000L)
        assertTrue(guard.tryRecordRecovery(56_000L))
        assertEquals(1, guard.recentCount(56_000L))
        assertTrue(guard.tryRecordRecovery(57_000L))
        assertTrue(guard.tryRecordRecovery(58_000L))
        assertFalse(guard.tryRecordRecovery(59_000L))
    }

    @Test
    fun httpTimeouts_scaleWithBufferPreset() {
        val std = PlaybackActivity.resolveHttpTimeoutsMs(FallbackPreferences.BUFFER_PRESET_STANDARD)
        assertEquals(10_000 to 15_000, std)

        val large = PlaybackActivity.resolveHttpTimeoutsMs(FallbackPreferences.BUFFER_PRESET_LARGE)
        assertEquals(15_000 to 30_000, large)

        val factory = PlaybackActivity.buildHttpDataSourceFactory(
            userAgent = "DaoTV-Test",
            requestProperties = mapOf("Referer" to "https://example.com"),
            preset = FallbackPreferences.BUFFER_PRESET_LARGE
        )
        assertNotNull(factory)
    }

    @Test
    fun bufferDiagnosticsTracker_includesAllocatorAndBackBufferFields() {
        val stats = BufferDiagnosticsTracker.startSession(
            playerLabel = "main",
            preset = FallbackPreferences.BUFFER_PRESET_STANDARD,
            isImported = false,
            minBufferMs = 30_000,
            maxBufferMs = 60_000,
            playbackMs = 2_500,
            afterRebufferMs = 5_000,
            liveTargetOffsetMs = null,
            backBufferMs = 0,
            rawBufTime = 50,
            rawMaxBufTime = 50,
            rawRebufTime = 3,
            rawReconnectBufTime = 5
        )
        BufferDiagnosticsTracker.onBehindLiveWindowRecovery(stats)
        val report = BufferDiagnosticsTracker.getDiagnosticsReport()
        assertTrue(report.contains("[provider]"))
        assertTrue(report.contains("backBuffer=0s"))
        assertTrue(report.contains("1002=1"))
        assertTrue(report.contains("RawProviderHints=(buf=50, max=50, rebuf=3, reconn=5)"))
    }

    @Test
    fun bufferDiagnosticsTracker_capturesTtffAbrNetworkErrorsAndDecoderRedacted() {
        val stats = BufferDiagnosticsTracker.startSession(
            playerLabel = "main",
            preset = FallbackPreferences.BUFFER_PRESET_STANDARD,
            isImported = false,
            minBufferMs = 30_000,
            maxBufferMs = 60_000,
            playbackMs = 2_500,
            afterRebufferMs = 5_000
        )

        // TTFF
        BufferDiagnosticsTracker.onPrepareStart(stats, elapsedMs = 1_000L)
        BufferDiagnosticsTracker.onRenderedFirstFrame(stats, elapsedMs = 2_450L)
        assertEquals(1_450L, stats.ttffMs)

        // Stall ratio
        stats.activePlayDurationMs = 9_000L
        stats.totalStallDurationMs = 1_000L
        assertEquals(10.0, BufferDiagnosticsTracker.computeStallRatioPct(stats, nowMs = 10_000L), 0.01)

        // ABR format changes
        val f1 = androidx.media3.common.Format.Builder().setAverageBitrate(2_500_000).setWidth(1280).setHeight(720).build()
        val f2 = androidx.media3.common.Format.Builder().setAverageBitrate(5_000_000).setWidth(1920).setHeight(1080).build()
        BufferDiagnosticsTracker.onVideoFormatChanged(stats, f1)
        BufferDiagnosticsTracker.onVideoFormatChanged(stats, f2)
        assertEquals(5_000, stats.selectedVideoBitrateKbps)
        assertEquals("1920x1080", stats.selectedVideoResolution)
        assertEquals(1, stats.variantSwitchCount)

        // Segment & manifest load performance
        BufferDiagnosticsTracker.recordLoadMetrics(stats, androidx.media3.common.C.DATA_TYPE_MEDIA, 120L, 250_000L)
        BufferDiagnosticsTracker.recordLoadMetrics(stats, androidx.media3.common.C.DATA_TYPE_MEDIA, 380L, 500_000L)
        BufferDiagnosticsTracker.recordLoadMetrics(stats, androidx.media3.common.C.DATA_TYPE_MANIFEST, 85L, 4_096L)
        assertEquals(380L, stats.lastSegmentLoadMs)
        assertEquals(250L, stats.avgSegmentLoadMs)
        assertEquals(380L, stats.maxSegmentLoadMs)
        assertEquals(500_000L, stats.lastSegmentBytes)
        assertEquals(85L, stats.lastManifestLoadMs)

        // Redacted HTTP & IO errors (must never include URL or token)
        assertEquals("HTTP 404", BufferDiagnosticsTracker.recordHttpStatusCode(stats, 404))
        assertEquals("HTTP 503", BufferDiagnosticsTracker.recordHttpStatusCode(stats, 503))
        assertEquals("HTTP 403", BufferDiagnosticsTracker.recordHttpStatusCode(stats, 403))
        BufferDiagnosticsTracker.onLoadError(stats, java.net.SocketTimeoutException("https://secret.example.com/token123"))
        assertEquals(1, stats.http404Count)
        assertEquals(1, stats.http5xxCount)
        assertEquals(1, stats.http401_403Count)
        assertEquals(1, stats.ioTimeoutCount)
        assertEquals("IO_TIMEOUT", stats.lastErrorSummary)

        // Decoder & dropped frames
        BufferDiagnosticsTracker.onVideoDecoderInitialized(stats, "c2.android.avc.decoder")
        BufferDiagnosticsTracker.onDroppedVideoFrames(stats, 4)
        assertEquals("c2.android.avc.decoder", stats.videoDecoderName)
        assertTrue(stats.isSoftwareDecoder)
        assertEquals(4L, stats.droppedVideoFrames)

        val report = BufferDiagnosticsTracker.getDiagnosticsReport()
        assertFalse(report.contains("secret.example.com"))
        assertFalse(report.contains("token123"))
        assertTrue(report.contains("TTFF=1450ms"))
        assertTrue(report.contains("res=1920x1080"))
        assertTrue(report.contains("bitrate=5000 kbps"))
        assertTrue(report.contains("switches=1"))
        assertTrue(report.contains("segMs(last/avg/max)=380/250/380"))
        assertTrue(report.contains("404=1, 5xx=1, 401/403=1, ioTimeout=1"))
        assertTrue(report.contains("Decoder=c2.android.avc.decoder (sw=true)"))
        assertTrue(report.contains("droppedFrames=4"))
    }

    @Test
    fun sanitizeDiagnosticsForClipboard_redactsUrlsTokensAndKeys() {
        val raw = """
            DaoTV Diagnostics:
            App Version: 1.49.24 (code 83)
            Base URL: https://api.secret-provider.example/api
            Playback buffer: Standard
            Session Token: abcd...wxyz (32 chars)
            Stream: https://cdn.example.com/live/ch1.m3u8?token=tok123&api_key=key456
            --- Buffering Diagnostics (Redacted) ---
            • [main] Preset=Standard [provider] (min=50s, max=50s, start=2.5s, rebuf=5.0s, backBuffer=0s)
        """.trimIndent()
        val sanitized = com.frank.cleantvplayer.util.AppVersionHelper.sanitizeDiagnosticsForClipboard(raw)
        assertFalse(sanitized.contains("secret-provider.example"))
        assertFalse(sanitized.contains("abcd...wxyz"))
        assertFalse(sanitized.contains("tok123"))
        assertFalse(sanitized.contains("key456"))
        assertFalse(sanitized.contains("https://"))
        assertTrue(sanitized.contains("Base URL: [redacted]"))
        assertTrue(sanitized.contains("Session Token: [redacted]"))
        assertTrue(sanitized.contains("App Version: 1.49.24 (code 83)"))
        assertTrue(sanitized.contains("Preset=Standard [provider]"))
    }
}
