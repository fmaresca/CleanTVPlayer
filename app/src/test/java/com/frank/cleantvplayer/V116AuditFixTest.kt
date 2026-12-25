package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.ChannelIdentityMapper
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.Tag
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.frank.cleantvplayer.util.LocalCrashCapture
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class V116AuditFixTest {

    @Test
    fun buildConfig_versionIsValid() {
        assertEquals("1.53.2", BuildConfig.VERSION_NAME)
        assertEquals(123, BuildConfig.VERSION_CODE)
    }

    @Test
    fun epgTagsDiskCache_freshAndStaleLogic() {
        val dir = Files.createTempDirectory("daotv_tags_test").toFile()
        try {
            val file = File(dir, "epg_tags_cache.json")
            val now = 1_700_000_000_000L
            val tags = listOf(Tag(id = "1", name = "News"), Tag(id = "2", name = "Sports"))
            EpgCategoryHelper.writeTagsCacheForTest(file, tags, now)

            val fresh = EpgCategoryHelper.readTagsCacheFreshForTest(file, now + 10 * 60_000L)
            assertEquals(2, fresh.size)
            assertTrue(EpgCategoryHelper.isTagsCacheFresh(now, now + 29 * 60_000L))
            assertFalse(EpgCategoryHelper.isTagsCacheFresh(now, now + 31 * 60_000L))

            val stale = EpgCategoryHelper.readTagsCacheFreshForTest(file, now + 31 * 60_000L)
            assertTrue(stale.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun atomicFileHelper_corruptJsonIsQuarantinedNotSilentlyWiped() {
        val dir = Files.createTempDirectory("daotv_corrupt_test").toFile()
        try {
            val file = File(dir, "channel_identity_map.json")
            file.writeText("{not valid json!!!")
            val res = AtomicFileHelper.readJsonListWithRecovery(
                file,
                Gson(),
                ChannelIdentityMapper.IdentityRecord::class.java
            )
            assertTrue(res.quarantined)
            assertNotNull(res.quarantinedFile)
            assertTrue(res.quarantinedFile!!.exists())
            assertFalse(file.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun localCrashCapture_enforcesRetentionAndScrubs() {
        val dir = Files.createTempDirectory("daotv_crash_test").toFile()
        try {
            val f1 = File(dir, "last_crash_report.txt").apply {
                writeText("newest")
                setLastModified(3000L)
            }
            val f2 = File(dir, "last_crash_report_old1.txt").apply {
                writeText("old1")
                setLastModified(2000L)
            }
            val f3 = File(dir, "last_crash_report_old2.txt").apply {
                writeText("old2")
                setLastModified(1000L)
            }
            LocalCrashCapture.enforceRetention(dir)
            assertTrue(f1.exists())
            assertFalse(f2.exists())
            assertFalse(f3.exists())

            val scrubbed = LocalCrashCapture.formatAndScrubCrash(
                "main",
                RuntimeException("boom https://secret.example.com/live?token=abc123")
            )
            assertTrue(scrubbed.length <= 8 * 1024)
            assertFalse(scrubbed.contains("abc123"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun subtitleQuota429AndAttribution_present() {
        assertEquals(
            "Subtitles provided by OpenSubtitles.com",
            ThaiSubtitleManager.OPENSUBTITLES_ATTRIBUTION
        )
        val msg = ThaiSubtitleManager.formatQuotaMessage(429, "OpenSubtitles")
        assertTrue(msg.contains("429"))
        assertTrue(msg.contains("quota", ignoreCase = true))
    }

    @Test
    fun channelIdentityMapper_neverGuessesBelowThreshold() {
        val candidates = listOf(
            ChannelIdentityMapper.MatchCandidate(id = "ch1", name = "Alpha Sports HD", country = "TH"),
            ChannelIdentityMapper.MatchCandidate(id = "ch2", name = "Beta News", country = "US")
        )
        assertNotNull(ChannelIdentityMapper.matchChannel("TH | Alpha Sports FHD", candidates))
        assertNull(ChannelIdentityMapper.matchChannel("Gamma Cinema", candidates))
    }
}
