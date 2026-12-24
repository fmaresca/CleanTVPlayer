package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.update.AppUpdateChecker
import com.frank.cleantvplayer.update.UpdateManifest
import com.frank.cleantvplayer.util.BugReportHelper
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V104Phase3Test {

    private fun sampleManifest(vc: Int = 105, mandatory: Boolean = false, minSupported: Int = 0) = UpdateManifest(
        schema = 1,
        versionCode = vc,
        versionName = "1.49.46",
        apkUrl = "https://github.com/fmaresca/daotv-releases/releases/download/v1.49.46-vc$vc/app.apk",
        sha256 = "0".repeat(64),
        sizeBytes = 5_000_000L,
        minSupportedVersionCode = minSupported,
        mandatory = mandatory,
        publishedAt = "2026-12-22",
        downloaderCode = "",
        whatsNew = listOf("Fix")
    )

    @Test
    fun updateChecker_laterSnooze_respectsManualBypassExpiryNewVersionAndMandatory() {
        val now = 10_000_000L
        val until = now + AppUpdateChecker.LATER_SNOOZE_MS
        val normal = sampleManifest(vc = 105, mandatory = false)

        // Snoozed on auto-check within 24h window
        assertTrue(AppUpdateChecker.isSnoozedByLater(normal, 104, 105, until, now + 1_000L, manual = false))
        // Manual check always bypasses snooze
        assertFalse(AppUpdateChecker.isSnoozedByLater(normal, 104, 105, until, now + 1_000L, manual = true))
        // Expired snooze re-prompts
        assertFalse(AppUpdateChecker.isSnoozedByLater(normal, 104, 105, until, until + 1_000L, manual = false))
        // Newer versionCode overrides snooze for older versionCode
        assertFalse(AppUpdateChecker.isSnoozedByLater(sampleManifest(vc = 106), 104, 105, until, now + 1_000L, manual = false))
        // Mandatory update never snoozes
        assertFalse(AppUpdateChecker.isSnoozedByLater(sampleManifest(vc = 105, mandatory = true), 104, 105, until, now + 1_000L, manual = false))
        // Below minSupportedVersionCode never snoozes
        assertFalse(AppUpdateChecker.isSnoozedByLater(sampleManifest(vc = 105, minSupported = 105), 104, 105, until, now + 1_000L, manual = false))
    }

    @Test
    fun epgCategoryHelper_zeroProgramsDoesNotMarkLoaded_andDiagnosticsIncludesSourceAndAge() {
        val now = 2_000_000_000L
        val today = "2026-12-22"
        EpgCategoryHelper.markEpgLoaded(now, today, totalPrograms = 10, coveringNow = 3)
        val diag = EpgCategoryHelper.formatDiagnosticsSummary(now + 120_000L)
        assertTrue(diag.contains("source="))
        assertTrue(diag.contains("age=2m"))
        assertTrue(diag.contains("programs=10"))
        assertTrue(diag.contains("coveringNow=3"))

        // Calling markEpgLoaded with totalPrograms = 0 must NOT overwrite healthy state
        EpgCategoryHelper.markEpgLoaded(now + 5000L, today, totalPrograms = 0, coveringNow = 0)
        val afterZero = EpgCategoryHelper.formatDiagnosticsSummary(now + 120_000L)
        assertTrue(afterZero.contains("programs=10"))
    }

    @Test
    fun bugReportHelper_clearPendingVoiceTarget_releasesWeakRef() {
        BugReportHelper.clearPendingVoiceTarget()
        assertFalse(BugReportHelper.hasPendingVoiceTarget())
    }
}
