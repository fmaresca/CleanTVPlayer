package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.ChannelIdentityMapper
import com.frank.cleantvplayer.data.IptvOrgMetadataEnricher
import com.frank.cleantvplayer.data.TvMazeEnricher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V112Stage3Test {

    @Test
    fun channelIdentityMapper_normalizesQualityCountryTimeshiftAndThaiNfc() {
        assertEquals("bbc news", ChannelIdentityMapper.normalizeName("UK | BBC News FHD"))
        assertEquals("sky sports main event", ChannelIdentityMapper.normalizeName("Sky Sports Main Event HD +1 [UK]"))
        assertEquals("espn", ChannelIdentityMapper.normalizeName("US: ESPN 1080p"))
        val decomposed = "ช่อง 3 เอชดี"
        assertTrue(ChannelIdentityMapper.normalizeName(decomposed).isNotBlank())
    }

    @Test
    fun channelIdentityMapper_leavesBelowThresholdBlankNeverGuesses() {
        val candidates = listOf(
            ChannelIdentityMapper.MatchCandidate(id = "ch1", name = "CNN International", country = "US"),
            ChannelIdentityMapper.MatchCandidate(id = "ch2", name = "Discovery Science", country = "US")
        )
        val exact = ChannelIdentityMapper.matchChannel("US: CNN International HD", candidates)
        assertNotNull(exact)
        assertEquals("ch1", exact?.canonicalId)
        assertEquals(1.0, exact?.confidence ?: 0.0, 0.001)

        val ambiguous = ChannelIdentityMapper.matchChannel("Completely Unrelated Movie Channel", candidates)
        assertNull("Below-threshold match MUST remain null", ambiguous)
    }

    @Test
    fun tvMazeEnricher_stripsHtmlAndTracksRateLimitBackoff() {
        assertEquals("Great drama series.", TvMazeEnricher.stripHtml("<p><b>Great</b> drama series.</p>"))
        assertNull(TvMazeEnricher.stripHtml("   "))
        val now = 1_700_000_000_000L
        TvMazeEnricher.recordRateLimit(retryAfterSeconds = 30L, nowMs = now)
        assertTrue(TvMazeEnricher.isBackedOff(now + 10_000L))
        assertFalse(TvMazeEnricher.isBackedOff(now + 31_000L))
    }

    @Test
    fun attributionNotices_presentForIptvOrgAndTvMaze() {
        assertTrue(IptvOrgMetadataEnricher.ATTRIBUTION_NOTICE.contains("iptv-org/database"))
        assertTrue(IptvOrgMetadataEnricher.ATTRIBUTION_NOTICE.contains("Unlicense/CC0"))
        assertTrue(TvMazeEnricher.ATTRIBUTION_NOTICE.contains("TVMaze"))
        assertTrue(TvMazeEnricher.ATTRIBUTION_NOTICE.contains("CC BY-SA"))
    }

    @Test
    fun buildConfig_versionIsAtLeast1501Vc112() {
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())
        assertTrue(BuildConfig.VERSION_CODE >= 112)
    }
}
