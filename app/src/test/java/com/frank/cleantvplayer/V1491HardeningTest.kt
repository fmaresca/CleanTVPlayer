package com.frank.cleantvplayer

import android.content.pm.ServiceInfo
import android.os.Build
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.dvr.DvrFallbackWorker
import com.frank.cleantvplayer.subtitles.SubtitleSearchQuery
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import com.frank.cleantvplayer.ui.PlaybackDeepLinkActivity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class V1491HardeningTest {

    @Test
    fun testDvrFallbackWorkerForegroundServiceTypeOnApi29Plus() {
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            DvrFallbackWorker.computeForegroundServiceType(Build.VERSION_CODES.Q)
        )
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            DvrFallbackWorker.computeForegroundServiceType(35)
        )
        assertEquals(
            0,
            DvrFallbackWorker.computeForegroundServiceType(Build.VERSION_CODES.P)
        )
    }

    @Test
    fun testPlaybackDeepLinkActivityParameterValidation() {
        // Valid deep link with http(s) streamUrl and streamId
        val valid = PlaybackDeepLinkActivity.parseDeepLinkParams(
            scheme = "daotv",
            host = "playback",
            params = mapOf(
                "streamId" to "42",
                "title" to "Breaking\nNews",
                "isLive" to "true",
                "mediaType" to "LIVE",
                "streamUrl" to "https://cdn.example.com/live.m3u8"
            )
        )
        assertNotNull(valid)
        assertEquals(42, valid!!.streamId)
        assertEquals("Breaking News", valid.title)
        assertTrue(valid.isLive)
        assertEquals("LIVE", valid.mediaType)
        assertEquals("https://cdn.example.com/live.m3u8", valid.streamUrl)

        // Reject file:// streamUrl even when streamId is valid (strips unsafe URL)
        val strippedFileUrl = PlaybackDeepLinkActivity.parseDeepLinkParams(
            scheme = "daotv",
            host = "playback",
            params = mapOf(
                "streamId" to "42",
                "streamUrl" to "file:///data/data/com.frank.cleantvplayer/files/secret"
            )
        )
        assertNotNull(strippedFileUrl)
        assertNull(strippedFileUrl!!.streamUrl)

        // Reject deep link with only file:// streamUrl and no streamId
        val rejected = PlaybackDeepLinkActivity.parseDeepLinkParams(
            scheme = "daotv",
            host = "playback",
            params = mapOf(
                "streamUrl" to "file:///etc/passwd"
            )
        )
        assertNull(rejected)

        // Reject invalid scheme/host
        assertNull(
            PlaybackDeepLinkActivity.parseDeepLinkParams(
                scheme = "http",
                host = "playback",
                params = mapOf("streamId" to "42")
            )
        )
    }

    @Test
    fun testThaiSubtitleManagerZipSizeCapEnforcement() {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.putNextEntry(ZipEntry("oversized.srt"))
            zos.write(ByteArray(2048) { 'A'.code.toByte() })
            zos.closeEntry()
        }
        val zipBytes = baos.toByteArray()
        val manager = ThaiSubtitleManager()

        // Should succeed when within limit
        val ok = manager.extractSubtitleFromZip(
            zipBytes,
            SubtitleSearchQuery(title = "Test"),
            maxEntryBytes = 4096,
            maxTotalBytes = 8192
        )
        assertNotNull(ok)
        assertEquals(2048, ok!!.second.size)

        // Should throw when exceeding per-entry cap
        var threwEntryLimit = false
        try {
            manager.extractSubtitleFromZip(
                zipBytes,
                SubtitleSearchQuery(title = "Test"),
                maxEntryBytes = 1024,
                maxTotalBytes = 8192
            )
        } catch (_: IllegalStateException) {
            threwEntryLimit = true
        }
        assertTrue(threwEntryLimit)

        // Should throw when exceeding total archive cap
        var threwTotalLimit = false
        try {
            manager.extractSubtitleFromZip(
                zipBytes,
                SubtitleSearchQuery(title = "Test"),
                maxEntryBytes = 4096,
                maxTotalBytes = 1024
            )
        } catch (_: IllegalStateException) {
            threwTotalLimit = true
        }
        assertTrue(threwTotalLimit)
    }

    @Test
    fun testMediaApiClientDoesNotRetryNonIdempotentPost() {
        var postCalls = 0
        var getCalls = 0

        val client = OkHttpClient.Builder()
            .addInterceptor(MediaApiClient.buildRetryInterceptor(retryBaseDelayMs = 0L))
            .addInterceptor { chain ->
                val req = chain.request()
                if (req.method == "POST") postCalls++ else getCalls++
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(503)
                    .message("Service Unavailable")
                    .body("{}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        // Non-idempotent POST must execute only once (no retries on 503)
        val postReq = Request.Builder()
            .url("https://api.example.com/login")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(postReq).execute().use { resp ->
            assertEquals(503, resp.code)
        }
        assertEquals(1, postCalls)

        // Idempotent GET should retry up to 3 attempts on 503
        val getReq = Request.Builder()
            .url("https://api.example.com/status")
            .get()
            .build()
        client.newCall(getReq).execute().use { resp ->
            assertEquals(503, resp.code)
        }
        assertEquals(3, getCalls)
    }
}
