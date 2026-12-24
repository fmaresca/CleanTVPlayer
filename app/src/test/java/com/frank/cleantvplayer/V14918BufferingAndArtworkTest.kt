package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.StreamLinksResponse
import com.frank.cleantvplayer.ui.PlaybackActivity
import com.frank.cleantvplayer.util.BufferDiagnosticsTracker
import com.frank.cleantvplayer.util.ChannelLogoHelper
import com.frank.cleantvplayer.util.FallbackPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V14918BufferingAndArtworkTest {

    @Test
    fun resolveBufferConfig_appliesPresetToImportedAndProviderStreams() {
        val stdImported = PlaybackActivity.resolveBufferConfig(
            FallbackPreferences.BUFFER_PRESET_STANDARD,
            streamLinks = null,
            isImported = true
        )
        assertEquals(30_000, stdImported.minBufferMs)
        assertEquals(60_000, stdImported.maxBufferMs)
        assertEquals(2_500, stdImported.bufferForPlaybackMs)
        assertEquals(5_000, stdImported.bufferForPlaybackAfterRebufferMs)

        val largeImported = PlaybackActivity.resolveBufferConfig(
            FallbackPreferences.BUFFER_PRESET_LARGE,
            streamLinks = null,
            isImported = true
        )
        assertEquals(60_000, largeImported.minBufferMs)
        assertEquals(90_000, largeImported.maxBufferMs)
        assertEquals(2_500, largeImported.bufferForPlaybackMs)
        assertEquals(5_000, largeImported.bufferForPlaybackAfterRebufferMs)

        // Provider stream with 0 values falls back to v1.49.17 defaults (50s / 50s / 2.5s / 5s)
        val emptyLinks = StreamLinksResponse(url = "https://example.com/live.m3u8")
        val largeProvider = PlaybackActivity.resolveBufferConfig(
            FallbackPreferences.BUFFER_PRESET_LARGE,
            streamLinks = emptyLinks,
            isImported = false
        )
        assertEquals(50_000, largeProvider.minBufferMs)
        assertEquals(50_000, largeProvider.maxBufferMs)
        assertEquals(2_500, largeProvider.bufferForPlaybackMs)
        assertEquals(5_000, largeProvider.bufferForPlaybackAfterRebufferMs)

        // Provider stream with explicit server hints replaces preset values
        val largeHintLinks = StreamLinksResponse(
            bufferTime = 75,
            maxbufferTime = 120,
            rebufferTime = 4,
            reconnectbufferTime = 8
        )
        val stdRaised = PlaybackActivity.resolveBufferConfig(
            FallbackPreferences.BUFFER_PRESET_STANDARD,
            streamLinks = largeHintLinks,
            isImported = false
        )
        assertEquals(75_000, stdRaised.minBufferMs)
        assertEquals(120_000, stdRaised.maxBufferMs)
        assertEquals(4_000, stdRaised.bufferForPlaybackMs)
        assertEquals(8_000, stdRaised.bufferForPlaybackAfterRebufferMs)

        assertNotNull(PlaybackActivity.buildSharedLoadControl(largeProvider, 0))
    }

    @Test
    fun normalizeServerHintToMs_handlesSecondsAndMilliseconds() {
        assertEquals(50_000, PlaybackActivity.normalizeServerHintToMs(0, 50_000))
        assertEquals(50_000, PlaybackActivity.normalizeServerHintToMs(-5, 50_000))
        assertEquals(30_000, PlaybackActivity.normalizeServerHintToMs(30, 50_000))
        assertEquals(120_000, PlaybackActivity.normalizeServerHintToMs(120, 50_000))
        assertEquals(2_500, PlaybackActivity.normalizeServerHintToMs(2_500, 5_000))
        assertEquals(50_000, PlaybackActivity.normalizeServerHintToMs(50_000, 30_000))
    }

    @Test
    fun channelLogoHelper_upgradesSmallSizeParamsAndBuildsSizeAwareKeys() {
        val tmdbUpgraded = ChannelLogoHelper.upgradeArtworkUrl(
            "https://image.tmdb.org/t/p/w185/abc.jpg",
            targetWidthPx = 626,
            targetHeightPx = 352
        )
        assertEquals("https://image.tmdb.org/t/p/w780/abc.jpg", tmdbUpgraded)

        val queryUpgraded = ChannelLogoHelper.upgradeArtworkUrl(
            "https://cdn.example.com/logo.png?w=120&h=80",
            targetWidthPx = 626,
            targetHeightPx = 352
        )
        assertEquals("https://cdn.example.com/logo.png?w=626&h=352", queryUpgraded)

        val keyTv = ChannelLogoHelper.buildSizeCacheKey(queryUpgraded, 626, 352)
        val keyPhone = ChannelLogoHelper.buildSizeCacheKey(queryUpgraded, 160, 160)
        assertNotEquals(keyTv, keyPhone)
    }

    @Test
    fun bufferDiagnosticsTracker_formatsRedactedReport() {
        BufferDiagnosticsTracker.startSession(
            playerLabel = "split-screen",
            preset = FallbackPreferences.BUFFER_PRESET_LARGE,
            minBufferMs = 60_000,
            maxBufferMs = 90_000,
            playbackMs = 5_000,
            afterRebufferMs = 10_000,
            liveTargetOffsetMs = 15_000L
        )
        val report = BufferDiagnosticsTracker.getDiagnosticsReport()
        assertTrue(report.contains("[split-screen]"))
        assertTrue(report.contains("Preset=Large"))
        assertTrue(report.contains("min=60s, max=90s, start=5.0s, rebuf=10.0s, liveTarget=15s"))
    }
}
