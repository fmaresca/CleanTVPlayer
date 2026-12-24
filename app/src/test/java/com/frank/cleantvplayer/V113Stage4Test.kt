package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.TmdbByokEnricher
import com.frank.cleantvplayer.util.ByokKeyStore
import com.frank.cleantvplayer.util.SubtitleScorer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V113Stage4Test {

    @Test
    fun byokKeyStore_masksKeysSafely() {
        assertEquals("Not set", ByokKeyStore.maskKey(null))
        assertEquals("Not set", ByokKeyStore.maskKey(""))
        assertEquals("••••••", ByokKeyStore.maskKey("123456"))
        assertEquals("••••••9xyz", ByokKeyStore.maskKey("abcdef123456789xyz"))
    }

    @Test
    fun tmdbByokEnricher_enforces6MonthMaxCacheAnd429Backoff() {
        val now = 1_700_000_000_000L
        val fresh = TmdbByokEnricher.TmdbEntry("en-us|test", "ov", null, fetchedAtMs = now - 10_000L)
        val expired = TmdbByokEnricher.TmdbEntry("en-us|old", "ov", null, fetchedAtMs = now - TmdbByokEnricher.MAX_CACHE_TTL_MS - 1L)
        assertTrue(TmdbByokEnricher.isCacheEntryValid(fresh, now))
        assertFalse(TmdbByokEnricher.isCacheEntryValid(expired, now))

        TmdbByokEnricher.recordRateLimit(retryAfterSeconds = 20L, nowMs = now)
        assertTrue(TmdbByokEnricher.isBackedOff(now + 10_000L))
        assertFalse(TmdbByokEnricher.isBackedOff(now + 21_000L))
    }

    @Test
    fun subtitleScorer_prefersThaiAndMatchingEpisodeAndYear() {
        val candidates = listOf(
            SubtitleScorer.SubtitleCandidate("1", "Show.Name.2024.S01E05.1080p.srt", "en"),
            SubtitleScorer.SubtitleCandidate("2", "Show.Name.2024.S01E05.1080p.srt", "th"),
            SubtitleScorer.SubtitleCandidate("3", "Show.Name.2024.S01E09.1080p.srt", "th")
        )
        val ranked = SubtitleScorer.rankCandidates(
            candidates = candidates,
            targetTitle = "Show Name",
            targetYear = 2024,
            targetSeason = 1,
            targetEpisode = 5
        )
        assertEquals("2", ranked.first().id)
        assertEquals("1", ranked[1].id)
        assertEquals("3", ranked.last().id)
    }

    @Test
    fun attributionNotices_presentForTmdbAndSubtitles() {
        assertTrue(TmdbByokEnricher.ATTRIBUTION_NOTICE.contains("TMDB API"))
        assertTrue(SubtitleScorer.ATTRIBUTION_NOTICE.contains("OpenSubtitles"))
    }

    @Test
    fun buildConfig_versionIsAtLeast1502Vc113() {
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())
        assertTrue(BuildConfig.VERSION_CODE >= 113)
    }
}
