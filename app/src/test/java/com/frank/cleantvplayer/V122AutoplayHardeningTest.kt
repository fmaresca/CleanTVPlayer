package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.ListSeason
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.SeriesDetailsCache
import com.frank.cleantvplayer.data.SeriesSeason
import com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V122AutoplayHardeningTest {

    private fun ep(s: Int, e: Int, url: String? = "https://example.com/s${s}e${e}.mp4", runtime: String? = "45:00") =
        EpisodeDetail(name = "Ep $s-$e", season = s, episodeNumber = e, hd = url, runtime = runtime)

    @Test
    fun successorResolver_fullTruthTable() {
        val details = ListSeason(
            seasons = listOf(
                // Deliberately shuffled with Specials S0 first to verify regular-first ordering
                SeriesSeason(0, listOf(ep(0, 1), ep(0, 2))),
                SeriesSeason(3, listOf(ep(3, 0), ep(3, 1))),
                SeriesSeason(1, listOf(ep(1, 1), ep(1, 3), ep(1, 9), ep(1, 10)))
            )
        )
        // Normal & gap episode
        assertEquals(3, SeriesPlaybackSequencer.findNextEpisode(details, 1, 1)?.episodeNumber)
        // Multi-digit numeric sort (9 -> 10, not lexicographic)
        assertEquals(10, SeriesPlaybackSequencer.findNextEpisode(details, 1, 9)?.episodeNumber)
        // Gap season (S1 -> S3) + SxE0
        val afterS1 = SeriesPlaybackSequencer.findNextEpisode(details, 1, 10)
        assertEquals(3, afterS1?.season)
        assertEquals(0, afterS1?.episodeNumber)
        // Regular seasons first, Specials last (S3E1 -> S0E1)
        val afterS3 = SeriesPlaybackSequencer.findNextEpisode(details, 3, 1)
        assertEquals(0, afterS3?.season)
        assertEquals(1, afterS3?.episodeNumber)
        // Finale -> null (no wrap to S1E1)
        assertNull(SeriesPlaybackSequencer.findNextEpisode(details, 0, 2))
        // Exact missing -> strictly greater
        assertEquals(3, SeriesPlaybackSequencer.findNextEpisode(details, 1, 2)?.episodeNumber)
        // Empty seasons
        assertNull(SeriesPlaybackSequencer.findNextEpisode(ListSeason(seasons = emptyList()), 1, 1))
    }

    @Test
    fun duplicateEpisodeNumbers_preferPlayableUrlThenLongestDuration() {
        val details = ListSeason(
            seasons = listOf(
                SeriesSeason(
                    1,
                    listOf(
                        ep(1, 1, url = null, runtime = "60:00"),
                        ep(1, 1, url = "https://example.com/short.mp4", runtime = "20:00"),
                        ep(1, 1, url = "https://example.com/long.mp4", runtime = "48:00")
                    )
                )
            )
        )
        val sorted = SeriesPlaybackSequencer.sortedSeasons(details)
        assertEquals(1, sorted.size)
        assertEquals(1, sorted[0].episodes.size)
        assertEquals("https://example.com/long.mp4", sorted[0].episodes[0].hd)
    }

    @Test
    fun formatPlayButtonLabel_matchesExactTargetIncludingWatchedFinale() {
        val details = ListSeason(
            seasons = listOf(
                SeriesSeason(1, listOf(ep(1, 1), ep(1, 2))),
                SeriesSeason(2, listOf(ep(2, 10)))
            )
        )
        assertEquals("▶ Play S1E1", SeriesPlaybackSequencer.formatPlayButtonLabel(null, details))

        val partial = PlaybackPosition("10_s1e2", "Show", "SERIES", 120_000L, 600_000L, 100L, streamId = 10, season = 1, episode = 2)
        assertEquals("▶ Resume S1E2", SeriesPlaybackSequencer.formatPlayButtonLabel(partial, details))

        val upNext = PlaybackPosition("10_s2e10", "Show", "SERIES", 0L, 600_000L, 200L, streamId = 10, season = 2, episode = 10, isUpNext = true)
        assertEquals("▶ Play Next: S2E10", SeriesPlaybackSequencer.formatPlayButtonLabel(upNext, details))

        val watchedWithNext = PlaybackPosition("10_s1e1", "Show", "SERIES", 0L, 600_000L, 300L, streamId = 10, isWatched = true, season = 1, episode = 1)
        assertEquals("▶ Play Next: S1E2", SeriesPlaybackSequencer.formatPlayButtonLabel(watchedWithNext, details))

        val watchedFinale = PlaybackPosition("10_s2e10", "Show", "SERIES", 0L, 600_000L, 400L, streamId = 10, isWatched = true, season = 2, episode = 10)
        assertEquals("▶ Replay S2E10", SeriesPlaybackSequencer.formatPlayButtonLabel(watchedFinale, details))
    }

    @Test
    fun titleParser_avoidsResolutionsAndDetectsSpecialsSuspect11() {
        assertNull(SeriesPlaybackSequencer.parseEpisodeFromTitle("Movie 1920x1080 BluRay"))
        assertNull(SeriesPlaybackSequencer.parseEpisodeFromTitle("Clip 16x9 HD"))
        assertEquals(2 to 14, SeriesPlaybackSequencer.parseEpisodeFromTitle("show s02e14 finale"))
        assertTrue(SeriesPlaybackSequencer.isSuspectDefaultS1E1("Show - S0E1: Special", 1, 1))
        assertFalse(SeriesPlaybackSequencer.isSuspectDefaultS1E1("Show - S1E1: Pilot", 1, 1))
    }

    @Test
    fun seriesDetailsCache_respectsTtlAndStaleFallback() {
        SeriesDetailsCache.clearMemoryForTest()
        val data = ListSeason(seasons = listOf(SeriesSeason(1, listOf(ep(1, 1)))))
        val t0 = 1_000_000L
        SeriesDetailsCache.put(null, streamId = 77, details = data, nowMs = t0)

        assertNotNull(SeriesDetailsCache.get(null, streamId = 77, nowMs = t0 + 1_000L))
        assertNull(SeriesDetailsCache.get(null, streamId = 77, nowMs = t0 + SeriesDetailsCache.CACHE_TTL_MS + 1L))
        assertNotNull(SeriesDetailsCache.getAllowStale(null, streamId = 77, nowMs = t0 + SeriesDetailsCache.CACHE_TTL_MS + 1L))
    }
}
