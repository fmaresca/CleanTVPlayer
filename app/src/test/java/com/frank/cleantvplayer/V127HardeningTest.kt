package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.ListSeason
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.data.SeriesSeason
import com.frank.cleantvplayer.playback.LiveChannelEntry
import com.frank.cleantvplayer.playback.LiveChannelRingBuffer
import com.frank.cleantvplayer.playback.LiveZapListBuilder
import com.frank.cleantvplayer.playback.SeriesPlaybackSequencer
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import com.frank.cleantvplayer.util.DeepLinkSecurityHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class V127HardeningTest {

    private fun srcFile(rel: String): File =
        File("src/$rel").takeIf { it.exists() } ?: File("app/src/$rel")

    @Test
    fun resolvedSeriesTarget_restartBooleanGateMatchesAllStates() {
        val details = ListSeason(
            seasons = listOf(
                SeriesSeason(
                    1,
                    listOf(
                        EpisodeDetail(name = "Ep 1", season = 1, episodeNumber = 1),
                        EpisodeDetail(name = "Ep 2", season = 1, episodeNumber = 2)
                    )
                )
            )
        )

        // Fresh unstarted show -> Play S1E1 (not clearable)
        val fresh = SeriesPlaybackSequencer.resolveSeriesActionTarget(details, emptyList())
        assertFalse(fresh.isInProgress)
        assertFalse(fresh.isUpNext)
        assertFalse(fresh.isReplay)
        assertFalse(fresh.isClearableForRestart)

        // Partial progress -> isInProgress = true, clearable = true
        val partial = SeriesPlaybackSequencer.resolveSeriesActionTarget(
            details,
            listOf(PlaybackPosition("1_s1e1", "Show", "SERIES", 30_000L, 600_000L, 100L, streamId = 1, season = 1, episode = 1))
        )
        assertTrue(partial.isInProgress)
        assertTrue(partial.isClearableForRestart)

        // UpNext -> isUpNext = true, clearable = true
        val upNext = SeriesPlaybackSequencer.resolveSeriesActionTarget(
            details,
            listOf(PlaybackPosition("1_s1e2", "Show", "SERIES", 0L, 600_000L, 200L, streamId = 1, season = 1, episode = 2, isUpNext = true))
        )
        assertTrue(upNext.isUpNext)
        assertTrue(upNext.isClearableForRestart)

        // Watched with successor -> isUpNext = true, clearable = true
        val watchedWithNext = SeriesPlaybackSequencer.resolveSeriesActionTarget(
            details,
            listOf(PlaybackPosition("1_s1e1", "Show", "SERIES", 0L, 600_000L, 300L, streamId = 1, isWatched = true, season = 1, episode = 1))
        )
        assertTrue(watchedWithNext.isUpNext)
        assertTrue(watchedWithNext.isClearableForRestart)

        // Watched finale -> isReplay = true, clearable = false
        val finale = SeriesPlaybackSequencer.resolveSeriesActionTarget(
            details,
            listOf(PlaybackPosition("1_s1e2", "Show", "SERIES", 0L, 600_000L, 400L, streamId = 1, isWatched = true, season = 1, episode = 2))
        )
        assertTrue(finale.isReplay)
        assertFalse(finale.isClearableForRestart)
    }

    @Test
    fun subtitleCachePrune_thaiCacheOnlyNeverEvictsDvrSidecarsOrUserImports() {
        val dir = Files.createTempDirectory("daotv_sub_isolation_test").toFile()
        try {
            val baseTime = 1_700_000_000_000L
            // Old DVR sidecar and user-imported subtitles must NEVER be deleted
            val dvrSidecar = File(dir, "News_Recording_1700000.srt").apply {
                writeText("1\n00:00:01,000 --> 00:00:02,000\nDVR\n")
                setLastModified(baseTime)
            }
            val userImport = File(dir, "my_custom_movie.srt").apply {
                writeText("1\n00:00:01,000 --> 00:00:02,000\nCustom\n")
                setLastModified(baseTime + 100L)
            }
            // Create 25 Thai cache files (prefix subdl_ / opensubtitles_ / ai_)
            for (i in 1..25) {
                val prefix = when (i % 3) {
                    0 -> "subdl_"
                    1 -> "opensubtitles_"
                    else -> "ai_"
                }
                File(dir, "${prefix}item_$i.srt").apply {
                    writeBytes(ByteArray(256))
                    setLastModified(baseTime + 1000L + i * 1000L)
                }
            }

            val deleted = ThaiSubtitleManager.pruneSubtitleCache(
                dir = dir,
                maxFiles = 20,
                maxBytes = 10L * 1024L * 1024L,
                thaiCacheOnly = true
            )
            assertEquals(5, deleted)
            assertTrue("DVR sidecar must never be evicted", dvrSidecar.exists())
            assertTrue("User-imported subtitle must never be evicted", userImport.exists())
            val remainingThai = dir.listFiles()?.count { ThaiSubtitleManager.isThaiCacheFile(it) } ?: 0
            assertEquals(20, remainingThai)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun headerSanitization_stripsCrLfAndPreservesImportedHeaders() {
        assertEquals("DaoTV/CustomInjected: bad", DeepLinkSecurityHelper.sanitizeHeaderValue(" DaoTV/Custom\r\nInjected: bad "))
        assertEquals("https://ref.example/pageX-Evil: 1", DeepLinkSecurityHelper.sanitizeHeaderValue("https://ref.example/page\r\nX-Evil: 1"))
        assertNull(DeepLinkSecurityHelper.sanitizeHeaderValue("  \r\n  "))

        val scoped = DeepLinkSecurityHelper.resolvePlaybackHeaders(
            streamUrl = "https://cdn.other.example/live.m3u8",
            configuredHosts = setOf("provider.example"),
            providerUserAgent = "ProviderUA/1.0",
            customUserAgent = "ImportedUA/2.0\r\nBad: 1",
            customReferrer = "https://origin.example/\nBad: 2",
            isUntrustedExternal = false
        )
        assertEquals("ImportedUA/2.0Bad: 1", scoped.userAgent)
        assertEquals("https://origin.example/Bad: 2", scoped.requestProperties["Referer"])
    }

    @Test
    fun liveZapListBuilder_preservesOrderFiltersHiddenAndDedupes() {
        val raw = listOf(
            LiveChannelEntry("https://a/1.m3u8", "Ch 1", 1),
            LiveChannelEntry("https://a/2.m3u8", "Ch 2 (Hidden)", 2),
            LiveChannelEntry("https://a/1.m3u8", "Ch 1 Dup", 1),
            LiveChannelEntry("https://imp/3.m3u8", "Imp A", -1, userAgent = "UA1", httpReferrer = "https://r1", isImported = true),
            LiveChannelEntry("https://imp/3.m3u8", "Imp A Dup", -1, isImported = true),
            LiveChannelEntry("https://a/4.m3u8", "Ch 4", 4)
        )
        val built = LiveZapListBuilder.build(raw, hiddenKeys = setOf("id:2"), dedupe = true)
        assertEquals(listOf("Ch 1", "Imp A", "Ch 4"), built.map { it.title })
        assertEquals("UA1", built[1].userAgent)
        assertEquals("https://r1", built[1].httpReferrer)
        assertTrue(built[1].isImported)
    }

    @Test
    fun liveChannelRingBuffer_flipDebouncedCoalescesRepeatsAndPreservesHeaders() {
        val buf = LiveChannelRingBuffer()
        val ch1 = LiveChannelEntry("https://imp/1.m3u8", "Imp 1", -1, userAgent = "UA-1", httpReferrer = "https://ref1", isImported = true)
        val ch2 = LiveChannelEntry("https://imp/2.m3u8", "Imp 2", -1, userAgent = "UA-2", httpReferrer = "https://ref2", isImported = true)
        buf.seedIfEmpty(ch1)
        buf.record(ch2)

        val firstFlip = buf.flipDebounced(nowMs = 1_000L, minIntervalMs = 250L)
        assertNotNull(firstFlip)
        assertEquals("Imp 1", firstFlip?.title)
        assertEquals("UA-1", firstFlip?.userAgent)
        assertEquals("https://ref1", firstFlip?.httpReferrer)

        // Rapid key-repeat within 250ms is coalesced (ignored)
        assertNull(buf.flipDebounced(nowMs = 1_100L, minIntervalMs = 250L))

        // After debounce window, flips back cleanly to Imp 2
        val secondFlip = buf.flipDebounced(nowMs = 1_300L, minIntervalMs = 250L)
        assertNotNull(secondFlip)
        assertEquals("Imp 2", secondFlip?.title)
        assertEquals("UA-2", secondFlip?.userAgent)
    }

    @Test
    fun sourceWiring_residualsAndLiveTvHardeningPresent() {
        val playback = srcFile("main/java/com/frank/cleantvplayer/ui/PlaybackActivity.kt").readText()
        assertTrue(playback.contains("private fun handleForwardSeekCleanup()"))
        assertTrue(playback.contains("handleForwardSeekCleanup()"))
        assertTrue(playback.contains("flipDebounced("))
        assertTrue(playback.contains("sanitizeHeaderValue(imp.userAgent)"))
        assertTrue(playback.contains("sanitizeHeaderValue(nextAlt.userAgent)"))

        val tvDetails = srcFile("main/java/com/frank/cleantvplayer/ui/VideoDetailsFragment.kt").readText()
        assertTrue(tvDetails.contains("resolved.isClearableForRestart"))
        assertTrue(tvDetails.contains("userMovedDpadFocus = false"))

        val phoneDetails = srcFile("main/java/com/frank/cleantvplayer/ui/phone/PhoneDetailsActivity.kt").readText()
        assertTrue(phoneDetails.contains("resolved.isClearableForRestart"))
    }
}
