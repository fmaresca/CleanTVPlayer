package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.EpgSanitizer
import com.frank.cleantvplayer.data.EpgTimestampNormalizer
import com.frank.cleantvplayer.data.Schedule
import com.frank.cleantvplayer.util.BugReportHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V101EpgAndBugReportTest {

    @Test
    fun parseEpochMs_handlesSecondsMsStringsIsoSqlXmltv() {
        val sec = 1_700_000_000L
        assertEquals(sec * 1000L, EpgTimestampNormalizer.parseEpochMs(sec.toString()))
        assertEquals(sec * 1000L, EpgTimestampNormalizer.parseEpochMs((sec * 1000L).toString()))
        assertTrue(EpgTimestampNormalizer.parseEpochMs("2026-12-21T12:00:00Z") > 0L)
        assertTrue(EpgTimestampNormalizer.parseEpochMs("2026-12-21 12:00:00") > 0L)
        assertTrue(EpgTimestampNormalizer.parseEpochMs("20261221120000 +0000") > 0L)
        assertEquals(0L, EpgTimestampNormalizer.parseEpochMs("null"))
        assertEquals(0L, EpgTimestampNormalizer.parseEpochMs(""))
    }

    @Test
    fun parseChannelListJson_handlesWrappedObjectsAndSchedules() {
        val wrapped = """
            {
              "data": [
                {
                  "stream_id": 42,
                  "name": "News One",
                  "channel_id": "NEWS1",
                  "schedules": [
                    {"id": "p1", "name": "Morning Report", "timestart": 1700000000, "timeend": 1700003600}
                  ],
                  "schedule": [
                    {"id": "p1", "title": "Morning Report", "start": 1700000000, "end": 1700003600},
                    {"id": "p2", "title": "Midday Live", "start": "2026-12-21 12:00:00", "end": "2026-12-21 13:00:00"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val channels = EpgTimestampNormalizer.parseChannelListJson(wrapped)
        assertEquals(1, channels.size)
        assertEquals(42, channels[0].streamId)
        // ID-based dedupe should collapse the duplicate p1 across schedules + schedule
        assertEquals(2, channels[0].programs.size)
        assertEquals(1_700_000_000_000L, channels[0].programs[0].startEpochMs)
    }

    @Test
    fun channelAllRawPrograms_unifiesProgramsAndSchedules() {
        val ch = Channel(
            streamId = 7,
            name = "Sports HD",
            programs = listOf(EpgProgram(id = "a", title = "Show A", startEpochMs = 1_700_000_000_000L, endEpochMs = 1_700_003_600_000L)),
            schedules = listOf(Schedule(name = "Show B", timestart = "1700003600", timeend = "1700007200"))
        )
        val combined = ch.allRawPrograms()
        assertEquals(2, combined.size)
        assertEquals("Show A", combined[0].title)
        assertEquals("Show B", combined[1].title)
        assertEquals(1_700_003_600_000L, combined[1].startEpochMs)
    }

    @Test
    fun currentProgram_returnsOnlyCoveringWindow_neverStaleFirst() {
        val now = 1_700_001_000_000L
        val chActive = Channel(
            streamId = 1,
            name = "Active",
            programs = listOf(EpgProgram(id = "1", title = "Live Now", startEpochMs = now - 60_000L, endEpochMs = now + 60_000L))
        )
        assertNotNull(EpgSanitizer.currentProgram(chActive, now))

        val chFuture = Channel(
            streamId = 2,
            name = "Future",
            programs = listOf(EpgProgram(id = "2", title = "Later", startEpochMs = now + 3_600_000L, endEpochMs = now + 7_200_000L))
        )
        assertNull(EpgSanitizer.currentProgram(chFuture, now))
    }

    @Test
    fun mergeDatedPrograms_matchesByNormalizedNameFallback() {
        val base = listOf(Channel(streamId = 0, name = "Demo Channel", channelId = null))
        val dated = listOf(
            listOf(
                Channel(
                    streamId = 0,
                    name = "  demo channel  ",
                    programs = listOf(
                        EpgProgram(id = "x1", title = "Prime Time", startEpochMs = 1_700_000_000_000L, endEpochMs = 1_700_003_600_000L)
                    )
                )
            )
        )
        val merged = EpgCategoryHelper.mergeDatedPrograms(base, dated)
        assertEquals(1, merged[0].programs.size)
        assertEquals("Prime Time", merged[0].programs[0].title)
    }

    @Test
    fun bugReport_rateLimitAndBotGuardAndDiagnosticsFirstTrimming() {
        val now = 10_000_000L
        val fourRecent = listOf(now - 1000, now - 2000, now - 3000, now - 4000)
        assertFalse(BugReportHelper.isRateLimited(fourRecent, now))
        val fiveRecent = fourRecent + (now - 5000)
        assertTrue(BugReportHelper.isRateLimited(fiveRecent, now))
        val expiredPlusFour = listOf(now - 4_000_000L) + fourRecent
        assertFalse(BugReportHelper.isRateLimited(expiredPlusFour, now))
        assertEquals(4, BugReportHelper.pruneTimestamps(expiredPlusFour, now).size)

        val uncfg = BugReportHelper.sendViaBotApi("", "", "hello")
        assertFalse(uncfg.ok)
        assertEquals("not_configured", uncfg.errorLabel)

        val longDiag = (1..250).joinToString("\n") { "diag line $it: HTTP 200 items=10" }
        val desc = "Live TV EPG was blank on CBS"
        val payload = BugReportHelper.buildBotApiPayload(
            issueType = "Live TV/EPG",
            versionName = "1.49.42",
            versionCode = 101L,
            buildDate = "2026-12-21",
            deviceLabel = "ONN 4K Pro",
            androidRelease = "14",
            sdkInt = 34,
            formFactor = "TV",
            screenContext = "Live TV",
            userDescription = desc,
            includeDiagnostics = true,
            rawDiagnostics = longDiag
        )
        assertTrue(payload.length <= BugReportHelper.MAX_BOT_MESSAGE_CHARS)
        assertTrue(payload.contains(desc))
        assertTrue(payload.endsWith(BugReportHelper.TRUNCATION_NOTICE))
    }
}
