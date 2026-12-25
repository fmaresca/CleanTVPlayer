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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class V124PolishTest {

    private fun ep(s: Int, e: Int) =
        EpisodeDetail(name = "Ep $s-$e", season = s, episodeNumber = e, hd = "https://example.com/s${s}e${e}.mp4")

    @Test
    fun detailsStaleCache_feedsUnifiedResolverPast6h() {
        SeriesDetailsCache.clearMemoryForTest()
        val details = ListSeason(
            seasons = listOf(
                SeriesSeason(1, listOf(ep(1, 1))),
                SeriesSeason(2, listOf(ep(2, 1)))
            )
        )
        val t0 = 20_000_000_000L
        SeriesDetailsCache.put(null, 55, details, nowMs = t0, originKey = "srv")
        // 12 hours later (> 6h TTL, < 30d stale cap)
        val stale = SeriesDetailsCache.getAllowStale(null, 55, nowMs = t0 + 12L * 60L * 60L * 1000L, originKey = "srv")
        assertNotNull(stale)
        val watchedS1 = listOf(
            PlaybackPosition("55_s1e1", "Show", "SERIES", 0L, 600_000L, t0, streamId = 55, isWatched = true, season = 1, episode = 1)
        )
        val resolved = SeriesPlaybackSequencer.resolveSeriesActionTarget(stale, watchedS1)
        assertEquals(2, resolved.season)
        assertEquals(1, resolved.episode)
        assertEquals("▶ Play Next: S2E1", resolved.label)
    }

    @Test
    fun specialsS0E0_canonicalIdsAndLabelParity() {
        val details = ListSeason(seasons = listOf(SeriesSeason(0, listOf(ep(0, 0), ep(0, 1)))))
        val partialS0E0 = listOf(
            PlaybackPosition("77_s0e0", "Show - S0E0", "SERIES", 30_000L, 600_000L, 100L, streamId = 77, season = 0, episode = 0)
        )
        val resolved = SeriesPlaybackSequencer.resolveSeriesActionTarget(details, partialS0E0)
        assertEquals(0, resolved.season)
        assertEquals(0, resolved.episode)
        assertEquals("▶ Resume S0E0", resolved.label)
        assertEquals("77_s0e0", SeriesPlaybackSequencer.canonicalEpisodeMediaId(77, 0, 0))
    }

    @Test
    fun cacheAtomicWrite_preservesTargetWithoutLeftoverTemp() {
        val dir = Files.createTempDirectory("daotv_v124_atomic").toFile()
        try {
            assertTrue(SeriesDetailsCache.writeAtomic(dir, "s1.json", mapOf("v" to 1)))
            assertTrue(SeriesDetailsCache.writeAtomic(dir, "s1.json", mapOf("v" to 2)))
            assertTrue(dir.resolve("s1.json").readText(Charsets.UTF_8).contains("2"))
            assertFalse(dir.resolve("s1.json.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
