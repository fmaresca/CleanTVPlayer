package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.ListSeason
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.data.SeriesSeason
import com.frank.cleantvplayer.playback.AbrQualityCap
import com.frank.cleantvplayer.playback.LiveChannelEntry
import com.frank.cleantvplayer.playback.LiveChannelRingBuffer
import com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesPlaybackSequencerTest {

    @Test
    fun shouldAttachEpisodeExtras_truthTable() {
        // Trusted S5E3
        assertTrue(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show - S5E3: Ep", 5, 3))
        // Genuine S1E1 plain title
        assertTrue(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show", 1, 1))
        // Genuine S1E1 explicit S1E1 title
        assertTrue(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show - S1E1: Pilot", 1, 1))
        // Suspect provider default (1,1) with S5E3 title -> MUST omit extras
        assertFalse(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show - S5E3", 1, 1))
        assertTrue(SeriesPlaybackSequencer.isSuspectDefaultS1E1("Show - S5E3", 1, 1))
        // Null / invalid identity
        assertFalse(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show", null, 1))
        assertFalse(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show", 1, null))
        // Specials S0E0 now supported (>= 0); negative values rejected
        assertTrue(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show", 0, 0))
        assertFalse(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("SERIES", "Show", -1, 0))
        // Non-series
        assertFalse(SeriesPlaybackSequencer.shouldAttachEpisodeExtras("MOVIE", "Movie", 1, 1))
    }

    @Test
    fun parseEpisodeFromTitle_supportsMultipleFormatsCaseInsensitive() {
        assertEquals(5 to 3, SeriesPlaybackSequencer.parseEpisodeFromTitle("Show - S5E3"))
        assertEquals(2 to 14, SeriesPlaybackSequencer.parseEpisodeFromTitle("show s02e14 finale"))
        assertEquals(3 to 7, SeriesPlaybackSequencer.parseEpisodeFromTitle("Show 3x07"))
        assertEquals(4 to 12, SeriesPlaybackSequencer.parseEpisodeFromTitle("Show Season 4 Episode 12"))
        assertNull(SeriesPlaybackSequencer.parseEpisodeFromTitle("Plain Movie Title"))
    }

    @Test
    fun findNextEpisode_unsortedSeasonsGapsSpecialsAndFinale() {
        val details = ListSeason(
            name = "Test Show",
            seasons = listOf(
                SeriesSeason(
                    seasonNumber = 0,
                    episodes = listOf(EpisodeDetail(name = "Special", season = 0, episodeNumber = 1))
                ),
                SeriesSeason(
                    seasonNumber = 3,
                    episodes = listOf(
                        EpisodeDetail(name = "S3E1", season = 3, episodeNumber = 1),
                        EpisodeDetail(name = "S3E0", season = 3, episodeNumber = 0)
                    )
                ),
                SeriesSeason(
                    seasonNumber = 1,
                    episodes = listOf(
                        EpisodeDetail(name = "S1E4", season = 1, episodeNumber = 4),
                        EpisodeDetail(name = "S1E2", season = 1, episodeNumber = 2),
                        EpisodeDetail(name = "S1E2 dup", season = 1, episodeNumber = 2)
                    )
                )
            )
        )

        val sorted = SeriesPlaybackSequencer.sortedSeasons(details)
        assertEquals(listOf(1, 3, 0), sorted.map { it.seasonNumber })
        assertEquals(listOf(2, 4), sorted[0].episodes.map { it.episodeNumber })
        assertEquals(listOf(0, 1), sorted[1].episodes.map { it.episodeNumber })

        // Gap within season: E2 -> E4
        val afterS1E2 = SeriesPlaybackSequencer.findNextEpisode(details, 1, 2)
        assertEquals(1 to 4, afterS1E2?.let { it.season to it.episodeNumber })

        // Season gap: S1E4 -> S3E0
        val afterS1E4 = SeriesPlaybackSequencer.findNextEpisode(details, 1, 4)
        assertEquals(3 to 0, afterS1E4?.let { it.season to it.episodeNumber })

        // Regular last episode -> S0 special last
        val afterS3E1 = SeriesPlaybackSequencer.findNextEpisode(details, 3, 1)
        assertEquals(0 to 1, afterS3E1?.let { it.season to it.episodeNumber })

        // True finale -> null (never loops to S1E1)
        assertNull(SeriesPlaybackSequencer.findNextEpisode(details, 0, 1))
    }

    @Test
    fun continueWatching_deduplicatesBySeriesIdAndPrefersUpNextOverAbandonedS1E1() {
        val abandonedS1E1 = PlaybackPosition(
            id = "100_s1e1",
            title = "Show - S1E1",
            type = "SERIES",
            positionMs = 120_000L,
            durationMs = 2_400_000L,
            updatedAt = 1000L,
            streamId = 100,
            season = 1,
            episode = 1
        )
        val finishedS2E3 = PlaybackPosition(
            id = "100_s2e3",
            title = "Show - S2E3",
            type = "SERIES",
            positionMs = 0L,
            durationMs = 2_400_000L,
            updatedAt = 2000L,
            streamId = 100,
            isWatched = true,
            season = 2,
            episode = 3
        )
        val upNextS2E4 = PlaybackPosition(
            id = "100_s2e4",
            title = "Show - S2E4",
            type = "SERIES",
            positionMs = 0L,
            durationMs = 0L,
            updatedAt = 3000L,
            streamId = 100,
            isWatched = false,
            season = 2,
            episode = 4,
            isUpNext = true
        )
        val sameTitleOtherSeries = PlaybackPosition(
            id = "200_s1e1",
            title = "Show - S1E1",
            type = "SERIES",
            positionMs = 50_000L,
            durationMs = 2_400_000L,
            updatedAt = 1500L,
            streamId = 200,
            season = 1,
            episode = 1
        )

        val cw = PlaybackPositionRepository.filterAndDeduplicateContinueWatching(
            listOf(abandonedS1E1, finishedS2E3, upNextS2E4, sameTitleOtherSeries)
        )
        assertEquals(2, cw.size)
        assertEquals("100_s2e4", cw[0].id)
        assertTrue(cw[0].isUpNext)
        assertEquals("200_s1e1", cw[1].id)
    }

    @Test
    fun resolveTargetEpisodeForSeries_prefersInProgressThenUpNextThenNextAfterWatched() {
        val details = ListSeason(
            name = "Show",
            seasons = listOf(
                SeriesSeason(1, listOf(
                    EpisodeDetail(name = "E1", season = 1, episodeNumber = 1),
                    EpisodeDetail(name = "E2", season = 1, episodeNumber = 2),
                    EpisodeDetail(name = "E3", season = 1, episodeNumber = 3)
                ))
            )
        )
        // Fresh series -> S1E1
        val fresh = SeriesPlaybackSequencer.resolveTargetEpisodeForSeries(details, emptyList())
        assertEquals(1 to 1, fresh?.let { it.season to it.episodeNumber })

        // Watched S1E1 -> S1E2
        val afterWatched = SeriesPlaybackSequencer.resolveTargetEpisodeForSeries(
            details,
            listOf(PlaybackPosition("1_s1e1", "E1", "SERIES", 0L, 1000L, 100L, streamId = 1, isWatched = true, season = 1, episode = 1))
        )
        assertEquals(1 to 2, afterWatched?.let { it.season to it.episodeNumber })

        // In-progress S1E3 -> S1E3
        val inProg = SeriesPlaybackSequencer.resolveTargetEpisodeForSeries(
            details,
            listOf(
                PlaybackPosition("1_s1e1", "E1", "SERIES", 0L, 1000L, 100L, streamId = 1, isWatched = true, season = 1, episode = 1),
                PlaybackPosition("1_s1e3", "E3", "SERIES", 500L, 1000L, 200L, streamId = 1, isWatched = false, season = 1, episode = 3)
            )
        )
        assertEquals(1 to 3, inProg?.let { it.season to it.episodeNumber })
    }

    @Test
    fun playbackPosition_backwardCompatibleJsonWithoutIsUpNext() {
        val legacyJson = """{"id":"55_s1e2","title":"Show - S1E2","type":"SERIES","positionMs":12345,"durationMs":60000,"updatedAt":999,"streamId":55,"isWatched":false,"season":1,"episode":2}"""
        val pos = Gson().fromJson(legacyJson, PlaybackPosition::class.java)
        assertNotNull(pos)
        assertEquals("55_s1e2", pos.id)
        assertFalse(pos.isUpNext)
    }

    @Test
    fun abrQualityCap_orderedLinksPriorityAndRingBufferHeaders() {
        assertEquals(
            listOf("uhd", "hd", "sd", "url"),
            AbrQualityCap.AUTO.orderedLinks("uhd", "hd", "sd", "url")
        )
        assertEquals(
            listOf("hd", "sd", "url", "uhd"),
            AbrQualityCap.FHD_1080P.orderedLinks("uhd", "hd", "sd", "url")
        )
        assertEquals(
            listOf("sd", "hd", "url", "uhd"),
            AbrQualityCap.DATA_SAVER.orderedLinks("uhd", "hd", "sd", "url")
        )

        val ring = LiveChannelRingBuffer()
        ring.record(LiveChannelEntry("http://a", "A", 0, userAgent = "UA-A", httpReferrer = "http://ref-a", isImported = true))
        ring.record(LiveChannelEntry("http://b", "B", 2, userAgent = "UA-B", httpReferrer = null, isImported = false))
        val flipped = ring.flip()
        assertNotNull(flipped)
        assertEquals("UA-A", flipped?.userAgent)
        assertEquals("http://ref-a", flipped?.httpReferrer)
        assertTrue(flipped?.isImported == true)
    }
}
