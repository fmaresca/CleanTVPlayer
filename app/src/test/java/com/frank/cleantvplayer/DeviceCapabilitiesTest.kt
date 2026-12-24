package com.frank.cleantvplayer

import com.frank.cleantvplayer.util.DeviceCapabilities
import com.frank.cleantvplayer.util.DeviceCapabilitiesSnapshot
import com.frank.cleantvplayer.util.DeviceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceCapabilitiesTest {

    @Test
    fun classifyTier_matchesHardwareMatrixAndManualOverride() {
        // T0: Fire TV Stick Lite / 1 GB / 720p UI
        assertEquals(DeviceTier.T0, DeviceCapabilities.classifyTier(isTv = true, isLowRam = true, memoryClassMb = 128, uiWidthPx = 1280))
        // T1: Fire TV Stick 4K 1st-gen / 1.5 GB lowRam
        assertEquals(DeviceTier.T1, DeviceCapabilities.classifyTier(isTv = true, isLowRam = true, memoryClassMb = 192, uiWidthPx = 1920))
        // T2: ONN 4K Pro / Fire TV 4K Max (>= 2 GB TV)
        assertEquals(DeviceTier.T2, DeviceCapabilities.classifyTier(isTv = true, isLowRam = false, memoryClassMb = 256, uiWidthPx = 1920))
        // T3: Phone / Tablet
        assertEquals(DeviceTier.T3, DeviceCapabilities.classifyTier(isTv = false, isLowRam = false, memoryClassMb = 512, uiWidthPx = 1080))
        // Manual override always wins
        assertEquals(DeviceTier.T0, DeviceCapabilities.classifyTier(isTv = true, isLowRam = false, memoryClassMb = 256, uiWidthPx = 1920, manualOverrideKey = "t0"))
        assertEquals(DeviceTier.T2, DeviceCapabilities.classifyTier(isTv = true, isLowRam = true, memoryClassMb = 128, uiWidthPx = 1280, manualOverrideKey = "t2"))
    }

    @Test
    fun tierBudgets_preserveT2AndT3ByteIdenticalToVc117() {
        fun snap(tier: DeviceTier) = DeviceCapabilitiesSnapshot(
            tier = tier,
            autoDetectedTier = tier,
            isTv = tier != DeviceTier.T3,
            isFireTv = tier == DeviceTier.T0 || tier == DeviceTier.T1,
            isLowRam = tier == DeviceTier.T0 || tier == DeviceTier.T1,
            memoryClassMb = 128,
            sdkInt = 28,
            uiWidthPx = 1920,
            uiHeightPx = 1080,
            hasSpeechRecognizer = tier == DeviceTier.T2 || tier == DeviceTier.T3,
            hasPip = true,
            supportsHevc = true,
            supportsVp9 = true,
            supportsAv1 = false,
            supportsTunneledPlayback = false,
            supportedHdrTypes = emptyList(),
            widevineSecurityLevel = "L1",
            hasThaiGlyphs = true
        )

        val t0 = snap(DeviceTier.T0)
        assertFalse(t0.allowsMultiview)
        assertEquals(16L * 1024L * 1024L, t0.glideMemoryBytes)
        assertEquals(32L * 1024L * 1024L, t0.glideDiskBytes)
        assertEquals("720p", t0.defaultAbrCapKey)
        assertEquals(0, t0.epgPreviewMaxHeightPx)

        val t1 = snap(DeviceTier.T1)
        assertTrue(t1.allowsMultiview)
        assertEquals(24L * 1024L * 1024L, t1.glideMemoryBytes)
        assertEquals(48L * 1024L * 1024L, t1.glideDiskBytes)
        assertEquals("1080p", t1.defaultAbrCapKey)
        assertEquals(480, t1.epgPreviewMaxHeightPx)

        val t2 = snap(DeviceTier.T2)
        assertTrue(t2.allowsMultiview)
        assertEquals(32L * 1024L * 1024L, t2.glideMemoryBytes)
        assertEquals(64L * 1024L * 1024L, t2.glideDiskBytes)
        assertEquals("auto", t2.defaultAbrCapKey)

        val t3 = snap(DeviceTier.T3)
        assertEquals(48L * 1024L * 1024L, t3.glideMemoryBytes)
        assertEquals(100L * 1024L * 1024L, t3.glideDiskBytes)
        assertEquals("auto", t3.defaultAbrCapKey)

        // Diagnostics contains no secrets or stream titles
        val diag = t2.formatDiagnosticsSummary("TLS")
        assertTrue(diag.contains("tier=T2"))
        assertTrue(diag.contains("lastErr=TLS"))
        assertFalse(diag.contains("api_key", ignoreCase = true))
        assertFalse(diag.contains("token", ignoreCase = true))
    }

    @Test
    fun classifyNamedPlaybackError_returnsDistinctLabels() {
        assertEquals("Cleartext HTTP", DeviceCapabilities.classifyNamedPlaybackError(2001, "Cleartext HTTP traffic not permitted"))
        assertEquals("TLS", DeviceCapabilities.classifyNamedPlaybackError(2001, "SSLHandshakeException: trust anchor not found"))
        assertEquals("Dolby Vision", DeviceCapabilities.classifyNamedPlaybackError(4003, "Codec dvhe.05.06 unsupported"))
        assertEquals("AV1", DeviceCapabilities.classifyNamedPlaybackError(4003, "video/av01 decoder init failed"))
        assertEquals("VP9", DeviceCapabilities.classifyNamedPlaybackError(4003, "VP9 profile unsupported"))
        assertEquals("HEVC 10-bit", DeviceCapabilities.classifyNamedPlaybackError(4003, "HEVC Main10 unsupported"))
        assertEquals("DTS", DeviceCapabilities.classifyNamedPlaybackError(4003, "DTS audio track unsupported"))
        assertEquals("DRM", DeviceCapabilities.classifyNamedPlaybackError(6004, "License acquisition failed"))
        assertNull(DeviceCapabilities.classifyNamedPlaybackError(2001, "Socket timeout"))
    }
}
