package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.M3uParser
import com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V15716MasterPlaylistTest {

    @Test
    fun bundledMasterM3u_parsesCleanlyWithAll11GroupsAndHttpsOnly() {
        val asset = File("src/main/assets/${StreamHealthAndAlternateHelper.MASTER_US_ASSET_NAME}")
        assertTrue("Bundled Master M3U asset must exist at ${asset.absolutePath}", asset.exists())
        val content = asset.readText(Charsets.UTF_8)
        val parsed = M3uParser.parse(
            content,
            sourceUrl = StreamHealthAndAlternateHelper.MASTER_US_PRESET_TAG,
            requireHttps = true
        )
        assertTrue("Expected >= 500 HTTPS streams, got ${parsed.imported.size}", parsed.imported.size >= 500)
        assertTrue(parsed.imported.all { it.streamUrl.startsWith("https://", ignoreCase = true) })
        assertTrue(parsed.imported.all { !it.tvgId.isNullOrBlank() })

        val groups = parsed.imported.map { it.groupTitle }.toSet()
        assertTrue(groups.containsAll(listOf("News", "Business", "Sports", "Movies", "Entertainment", "Documentary", "Kids", "Music", "Lifestyle", "Religious", "General")))
        assertTrue("Expected #EXTVLCOPT headers preserved on streams that have them", parsed.imported.any { !it.userAgent.isNullOrBlank() || !it.httpReferrer.isNullOrBlank() })
    }

    @Test
    fun normalizeTvgId_stripsQualitySuffixesForEpgAndAlternateParity() {
        assertEquals(
            "abcnewslive1.us",
            StreamHealthAndAlternateHelper.normalizeTvgId("ABCNewsLive1.us@SD")
        )
        assertEquals(
            "abcnewslive1.us",
            StreamHealthAndAlternateHelper.normalizeTvgId("ABCNewsLive1.us@HD")
        )
        assertEquals(
            StreamHealthAndAlternateHelper.normalizeTvgId("ESPN.us@720P"),
            StreamHealthAndAlternateHelper.normalizeTvgId("ESPN.us")
        )
    }

    @Test
    fun masterPresetAnd24hStalenessGate_contract() {
        val first = StreamHealthAndAlternateHelper.PRESET_PLAYLISTS.first()
        assertEquals(StreamHealthAndAlternateHelper.MASTER_US_PRESET_LABEL, first.first)
        assertEquals("asset://${StreamHealthAndAlternateHelper.MASTER_US_ASSET_NAME}", first.second)

        val now = 2_000_000_000_000L
        assertTrue("Never refreshed (0L) must be stale", StreamHealthAndAlternateHelper.isMasterRefreshStale(0L, now))
        assertFalse("Fresh (1h ago) must not be stale", StreamHealthAndAlternateHelper.isMasterRefreshStale(now - 3_600_000L, now))
        assertTrue("24h+ old must be stale", StreamHealthAndAlternateHelper.isMasterRefreshStale(now - StreamHealthAndAlternateHelper.MASTER_REFRESH_INTERVAL_MS, now))
    }

    @Test
    fun conditionalFetchResult_represents304NoOp() {
        val notModified = StreamHealthAndAlternateHelper.ConditionalFetchResult(
            code = 304,
            body = "",
            etag = "\"abc123\"",
            lastModified = "Wed, 31 Dec 2026 09:15:00 GMT"
        )
        assertEquals(304, notModified.code)
        assertTrue(notModified.body.isEmpty())
        assertEquals("\"abc123\"", notModified.etag)
    }
}
