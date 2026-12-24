package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.StationInfoResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V110Stage1Test {

    @Test
    fun shouldFetchYesterday_fetchesOnColdCacheOrEmptyNowAfter0400() {
        assertTrue(EpgCategoryHelper.shouldFetchYesterday(hourOfDay = 0, coldCacheOrEmptyNow = false))
        assertTrue(EpgCategoryHelper.shouldFetchYesterday(hourOfDay = 3, coldCacheOrEmptyNow = false))
        assertFalse(EpgCategoryHelper.shouldFetchYesterday(hourOfDay = 12, coldCacheOrEmptyNow = false))
        // Post-04:00 cold cache or empty Now MUST still fetch yesterday
        assertTrue(EpgCategoryHelper.shouldFetchYesterday(hourOfDay = 12, coldCacheOrEmptyNow = true))
        assertTrue(EpgCategoryHelper.shouldFetchYesterday(hourOfDay = 22, coldCacheOrEmptyNow = true))
    }

    @Test
    fun stationInfoResolver_gapShowsNextNeverFalseGuideUnavailable() {
        val now = 1_700_005_000_000L
        val pool = listOf(
            Channel(
                streamId = 700,
                name = "CNN",
                programs = listOf(
                    EpgProgram(
                        id = "n1",
                        title = "Evening News",
                        description = "Top stories",
                        startEpochMs = now + 900_000L,
                        endEpochMs = now + 4_500_000L
                    )
                )
            )
        )
        val info = StationInfoResolver.resolve(Channel(streamId = 700, name = "CNN"), cachedPool = pool, nowMs = now)
        assertNull(info.nowProgram)
        assertNotNull(info.nextProgram)
        assertEquals("Evening News", info.nextProgram?.title)
        val banner = info.formatBannerLines("CNN", "")
        assertTrue(banner.contains("Next: Evening News"))
        assertFalse(banner.contains("Guide unavailable"))
    }

    @Test
    fun stationInfoResolver_noProgramsShowsGuideUnavailable() {
        val now = 1_700_005_000_000L
        val pool = listOf(Channel(streamId = 701, name = "Empty CH", programs = emptyList()))
        val info = StationInfoResolver.resolve(Channel(streamId = 701, name = "Empty CH"), cachedPool = pool, nowMs = now)
        assertNull(info.nowProgram)
        assertNull(info.nextProgram)
        assertTrue(info.formatBannerLines("Empty CH", "").contains("Guide unavailable"))
    }

    @Test
    fun authOriginMatch_legacyBlankOriginAllowedAndNormalized() {
        assertTrue(AuthRepository.isOriginMatch(null, "https://example.com:443"))
        assertTrue(AuthRepository.isOriginMatch("", "https://example.com:443"))
        assertTrue(AuthRepository.isOriginMatch("https://EXAMPLE.com:443", "https://example.com:443"))
        assertFalse(AuthRepository.isOriginMatch("https://other.com:443", "https://example.com:443"))
        assertEquals("https://example.com:443", AuthRepository.originOf("https://Example.COM/api"))
    }

    @Test
    fun buildConfig_versionIsPopulated() {
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())
        assertTrue(BuildConfig.VERSION_CODE >= 110)
    }
}
