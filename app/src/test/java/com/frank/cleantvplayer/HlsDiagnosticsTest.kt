package com.frank.cleantvplayer

import com.frank.cleantvplayer.util.HlsDiagnosticsHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsDiagnosticsTest {

    @Test
    fun testBaselineProbesThresholdAssessment() {
        val probes = HlsDiagnosticsHelper.baselineProbes
        assertTrue("Probes list should not be empty", probes.isNotEmpty())

        val abcNews = probes.first { it.channelName.contains("ABC News (Australia)") }
        assertEquals(60.0, abcNews.totalWindowSec, 0.01)
        assertFalse(abcNews.isSeekable)
        assertTrue(abcNews.assessment.contains("FAIL"))

        val alJazeera = probes.first { it.channelName.contains("Al Jazeera") }
        assertEquals(42.0, alJazeera.totalWindowSec, 0.01)
        assertFalse(alJazeera.isSeekable)
        assertTrue(alJazeera.assessment.contains("FAIL"))

        val alArabiya = probes.first { it.channelName.contains("Al Arabiya") }
        assertTrue(alArabiya.totalWindowSec >= 120.0)
        assertTrue(alArabiya.isSeekable)
        assertTrue(alArabiya.assessment.contains("PASS"))
    }

    @Test
    fun testDiagnosticsReportContents() {
        val report = HlsDiagnosticsHelper.getDiagnosticsReport()
        assertTrue(report.contains("HLS Sliding Window Diagnostics (Timeshift F6)"))
        assertTrue(report.contains(">= 120s (2 minutes)"))
        assertTrue(report.contains("Provider API Catch-up Probe (F7)"))
        assertTrue(report.contains("0 replay/catch-up stream endpoints found"))
        assertTrue(report.contains("DROPPED"))
    }
}
