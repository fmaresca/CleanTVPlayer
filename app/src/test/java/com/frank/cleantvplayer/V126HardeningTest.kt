package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.EpisodeDetail
import com.frank.cleantvplayer.data.ListSeason
import com.frank.cleantvplayer.data.SeriesDetailsCache
import com.frank.cleantvplayer.data.SeriesSeason
import com.frank.cleantvplayer.dvr.DvrRecorderService
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class V126HardeningTest {

    private fun sampleDetails(streamId: Int = 77) = ListSeason(
        seasons = listOf(
            SeriesSeason(
                seasonNumber = 1,
                episodes = listOf(
                    EpisodeDetail(name = "Ep 1", season = 1, episodeNumber = 1, hd = "https://example.com/1.mp4"),
                    EpisodeDetail(name = "Ep 2", season = 1, episodeNumber = 2, hd = "https://example.com/2.mp4")
                )
            )
        )
    )

    @Test
    fun pruneSubtitleCache_boundsFileCountAndBytes_andPreservesActiveFile() {
        val dir = Files.createTempDirectory("daotv_sub_prune_test").toFile()
        try {
            val baseTime = 1_700_000_000_000L
            // Create 25 files; make active file oldest so preservation logic is strictly exercised.
            val activeFile = File(dir, "active.srt")
            activeFile.writeBytes(ByteArray(1024))
            activeFile.setLastModified(baseTime)

            for (i in 1..24) {
                val f = File(dir, "sub_$i.srt")
                f.writeBytes(ByteArray(1024))
                f.setLastModified(baseTime + i * 1000L)
            }

            val deletedCount = ThaiSubtitleManager.pruneSubtitleCache(
                dir = dir,
                maxFiles = ThaiSubtitleManager.MAX_CACHE_FILES,
                maxBytes = ThaiSubtitleManager.MAX_CACHE_DIR_BYTES,
                preserveFile = activeFile
            )
            assertEquals(5, deletedCount)
            val remaining = dir.listFiles()?.filter { it.isFile }.orEmpty()
            assertEquals(ThaiSubtitleManager.MAX_CACHE_FILES, remaining.size)
            assertTrue("Active file must be preserved even when oldest", activeFile.exists())

            // Byte cap test: 4 files of 4 MiB each + active 1 MiB -> cap 10 MiB keeps active + 2 newest
            val byteDir = Files.createTempDirectory("daotv_sub_bytes_test").toFile()
            try {
                val active = File(byteDir, "active_big.srt")
                active.writeBytes(ByteArray(1024 * 1024))
                active.setLastModified(baseTime)
                val chunk = ByteArray(4 * 1024 * 1024)
                for (i in 1..4) {
                    val f = File(byteDir, "big_$i.srt")
                    f.writeBytes(chunk)
                    f.setLastModified(baseTime + i * 1000L)
                }
                ThaiSubtitleManager.pruneSubtitleCache(
                    dir = byteDir,
                    maxFiles = 20,
                    maxBytes = 10L * 1024L * 1024L,
                    preserveFile = active
                )
                val left = byteDir.listFiles()?.filter { it.isFile }.orEmpty()
                val totalBytes = left.sumOf { it.length() }
                assertTrue("Total bytes $totalBytes must be <= 10 MiB", totalBytes <= 10L * 1024L * 1024L)
                assertTrue(active.exists())
                assertTrue(File(byteDir, "big_4.srt").exists())
                assertTrue(File(byteDir, "big_3.srt").exists())
                assertFalse(File(byteDir, "big_1.srt").exists())
            } finally {
                byteDir.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fetchWithRelogin_handlesBlankAndExpiredTokens_andCachesNonEmptyOnly() = runBlocking {
        SeriesDetailsCache.clearMemoryForTest()
        val expected = sampleDetails(101)

        // 1. Blank token with saved credentials -> logs in once, fetches, caches
        var loginCalls = 0
        var fetchTokens = mutableListOf<String>()
        val r1 = SeriesDetailsCache.fetchWithRelogin(
            context = null,
            streamId = 101,
            initialToken = "",
            hasSavedCredentials = true,
            login = {
                loginCalls++
                "fresh_tok"
            },
            fetch = { tok ->
                fetchTokens.add(tok)
                expected
            }
        )
        assertNotNull(r1)
        assertEquals(1, loginCalls)
        assertEquals(listOf("fresh_tok"), fetchTokens)
        assertNotNull(SeriesDetailsCache.get(null, 101))

        // 2. Expired non-blank token -> first fetch empty, 1 re-login, second fetch succeeds
        SeriesDetailsCache.clearMemoryForTest()
        loginCalls = 0
        fetchTokens = mutableListOf()
        val r2 = SeriesDetailsCache.fetchWithRelogin(
            context = null,
            streamId = 202,
            initialToken = "expired_tok",
            hasSavedCredentials = true,
            login = {
                loginCalls++
                "renewed_tok"
            },
            fetch = { tok ->
                fetchTokens.add(tok)
                if (tok == "expired_tok") ListSeason(seasons = emptyList()) else expected
            }
        )
        assertNotNull(r2)
        assertEquals(1, loginCalls)
        assertEquals(listOf("expired_tok", "renewed_tok"), fetchTokens)
        assertNotNull(SeriesDetailsCache.get(null, 202))

        // 3. Empty seasons after retry -> returns null and does NOT poison cache
        SeriesDetailsCache.clearMemoryForTest()
        val r3 = SeriesDetailsCache.fetchWithRelogin(
            context = null,
            streamId = 303,
            initialToken = "tok",
            hasSavedCredentials = true,
            login = { "tok2" },
            fetch = { ListSeason(seasons = emptyList()) },
            allowStaleFallback = false
        )
        assertNull(r3)
        assertNull(SeriesDetailsCache.get(null, 303))
    }

    @Test
    fun dvrRecordingStorageGuard_blocksBelowOneAndHalfGiB() {
        val floor = 1536L * 1024L * 1024L
        assertEquals(floor, DvrRecorderService.MIN_RECORDING_FREE_BYTES)
        assertFalse(DvrRecorderService.hasSufficientRecordingSpace(floor - 1L))
        assertFalse(DvrRecorderService.hasSufficientRecordingSpace(500L * 1024L * 1024L))
        assertTrue(DvrRecorderService.hasSufficientRecordingSpace(floor))
        assertTrue(DvrRecorderService.hasSufficientRecordingSpace(floor + 1024L))
    }

    @Test
    fun networkSecurityConfig_includesSubdomainsForSubdlAndOpensubtitles_andStaysHttpsOnly() {
        val nsc = File("src/main/res/xml/network_security_config.xml").takeIf { it.exists() }
            ?: File("app/src/main/res/xml/network_security_config.xml")
        assertTrue("network_security_config.xml must exist", nsc.exists())
        val xml = nsc.readText()
        assertTrue(xml.contains("<base-config cleartextTrafficPermitted=\"false\">"))
        assertTrue(xml.contains("<domain includeSubdomains=\"true\">subdl.com</domain>"))
        assertTrue(xml.contains("<domain includeSubdomains=\"true\">opensubtitles.com</domain>"))
        assertTrue(xml.contains("@raw/isrg_root_x1"))
        assertFalse("Must never contain user/trust-all cert anchor", xml.contains("src=\"user\""))
    }

    @Test
    fun autoplayCancelAndFinaleGuards_presentInPlaybackActivity() {
        val file = File("src/main/java/com/frank/cleantvplayer/ui/PlaybackActivity.kt").takeIf { it.exists() }
            ?: File("app/src/main/java/com/frank/cleantvplayer/ui/PlaybackActivity.kt")
        val src = file.readText()
        assertTrue(src.contains("private var autoplayExplicitlyCancelled: Boolean = false"))
        assertTrue(src.contains("private var finaleResolvedForGeneration: Long = -1L"))
        assertTrue(src.contains("TvHomeChannelsHelper.removeSeriesWatchNext(this@PlaybackActivity, snap.streamId)"))
        assertTrue(src.contains("Seek-forward cancelled active countdown"))
        assertTrue(src.contains("!autoplayExplicitlyCancelled"))
    }
}
