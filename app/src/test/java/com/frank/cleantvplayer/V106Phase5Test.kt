package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.EpgTimestampNormalizer
import com.frank.cleantvplayer.data.StationInfoResolver
import com.frank.cleantvplayer.update.AppUpdateChecker
import com.frank.cleantvplayer.update.UpdateConfig
import com.frank.cleantvplayer.update.UpdateManifest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V106Phase5Test {

    @Test
    fun updateManifest_explicitJsonRoundTrip_survivesObfuscation() {
        val original = UpdateManifest(
            schema = 1,
            versionCode = 107,
            versionName = "1.49.48",
            apkUrl = "https://github.com/fmaresca/daotv-releases/releases/download/v1.49.48-vc107/DaoTV-v1.49.48-vc107.apk",
            sha256 = "a".repeat(64),
            sizeBytes = 5_123_456L,
            minSupportedVersionCode = 100,
            mandatory = false,
            publishedAt = "2026-12-22",
            downloaderCode = "12345",
            whatsNew = listOf("Line 1", "Line 2")
        )
        val json = AppUpdateChecker.serializeManifestJson(original)
        assertTrue(json.contains("\"versionCode\":107"))
        assertTrue(json.contains("\"versionName\":\"1.49.48\""))
        assertTrue(json.contains("\"whatsNew\""))

        val parsed = AppUpdateChecker.parseManifestJson(json)
        assertNotNull(parsed)
        assertEquals(original, parsed)
    }

    @Test
    fun updateConfig_warmResumeThrottleIs5Minutes() {
        assertEquals(5L * 60L * 1000L, UpdateConfig.AUTO_CHECK_INTERVAL_MS)
    }

    @Test
    fun stationInfoResolver_resolvesNowNextDescriptionAndGapSemantics() {
        val now = 1_700_001_000_000L
        val pool = listOf(
            Channel(
                streamId = 55,
                name = "ESPN",
                programs = listOf(
                    EpgProgram(id = "p1", title = "SportsCenter", description = "Live highlights", startEpochMs = now - 600_000L, endEpochMs = now + 600_000L),
                    EpgProgram(id = "p2", title = "NFL Live", description = "Analysis", startEpochMs = now + 600_000L, endEpochMs = now + 4_200_000L)
                )
            ),
            Channel(
                streamId = 56,
                name = "HBO",
                programs = listOf(
                    EpgProgram(id = "p3", title = "Evening Movie", description = "Feature film", startEpochMs = now + 1_800_000L, endEpochMs = now + 7_200_000L)
                )
            )
        )

        val active = StationInfoResolver.resolve(Channel(streamId = 55, name = "ESPN HD"), pool, now)
        assertEquals("SportsCenter", active.nowProgram?.title)
        assertEquals("NFL Live", active.nextProgram?.title)
        assertEquals("Live highlights", active.description)
        assertTrue(active.formatBannerLines("ESPN").contains("Now: SportsCenter"))
        assertTrue(active.formatBannerLines("ESPN").contains("Next: NFL Live"))

        val gap = StationInfoResolver.resolve(Channel(streamId = 56, name = "HBO"), pool, now)
        assertNull("Gap must NOT mislabel future program as now", gap.nowProgram)
        assertEquals("Evening Movie", gap.nextProgram?.title)
        assertTrue(gap.formatBannerLines("HBO").contains("Next: Evening Movie"))

        val empty = StationInfoResolver.resolve(Channel(streamId = 999, name = "Unknown"), pool, now)
        assertNull(empty.nowProgram)
        assertNull(empty.nextProgram)
        assertTrue(empty.formatBannerLines("Unknown").contains("Guide unavailable"))
        assertTrue(StationInfoResolver.diagnosticsSummary().contains("resolverHits=2"))
        assertTrue(StationInfoResolver.diagnosticsSummary().contains("resolverMisses=1"))
    }

    @Test
    fun epgTimestampNormalizer_expandedDescKeys() {
        val raw = """
            [{"stream_id":1,"name":"Drama","programs":[{"id":"d1","title":"Big Show","synopsis":"A gripping drama","start":1700000000,"end":1700003600}]}]
        """.trimIndent()
        val parsed = EpgTimestampNormalizer.parseChannelListJson(raw)
        assertEquals("A gripping drama", parsed[0].programs[0].description)
    }
}
