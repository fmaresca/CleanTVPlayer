package com.frank.cleantvplayer

import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager.SubtitleErrorType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Files
import javax.net.ssl.SSLHandshakeException

class V121ThaiSubtitlesTest {

    @Test
    fun typedSubtitleErrorClassifier_mapsEveryCategory() {
        assertEquals(
            SubtitleErrorType.DNS,
            ThaiSubtitleManager.classifySubtitleError(UnknownHostException("api.subdl.com"), provider = "SubDL").first
        )
        assertEquals(
            SubtitleErrorType.TIMEOUT,
            ThaiSubtitleManager.classifySubtitleError(SocketTimeoutException("timeout"), provider = "SubDL").first
        )
        assertEquals(
            SubtitleErrorType.TLS,
            ThaiSubtitleManager.classifySubtitleError(SSLHandshakeException("trust anchor"), provider = "OpenSubtitles").first
        )
        assertEquals(
            SubtitleErrorType.OFFLINE,
            ThaiSubtitleManager.classifySubtitleError(ConnectException("Network is unreachable"), provider = "SubDL").first
        )
        assertEquals(
            SubtitleErrorType.AUTH_QUOTA,
            ThaiSubtitleManager.classifySubtitleError(null, httpCode = 401, provider = "OpenSubtitles").first
        )
        assertEquals(
            SubtitleErrorType.AUTH_QUOTA,
            ThaiSubtitleManager.classifySubtitleError(null, httpCode = 403, provider = "SubDL").first
        )
        assertEquals(
            SubtitleErrorType.AUTH_QUOTA,
            ThaiSubtitleManager.classifySubtitleError(null, httpCode = 429, provider = "OpenSubtitles").first
        )
        assertEquals(
            SubtitleErrorType.NOT_FOUND,
            ThaiSubtitleManager.classifySubtitleError(null, httpCode = 404, provider = "SubDL").first
        )
        assertEquals(
            SubtitleErrorType.SIZE_EXCEEDED,
            ThaiSubtitleManager.classifySubtitleError(
                ThaiSubtitleManager.SubtitleSizeExceededException("too big"),
                provider = "SubDL"
            ).first
        )
    }

    @Test
    fun streamToTempFile_acceptsValidAndDeletesOversized() {
        val dir = Files.createTempDirectory("daotv_sub_stream_test").toFile()
        try {
            val okFile = File(dir, "ok.srt")
            val validPayload = "1\n00:00:01,000 --> 00:00:02,000\nสวัสดี\n".toByteArray(Charsets.UTF_8)
            ThaiSubtitleManager.streamToTempFile(ByteArrayInputStream(validPayload), okFile, maxBytes = 2L * 1024L * 1024L)
            assertTrue(okFile.exists())
            assertEquals(validPayload.size.toLong(), okFile.length())

            val bigFile = File(dir, "big.srt")
            val oversized = ByteArray(1024) { 0x41 }
            var threw = false
            try {
                ThaiSubtitleManager.streamToTempFile(ByteArrayInputStream(oversized), bigFile, maxBytes = 512L)
            } catch (_: ThaiSubtitleManager.SubtitleSizeExceededException) {
                threw = true
            }
            assertTrue("Oversized download must throw SubtitleSizeExceededException", threw)
            assertFalse("Partial oversized temp file must be deleted", bigFile.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun pruneSubtitleCache_enforcesMaxFilesAndMaxBytes() {
        val dir = Files.createTempDirectory("daotv_sub_prune_test").toFile()
        try {
            val now = System.currentTimeMillis()
            for (i in 1..25) {
                val f = File(dir, "sub_$i.tmp")
                f.writeBytes(ByteArray(100))
                f.setLastModified(now + i * 1000L)
            }
            val deletedByCount = ThaiSubtitleManager.pruneSubtitleCache(dir, maxFiles = 20, maxBytes = 10L * 1024L * 1024L)
            assertEquals(5, deletedByCount)
            assertEquals(20, dir.listFiles()?.size ?: 0)

            val deletedByBytes = ThaiSubtitleManager.pruneSubtitleCache(dir, maxFiles = 20, maxBytes = 550L)
            assertEquals(15, deletedByBytes)
            assertEquals(5, dir.listFiles()?.size ?: 0)
        } finally {
            dir.deleteRecursively()
        }
    }
}
