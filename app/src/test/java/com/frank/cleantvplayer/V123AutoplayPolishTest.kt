package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.ListSeason
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.SeriesDetailsCache
import com.frank.cleantvplayer.data.SeriesSeason
import com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class V123AutoplayPolishTest {

    private fun ep(s: Int, e: Int, url: String? = "https://example.com/s${s}e${e}.mp4", runtime: String? = "45") =
        EpisodeDetail(name = "Ep $s-$e", season = s, episodeNumber = e, hd = url, runtime = runtime)

    @Test
    fun unifiedResolver_labelAlwaysMatchesTarget() {
        val details = ListSeason(
            seasons = listOf(
                SeriesSeason(1, listOf(ep(1, 1), ep(1, 2))),
                SeriesSeason(2, listOf(ep(2, 1)))
            )
        )
        // Explicit S/E with zero position -> "▶ Play S1E2" (never falls back to S1E1)
        val explicit = SeriesPlaybackSequencer.resolveSeriesActionTarget(details, emptyList(), explicitSeason = 1, explicitEpisode = 2)
        assertEquals(1, explicit.season)
        assertEquals(2, explicit.episode)
        assertEquals("▶ Play S1E2", explicit.label)

        // Watched with successor -> Play Next S1E2 targeting (1, 2)
        val watched = listOf(
            PlaybackPosition("10_s1e1", "Show", "SERIES", 0L, 600_000L, 100L, streamId = 10, isWatched = true, season = 1, episode = 1)
        )
        val next = SeriesPlaybackSequencer.resolveSeriesActionTarget(details, watched)
        assertEquals(1, next.season)
        assertEquals(2, next.episode)
        assertEquals("▶ Play Next: S1E2", next.label)
        assertFalse(next.isReplay)

        // Watched finale -> Replay S2E1
        val finale = listOf(
            PlaybackPosition("10_s2e1", "Show", "SERIES", 0L, 600_000L, 200L, streamId = 10, isWatched = true, season = 2, episode = 1)
        )
        val replay = SeriesPlaybackSequencer.resolveSeriesActionTarget(details, finale)
        assertEquals(2, replay.season)
        assertEquals(1, replay.episode)
        assertEquals("▶ Replay S2E1", replay.label)
        assertTrue(replay.isReplay)
    }

    @Test
    fun duplicateRuntime_plainIntegerMinutesBeatShorterMmSs() {
        val details = ListSeason(
            seasons = listOf(
                SeriesSeason(
                    1,
                    listOf(
                        ep(1, 1, runtime = "30:00"), // 1800s
                        ep(1, 1, url = "https://example.com/45min.mp4", runtime = "45") // 45 min = 2700s
                    )
                )
            )
        )
        val sorted = SeriesPlaybackSequencer.sortedSeasons(details)
        assertEquals("https://example.com/45min.mp4", sorted[0].episodes[0].hd)
    }

    @Test
    fun titleParser_caseInsensitiveAndNxNGuard() {
        assertEquals(5 to 3, SeriesPlaybackSequencer.parseEpisodeFromTitle("my show s5e3"))
        assertEquals(2 to 4, SeriesPlaybackSequencer.parseEpisodeFromTitle("show season 2 episode 4"))
        assertEquals(2 to 5, SeriesPlaybackSequencer.parseEpisodeFromTitle("show 2x05"))
        assertNull(SeriesPlaybackSequencer.parseEpisodeFromTitle("Video 51x100"))
        assertNull(SeriesPlaybackSequencer.parseEpisodeFromTitle("Video 10x480"))
    }

    @Test
    fun seriesDetailsCache_originScopedAtomicFutureAnd30DayCap() {
        SeriesDetailsCache.clearMemoryForTest()
        val k1 = SeriesDetailsCache.buildCacheKey(42, "https://a.example|user1")
        val k2 = SeriesDetailsCache.buildCacheKey(42, "https://b.example|user1")
        assertNotEquals(k1, k2)

        val details = ListSeason(seasons = listOf(SeriesSeason(1, listOf(ep(1, 1)))))
        val now = 10_000_000_000L

        // Future timestamp (> now + 5 min) rejected as stale
        SeriesDetailsCache.put(null, 42, details, nowMs = now + 10L * 60L * 1000L, originKey = "future")
        assertNull(SeriesDetailsCache.get(null, 42, nowMs = now, originKey = "future"))
        assertNull(SeriesDetailsCache.getAllowStale(null, 42, nowMs = now, originKey = "future"))

        // 30-day stale cap
        SeriesDetailsCache.put(null, 42, details, nowMs = now, originKey = "cap")
        assertNotNull(SeriesDetailsCache.getAllowStale(null, 42, nowMs = now + 29L * 24L * 60L * 60L * 1000L, originKey = "cap"))
        assertNull(SeriesDetailsCache.getAllowStale(null, 42, nowMs = now + 31L * 24L * 60L * 60L * 1000L, originKey = "cap"))

        // Atomic write produces valid target file with no leftover .tmp
        val dir = Files.createTempDirectory("daotv_atomic_test").toFile()
        try {
            assertTrue(SeriesDetailsCache.writeAtomic(dir, "test.json", mapOf("ok" to true)))
            assertTrue(dir.resolve("test.json").exists())
            assertFalse(dir.resolve("test.json.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
