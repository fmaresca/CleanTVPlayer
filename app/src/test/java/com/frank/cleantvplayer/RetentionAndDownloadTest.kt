package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.dvr.RetentionWorker
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetentionAndDownloadTest {

    @Test
    fun testSevenDayRetentionConstant() {
        assertEquals(7L * 24L * 60L * 60L * 1000L, RetentionWorker.RETENTION_MS)
    }

    @Test
    fun testDvrRecordingSourceAndQualitySerialization() {
        val gson = Gson()
        val rec = DvrRecording(
            id = "dvr_123",
            title = "Test Movie",
            filePath = "/tmp/test.mp4",
            timestamp = 123L,
            durationMs = 0L,
            isLive = false,
            metaFilePath = "/tmp/test.json",
            source = "DOWNLOADED",
            quality = "HD",
            subtitlePath = "/tmp/test.srt"
        )
        val json = gson.toJson(rec)
        val parsed = gson.fromJson(json, DvrRecording::class.java)
        assertEquals("DOWNLOADED", parsed.source)
        assertEquals("HD", parsed.quality)
        assertEquals("/tmp/test.srt", parsed.subtitlePath)
        assertTrue(json.contains("DOWNLOADED"))

        // Backward compatibility with legacy JSON missing source/quality
        val legacyJson = """{"id":"dvr_1","title":"Legacy","filePath":"/tmp/a.ts","timestamp":1,"durationMs":10,"isLive":true}"""
        val legacy = gson.fromJson(legacyJson, DvrRecording::class.java)
        assertEquals("Legacy", legacy.title)
    }
}
