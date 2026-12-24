package com.frank.cleantvplayer

import com.frank.cleantvplayer.ui.PlaybackDeepLinkActivity
import com.frank.cleantvplayer.update.AppUpdateChecker
import com.frank.cleantvplayer.util.DeviceCapabilities
import com.frank.cleantvplayer.util.DeviceCapabilitiesSnapshot
import com.frank.cleantvplayer.util.DeviceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V120PolishTest {

    @Test
    fun deepLinkParser_allowsSpecialsS0E0() {
        val parsed = PlaybackDeepLinkActivity.parseDeepLinkParams(
            scheme = "daotv",
            host = "playback",
            params = mapOf(
                "streamId" to "99",
                "mediaType" to "SERIES",
                "title" to "Show - S0E0: Special",
                "season" to "0",
                "episode" to "0"
            )
        )
        assertNotNull(parsed)
        assertEquals(0, parsed!!.season)
        assertEquals(0, parsed.episode)
    }

    @Test
    fun deviceTierClassifier_totalRam1024WithoutLowRamFlagIsT0() {
        assertEquals(
            DeviceTier.T0,
            DeviceCapabilities.classifyTier(
                isTv = true,
                isLowRam = false,
                memoryClassMb = 256,
                uiWidthPx = 1920,
                totalRamMb = 1024L
            )
        )
    }

    @Test
    fun diagnosticsSummary_includesRawHardwareInputs() {
        val snap = DeviceCapabilitiesSnapshot(
            tier = DeviceTier.T2,
            autoDetectedTier = DeviceTier.T2,
            isTv = true,
            isFireTv = false,
            isLowRam = false,
            memoryClassMb = 256,
            totalRamMb = 4096L,
            sdkInt = 31,
            uiWidthPx = 1920,
            uiHeightPx = 1080,
            hasSpeechRecognizer = true,
            hasPip = false,
            supportsHevc = true,
            supportsVp9 = true,
            supportsAv1 = false,
            supportsTunneledPlayback = false,
            supportedHdrTypes = emptyList(),
            widevineSecurityLevel = "L1",
            hasThaiGlyphs = true
        )
        val diag = snap.formatDiagnosticsSummary()
        assertTrue(diag.contains("ram=256MB"))
        assertTrue(diag.contains("total=4096MB"))
        assertTrue(diag.contains("lowRam=false"))
        assertTrue(diag.contains("ui=1920x1080"))
    }

    @Test
    fun updaterFreeSpacePrecheck_enforcesFloorAndDoubleSize() {
        val mb = 1024L * 1024L
        assertEquals(25L * mb, AppUpdateChecker.requiredDownloadBytes(5L * mb))
        assertEquals(30L * mb, AppUpdateChecker.requiredDownloadBytes(15L * mb))
        assertFalse(AppUpdateChecker.hasEnoughDownloadSpace(20L * mb, 5L * mb))
        assertTrue(AppUpdateChecker.hasEnoughDownloadSpace(25L * mb, 5L * mb))
        assertFalse(AppUpdateChecker.hasEnoughDownloadSpace(29L * mb, 15L * mb))
        assertTrue(AppUpdateChecker.hasEnoughDownloadSpace(30L * mb, 15L * mb))
    }
}
