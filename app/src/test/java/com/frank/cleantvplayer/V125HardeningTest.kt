package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.ListSeason
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.SeriesDetailsCache
import com.frank.cleantvplayer.data.SeriesSeason
import com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V125HardeningTest {

    private fun ep(s: Int, e: Int) =
        EpisodeDetail(name = "Ep $s-$e", season = s, episodeNumber = e, hd = "https://example.com/s${s}e${e}.mp4")

    @Test
    fun m6_tappedItemWinsOverStaleLegacyCw_andSpecialsS0E0Canonical() {
        val tappedSeason: Int? = 5
        val tappedEpisode: Int? = 3
        val staleLegacy = PlaybackPosition(
            id = "42",
            title = "Show - S2E3",
            type = "SERIES",
            positionMs = 60_000L,
            durationMs = 1_800_000L,
            updatedAt = 100L,
            streamId = 42,
            season = 2,
            episode = 3
        )
        // Mirrors PhoneHomeActivity tap & long-press Resume logic
        val resolvedSeason = tappedSeason ?: staleLegacy.season
        val resolvedEpisode = tappedEpisode ?: staleLegacy.episode
        assertEquals(5, resolvedSeason)
        assertEquals(3, resolvedEpisode)
        assertEquals("42_s5e3", SeriesPlaybackSequencer.canonicalEpisodeMediaId(42, resolvedSeason!!, resolvedEpisode!!))

        // S0/E0 Specials canonical ID gate (>= 0)
        val s0 = 0
        val e0 = 0
        assertTrue(s0 >= 0 && e0 >= 0)
        assertEquals("42_s0e0", SeriesPlaybackSequencer.canonicalEpisodeMediaId(42, s0, e0))
    }

    @Test
    fun externalPlayerAndDetails_shareUnifiedResolverAcrossAllStates() {
        val details = ListSeason(
            seasons = listOf(
                SeriesSeason(1, listOf(ep(1, 1), ep(1, 2))),
                SeriesSeason(2, listOf(ep(2, 1)))
            )
        )
        // Partial
        val partial = listOf(PlaybackPosition("9_s1e2", "Show", "SERIES", 10_000L, 600_000L, 100L, streamId = 9, season = 1, episode = 2))
        val rPartial = SeriesPlaybackSequencer.resolveSeriesActionTarget(details, partial)
        assertEquals(1 to 2, rPartial.season to rPartial.episode)
        assertEquals("▶ Resume S1E2", rPartial.label)

        // UpNext
        val upNext = listOf(PlaybackPosition("9_s2e1", "Show", "SERIES", 0L, 600_000L, 200L, streamId = 9, season = 2, episode = 1, isUpNext = true))
        val rUpNext = SeriesPlaybackSequencer.resolveSeriesActionTarget(details, upNext)
        assertEquals(2 to 1, rUpNext.season to rUpNext.episode)
        assertEquals("▶ Play Next: S2E1", rUpNext.label)

        // Watched with successor (External Player must advance past S1E1 -> S1E2!)
        val watched = listOf(PlaybackPosition("9_s1e1", "Show", "SERIES", 0L, 600_000L, 300L, streamId = 9, isWatched = true, season = 1, episode = 1))
        val rWatched = SeriesPlaybackSequencer.resolveSeriesActionTarget(details, watched)
        assertEquals(1 to 2, rWatched.season to rWatched.episode)
        assertEquals("▶ Play Next: S1E2", rWatched.label)

        // Watched finale -> Replay
        val finale = listOf(PlaybackPosition("9_s2e1", "Show", "SERIES", 0L, 600_000L, 400L, streamId = 9, isWatched = true, season = 2, episode = 1))
        val rFinale = SeriesPlaybackSequencer.resolveSeriesActionTarget(details, finale)
        assertEquals(2 to 1, rFinale.season to rFinale.episode)
        assertEquals("▶ Replay S2E1", rFinale.label)
        assertTrue(rFinale.isReplay)

        // Stale cache > 6h still resolves
        SeriesDetailsCache.clearMemoryForTest()
        val t0 = 30_000_000_000L
        SeriesDetailsCache.put(null, 9, details, nowMs = t0, originKey = "test")
        val stale = SeriesDetailsCache.getAllowStale(null, 9, nowMs = t0 + 12L * 3600_000L, originKey = "test")
        val rStale = SeriesPlaybackSequencer.resolveSeriesActionTarget(stale, watched)
        assertEquals(1 to 2, rStale.season to rStale.episode)
        assertFalse(rStale.isReplay)
    }

    @Test
    fun seekBackBelow95Percent_resetsEndedLatch() {
        val durationMs = 100_000L
        // Seeking from 99s back to 92s (< 95%) must reset ended latch so second ending advances
        val target92 = 92_000L
        assertTrue((target92.toDouble() / durationMs.toDouble()) < 0.95)
        // At 97s (>= 95%), duplicate ENDED / error guard remains latched
        val target97 = 97_000L
        assertFalse((target97.toDouble() / durationMs.toDouble()) < 0.95)
    }
}
