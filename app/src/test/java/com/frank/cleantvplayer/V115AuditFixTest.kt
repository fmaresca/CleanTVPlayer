package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.ChannelIdentityMapper
import com.frank.cleantvplayer.data.IptvOrgMetadataEnricher
import com.frank.cleantvplayer.data.TmdbByokEnricher
import com.frank.cleantvplayer.data.TvMazeEnricher
import com.frank.cleantvplayer.util.LocalCrashCapture
import com.frank.cleantvplayer.util.SubtitleScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V115AuditFixTest {

    @Test
    fun buildConfig_versionIsValid() {
        assertEquals("1.53.0", BuildConfig.VERSION_NAME)
        assertEquals(121, BuildConfig.VERSION_CODE)
    }

    @Test
    fun tmdbByokEnricher_usesBearerForV4TokenAndQueryForV3Key() {
        val v3 = TmdbByokEnricher.buildRequest("Matrix", "en-US", "v3_demo_key_123")
        assertNotNull(v3)
        assertEquals("v3_demo_key_123", v3?.url?.queryParameter("api_key"))
        assertNull(v3?.header("Authorization"))

        val v4Token = "eyJhbGciOiJIUzI1NiJ9.dummy_payload.dummy_sig"
        val v4 = TmdbByokEnricher.buildRequest("Matrix", "th-TH", v4Token)
        assertNotNull(v4)
        assertNull("v4 JWT must NOT be placed in api_key query param", v4?.url?.queryParameter("api_key"))
        assertEquals("Bearer $v4Token", v4?.header("Authorization"))
    }

    @Test
    fun enricherCacheCapsAndPersisted429BackoffConfigured() {
        assertEquals(200, TmdbByokEnricher.MAX_CACHE_ENTRIES)
        assertEquals(200, TvMazeEnricher.MAX_CACHE_ENTRIES)
        assertEquals(3000, IptvOrgMetadataEnricher.MAX_CACHE_ENTRIES)
        val now = 1_700_000_000_000L
        TmdbByokEnricher.recordRateLimit(retryAfterSeconds = 15L, nowMs = now, context = null)
        assertTrue(TmdbByokEnricher.isBackedOff(now + 10_000L))
        assertFalse(TmdbByokEnricher.isBackedOff(now + 16_000L))
    }

    @Test
    fun channelIdentityMapper_normalizesAndMatchesWithoutGuessing() {
        assertEquals("cnn", ChannelIdentityMapper.normalizeName("US: CNN FHD +1"))
        val candidates = listOf(ChannelIdentityMapper.MatchCandidate("cnn_us", "CNN", "US"))
        val hit = ChannelIdentityMapper.matchChannel("CNN HD", candidates)
        assertNotNull(hit)
        assertEquals("cnn_us", hit?.canonicalId)
        assertNull(ChannelIdentityMapper.matchChannel("Totally Different Show Network", candidates))
    }

    @Test
    fun localCrashCapture_scrubsCredentials() {
        val scrubbed = LocalCrashCapture.formatAndScrubCrash(
            "worker",
            IllegalStateException("GET https://provider.example/4/epgjson.php?token=supersecret9999")
        )
        assertFalse(scrubbed.contains("supersecret9999"))
        assertTrue(scrubbed.contains("Thread: worker"))
    }

    @Test
    fun subtitleScorer_prefersThaiAndMatchingEpisode() {
        val ranked = SubtitleScorer.rankCandidates(
            listOf(
                SubtitleScorer.SubtitleCandidate("en_ok", "Demo.S01E02.srt", "en"),
                SubtitleScorer.SubtitleCandidate("th_ok", "Demo.S01E02.srt", "th"),
                SubtitleScorer.SubtitleCandidate("th_bad", "Demo.S01E09.srt", "th")
            ),
            targetTitle = "Demo",
            targetSeason = 1,
            targetEpisode = 2
        )
        assertEquals("th_ok", ranked.first().id)
        assertEquals("th_bad", ranked.last().id)
    }

    @Test
    fun iptvOrgCountriesAndYesterdayColdLoadGate() {
        assertEquals(setOf("TH", "US"), IptvOrgMetadataEnricher.ALLOWED_COUNTRIES)
        assertTrue(com.frank.cleantvplayer.data.EpgCategoryHelper.shouldFetchYesterday(hourOfDay = 14, coldCacheOrEmptyNow = true))
        assertFalse(com.frank.cleantvplayer.data.EpgCategoryHelper.shouldFetchYesterday(hourOfDay = 14, coldCacheOrEmptyNow = false))
    }
}
