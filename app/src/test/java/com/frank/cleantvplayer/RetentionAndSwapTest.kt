package com.frank.cleantvplayer

import com.frank.cleantvplayer.dvr.DvrTranscodePlanner
import com.frank.cleantvplayer.dvr.RetentionWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class RetentionAndSwapTest {

    @Test
    fun testRetention3DayAnd1DayWindowsDeduplicationAndPruning() {
        val now = 1_760_000_000_000L
        val dayMs = 24L * 60L * 60L * 1000L

        // Remaining = 2.5 days (age = 4.5 days) -> 3d window
        val rec3d = RetentionWorker.RetentionCandidate("rec-3d", "Movie 3D", now - (RetentionWorker.RETENTION_MS - (2.5 * dayMs).toLong()))
        // Remaining = 12 hours (age = 6.5 days) -> 1d window
        val rec1d = RetentionWorker.RetentionCandidate("rec-1d", "Show 1D", now - (RetentionWorker.RETENTION_MS - dayMs / 2))
        // Remaining = 5 days -> no alert
        val recFresh = RetentionWorker.RetentionCandidate("rec-fresh", "Fresh", now - 2 * dayMs)

        val sentMilestones = mutableMapOf(
            "rec-deleted" to "3d,1d" // should be pruned
        )

        val firstRun = RetentionWorker.classifyExpiringRecordings(
            items = listOf(rec3d, rec1d, recFresh),
            sentMilestones = sentMilestones,
            nowMs = now
        )
        assertEquals(listOf("rec-3d"), firstRun.threeDayAlerts.map { it.recordId })
        assertEquals(listOf("rec-1d"), firstRun.oneDayAlerts.map { it.recordId })
        assertTrue("rec-deleted" in firstRun.prunedKeys)
        assertFalse(sentMilestones.containsKey("rec-deleted"))
        assertEquals("3d", sentMilestones["rec-3d"])
        assertEquals("1d", sentMilestones["rec-1d"])

        // Repeat run 12 hours later: rec-3d still in 3d window (2d left), rec-1d still in 1d window -> both deduplicated
        val secondRun = RetentionWorker.classifyExpiringRecordings(
            items = listOf(rec3d, rec1d, recFresh),
            sentMilestones = sentMilestones,
            nowMs = now + dayMs / 2
        )
        assertTrue(secondRun.threeDayAlerts.isEmpty())
        assertTrue(secondRun.oneDayAlerts.isEmpty())

        // Later when rec-3d enters <24h window, 1d alert fires once
        val laterRun = RetentionWorker.classifyExpiringRecordings(
            items = listOf(rec3d),
            sentMilestones = sentMilestones,
            nowMs = now + 2 * dayMs
        )
        assertEquals(listOf("rec-3d"), laterRun.oneDayAlerts.map { it.recordId })
        assertEquals("3d,1d", sentMilestones["rec-3d"])
    }

    @Test
    fun testRetentionExpirationBadges() {
        val now = 1_760_000_000_000L
        val dayMs = 24L * 60L * 60L * 1000L

        assertNull(RetentionWorker.formatExpirationBadge(now - 2 * dayMs, now))

        val threeDay = RetentionWorker.formatExpirationBadge(now - 4 * dayMs - 1000L, now)
        assertNotNull(threeDay)
        assertEquals("Expires in 3d", threeDay!!.first)
        assertFalse(threeDay.second)

        val oneDay = RetentionWorker.formatExpirationBadge(now - 6 * dayMs - dayMs / 2, now)
        assertNotNull(oneDay)
        assertEquals("Expires in <24h", oneDay!!.first)
        assertTrue(oneDay.second)
    }

    @Test
    fun testAtomicSwapPreservesTimestampAndQualityTagDeduplicates() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "dvr_swap_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            // 1. Same-path .mp4 -> .mp4 swap preserves lastModified
            val sourceMp4 = File(tempDir, "movie.mp4")
            val tempMp4 = File(tempDir, "movie.mp4.tmp")
            sourceMp4.writeText("original-large-mp4-content")
            val originalMod = 1_750_000_000_000L
            sourceMp4.setLastModified(originalMod)
            tempMp4.writeText("compressed")

            val swapped = DvrTranscodePlanner.atomicSwapOutput(sourceMp4, tempMp4, sourceMp4, originalMod)
            assertTrue(swapped)
            assertTrue(sourceMp4.exists())
            assertEquals("compressed", sourceMp4.readText())
            assertEquals(originalMod, sourceMp4.lastModified())
            assertFalse(File(tempDir, "movie.mp4.bak").exists())

            // 2. .ts -> .mp4 swap preserves lastModified
            val sourceTs = File(tempDir, "live.ts")
            val tempTsOut = File(tempDir, "live.mp4.tmp")
            val finalMp4 = File(tempDir, "live.mp4")
            sourceTs.writeText("ts-stream")
            sourceTs.setLastModified(originalMod)
            tempTsOut.writeText("mp4-out")

            assertTrue(DvrTranscodePlanner.atomicSwapOutput(sourceTs, tempTsOut, finalMp4, originalMod))
            assertTrue(finalMp4.exists())
            assertEquals(originalMod, finalMp4.lastModified())
        } finally {
            tempDir.deleteRecursively()
        }

        // 3. Quality tag deduplication
        assertEquals("HEVC", DvrTranscodePlanner.appendQualityTag(null, "HEVC"))
        assertEquals("HD HEVC", DvrTranscodePlanner.appendQualityTag("HD", "HEVC"))
        assertEquals("HD HEVC", DvrTranscodePlanner.appendQualityTag("HD HEVC", "HEVC"))
        assertEquals("HD hevc", DvrTranscodePlanner.appendQualityTag("HD hevc", "HEVC"))
        assertEquals("SD Compressed", DvrTranscodePlanner.appendQualityTag("SD", "Compressed"))
        assertEquals("SD Compressed", DvrTranscodePlanner.appendQualityTag("SD Compressed", "Compressed"))
    }

    @Test
    fun testPreTranscodeDiskSpaceGuard() {
        val sourceSize = 1_000_000_000L // 1 GB
        val minFree = 500_000_000L      // 500 MB

        assertFalse(DvrTranscodePlanner.hasEnoughSpaceForTranscode(1_499_999_999L, sourceSize, minFree))
        assertTrue(DvrTranscodePlanner.hasEnoughSpaceForTranscode(1_500_000_000L, sourceSize, minFree))
        assertFalse(DvrTranscodePlanner.hasEnoughSpaceForTranscode(2_000_000_000L, 0L, minFree))
    }

    @Test
    fun testOrphanTempAndBakDetectionRespectsAgeAndActivePaths() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "dvr_orphan_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            val now = 1_760_000_000_000L
            val threeHoursAgo = now - (3L * 60L * 60L * 1000L)
            val thirtyMinAgo = now - (30L * 60L * 1000L)

            val staleTmp = File(tempDir, "old.mp4.tmp").apply { writeText("x"); setLastModified(threeHoursAgo) }
            val staleBak = File(tempDir, "old.mp4.bak").apply { writeText("x"); setLastModified(threeHoursAgo) }
            val activeTmp = File(tempDir, "active.mp4.tmp").apply { writeText("x"); setLastModified(threeHoursAgo) }
            val freshTmp = File(tempDir, "fresh.mp4.tmp").apply { writeText("x"); setLastModified(thirtyMinAgo) }
            val staleMp4 = File(tempDir, "keep.mp4").apply { writeText("x"); setLastModified(threeHoursAgo) }

            val activeSet = setOf(activeTmp.absolutePath)

            assertTrue(RetentionWorker.isStaleOrphanTempFile(staleTmp, now, activeSet))
            assertTrue(RetentionWorker.isStaleOrphanTempFile(staleBak, now, activeSet))
            assertFalse(RetentionWorker.isStaleOrphanTempFile(activeTmp, now, activeSet))
            assertFalse(RetentionWorker.isStaleOrphanTempFile(freshTmp, now, activeSet))
            assertFalse(RetentionWorker.isStaleOrphanTempFile(staleMp4, now, activeSet))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testOrphanJsonSweepSkipsActiveTransfersAndRecentFiles() {
        val tempDir = File(System.getProperty("java.io.tmpdir"), "dvr_json_test_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            val now = 1_760_000_000_000L
            val threeHoursAgo = now - (3L * 60L * 60L * 1000L)
            val thirtyMinAgo = now - (30L * 60L * 1000L)

            val activeJson = File(tempDir, "active_rec.json").apply { writeText("{}"); setLastModified(threeHoursAgo) }
            val recentJson = File(tempDir, "recent_rec.json").apply { writeText("{}"); setLastModified(thirtyMinAgo) }
            val staleOrphanJson = File(tempDir, "orphan_rec.json").apply { writeText("{}"); setLastModified(threeHoursAgo) }
            val hasMediaJson = File(tempDir, "has_media.json").apply { writeText("{}"); setLastModified(threeHoursAgo) }

            val activePaths = setOf(File(tempDir, "active_rec.mp4.tmp").absolutePath)
            val activeMediaNames = setOf("has_media")

            assertFalse(RetentionWorker.isOrphanJsonSafeToDelete(activeJson, activeMediaNames, now, activePaths))
            assertFalse(RetentionWorker.isOrphanJsonSafeToDelete(recentJson, activeMediaNames, now, activePaths))
            assertFalse(RetentionWorker.isOrphanJsonSafeToDelete(hasMediaJson, activeMediaNames, now, activePaths))
            assertTrue(RetentionWorker.isOrphanJsonSafeToDelete(staleOrphanJson, activeMediaNames, now, activePaths))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
