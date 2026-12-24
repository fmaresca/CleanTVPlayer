package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
import com.frank.cleantvplayer.util.DeviceCapabilities
import com.frank.cleantvplayer.util.DeviceCapabilitiesSnapshot
import com.frank.cleantvplayer.util.DeviceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V119RemediationTest {

    private fun snapFor(tier: DeviceTier, autoTier: DeviceTier = tier) = DeviceCapabilitiesSnapshot(
        tier = tier,
        autoDetectedTier = autoTier,
        isTv = tier != DeviceTier.T3,
        isFireTv = false,
        isLowRam = tier == DeviceTier.T0 || tier == DeviceTier.T1,
        memoryClassMb = 256,
        sdkInt = 30,
        uiWidthPx = 1920,
        uiHeightPx = 1080,
        hasSpeechRecognizer = false,
        hasPip = false,
        supportsHevc = true,
        supportsVp9 = true,
        supportsAv1 = false,
        supportsTunneledPlayback = false,
        supportedHdrTypes = emptyList(),
        widevineSecurityLevel = "L1",
        hasThaiGlyphs = true
    )

    @Test
    fun deviceTierTruthTableMatchesSpec() {
        // Non-TV (Phone, e.g., Galaxy S25 FE) -> T3
        assertEquals(
            DeviceTier.T3,
            DeviceCapabilities.classifyTier(isTv = false, isLowRam = false, memoryClassMb = 512, uiWidthPx = 1080)
        )
        // TV lowRam + 720p width -> T0
        assertEquals(
            DeviceTier.T0,
            DeviceCapabilities.classifyTier(isTv = true, isLowRam = true, memoryClassMb = 192, uiWidthPx = 1280)
        )
        // TV lowRam + memClass <= 128 -> T0
        assertEquals(
            DeviceTier.T0,
            DeviceCapabilities.classifyTier(isTv = true, isLowRam = true, memoryClassMb = 128, uiWidthPx = 1920)
        )
        // TV lowRam + totalRam <= 1200 MB -> T0
        assertEquals(
            DeviceTier.T0,
            DeviceCapabilities.classifyTier(isTv = true, isLowRam = true, memoryClassMb = 192, uiWidthPx = 1920, totalRamMb = 1024L)
        )
        // TV lowRam 1.5 GB stick -> T1
        assertEquals(
            DeviceTier.T1,
            DeviceCapabilities.classifyTier(isTv = true, isLowRam = true, memoryClassMb = 192, uiWidthPx = 1920, totalRamMb = 1536L)
        )
        // TV !isLowRam && memClass == 192 (fixes > 192 gap!) -> T2
        assertEquals(
            DeviceTier.T2,
            DeviceCapabilities.classifyTier(isTv = true, isLowRam = false, memoryClassMb = 192, uiWidthPx = 1920, totalRamMb = 2048L)
        )
        // Override always wins
        assertEquals(
            DeviceTier.T0,
            DeviceCapabilities.classifyTier(isTv = false, isLowRam = false, memoryClassMb = 512, uiWidthPx = 1080, manualOverrideKey = "t0")
        )
    }

    @Test
    fun glideCacheSizesAreStrictlyMonotonic() {
        val t0 = snapFor(DeviceTier.T0)
        val t1 = snapFor(DeviceTier.T1)
        val t2 = snapFor(DeviceTier.T2)
        val t3 = snapFor(DeviceTier.T3)

        assertEquals(16L * 1024L * 1024L, t0.glideMemoryBytes)
        assertEquals(24L * 1024L * 1024L, t1.glideMemoryBytes)
        assertEquals(32L * 1024L * 1024L, t2.glideMemoryBytes)
        assertEquals(48L * 1024L * 1024L, t3.glideMemoryBytes)

        assertEquals(32L * 1024L * 1024L, t0.glideDiskBytes)
        assertEquals(48L * 1024L * 1024L, t1.glideDiskBytes)
        assertEquals(64L * 1024L * 1024L, t2.glideDiskBytes)
        assertEquals(100L * 1024L * 1024L, t3.glideDiskBytes)

        assertTrue(t0.glideMemoryBytes < t1.glideMemoryBytes)
        assertTrue(t1.glideMemoryBytes < t2.glideMemoryBytes)
        assertTrue(t2.glideMemoryBytes < t3.glideMemoryBytes)
        assertTrue(t0.glideDiskBytes < t1.glideDiskBytes)
        assertTrue(t1.glideDiskBytes < t2.glideDiskBytes)
        assertTrue(t2.glideDiskBytes < t3.glideDiskBytes)
    }

    @Test
    fun diagnosticsSummaryIncludesOverrideBadge() {
        val auto = snapFor(DeviceTier.T2, autoTier = DeviceTier.T2)
        assertFalse(auto.isOverridden)
        assertFalse(auto.formatDiagnosticsSummary().contains("[OVERRIDE]"))

        val overridden = snapFor(DeviceTier.T0, autoTier = DeviceTier.T2)
        assertTrue(overridden.isOverridden)
        assertTrue(overridden.formatDiagnosticsSummary().contains("tier=T0 [OVERRIDE] (detected=T2)"))
    }

    @Test
    fun specialsS0E0SupportedEndToEnd() {
        assertTrue(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show - S0E0: Pilot", 0, 0))
        assertTrue(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show - S0E1: Special", 0, 1))
        assertTrue(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show - S1E0: Recap", 1, 0))
        assertEquals(0 to 0, SeriesPlaybackSequencer.parseEpisodeFromTitle("Show - S0E0"))
        assertEquals("42_s0e0", SeriesPlaybackSequencer.canonicalEpisodeMediaId(42, 0, 0))

        val s0e1Pos = PlaybackPosition(
            id = "42_s0e1",
            title = "Show - S0E1",
            type = "SERIES",
            positionMs = 60_000L,
            durationMs = 3_600_000L,
            updatedAt = 1_000L,
            streamId = 42,
            season = 0,
            episode = 1
        )
        assertEquals("▶ Resume S0E1", SeriesPlaybackSequencer.formatPlayButtonLabel(s0e1Pos))
    }

    @Test
    fun namedPlaybackErrorsClassifiedAccurately() {
        assertEquals("DTS", DeviceCapabilities.classifyNamedPlaybackError(4001, "DTS audio track unsupported"))
        assertEquals("HEVC 10-bit", DeviceCapabilities.classifyNamedPlaybackError(4001, "video/hevc main10"))
        assertEquals("VP9", DeviceCapabilities.classifyNamedPlaybackError(4001, "vp09 decode error"))
        assertEquals("AV1", DeviceCapabilities.classifyNamedPlaybackError(4001, "av01 unsupported"))
        assertEquals("Dolby Vision", DeviceCapabilities.classifyNamedPlaybackError(4001, "dvhe.05.06"))
        assertEquals("TLS", DeviceCapabilities.classifyNamedPlaybackError(2001, "SSL handshake aborted"))
        assertEquals("Cleartext HTTP", DeviceCapabilities.classifyNamedPlaybackError(2001, "Cleartext HTTP traffic not permitted"))
        assertEquals("HDR", DeviceCapabilities.classifyNamedPlaybackError(4001, "HDR format rejected"))
        assertEquals("DRM", DeviceCapabilities.classifyNamedPlaybackError(6002, "Widevine license error"))
    }
}
