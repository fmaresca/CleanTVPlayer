package com.frank.cleantvplayer

import com.frank.cleantvplayer.subtitles.SubtitlePipelineConfig
import com.frank.cleantvplayer.subtitles.SubtitleSearchQuery
import com.frank.cleantvplayer.subtitles.SubtitleStatus
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import com.frank.cleantvplayer.ui.TvNavRailCatalog
import com.frank.cleantvplayer.util.ChannelLogoHelper
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class V14916AuditFixTest {

    private fun buildZipBytes(vararg entries: Pair<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    @Test
    fun step1_subdlAuthFailureEmitsErrorAndDoesNotCacheFailure() {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(401)
                    .message("Unauthorized")
                    .body("{\"error\":\"unauthorized\"}".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val tempDir = Files.createTempDirectory("sub_auth_err").toFile()
        try {
            val config = SubtitlePipelineConfig(
                subdlApiKey = "test-subdl-key",
                subdlBaseUrl = "https://api.subdl.example",
                openSubtitlesApiKey = "",
                geminiApiKey = ""
            )
            val manager = ThaiSubtitleManager(
                config = config,
                httpClient = client,
                retryBaseDelayMs = 1L
            )
            val statuses = mutableListOf<SubtitleStatus>()
            val result = runBlocking {
                manager.fetchThaiSubtitle(
                    SubtitleSearchQuery(title = "Test Movie"),
                    tempDir
                ) { statuses.add(it) }
            }
            assertNull(result)
            assertTrue(statuses.lastOrNull() is SubtitleStatus.Error)
            assertEquals(0, tempDir.listFiles()?.size ?: 0)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun step1_providerSubtitle401RefreshesOnceAndRetriesOnce() {
        val capturedAuthHeaders = mutableListOf<String?>()
        val capturedUserAgents = mutableListOf<String?>()
        var subtitleAttempts = 0

        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                val url = req.url.toString()
                if (url.contains("/subs/en.srt")) {
                    subtitleAttempts++
                    capturedAuthHeaders.add(req.header("Authorization"))
                    capturedUserAgents.add(req.header("User-Agent"))
                    if (subtitleAttempts == 1) {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(401)
                            .message("Unauthorized")
                            .body("".toResponseBody(null))
                            .build()
                    } else {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body("1\n00:00:01,000 --> 00:00:02,000\nHello\n".toResponseBody("text/plain".toMediaType()))
                            .build()
                    }
                } else {
                    Response.Builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"candidates":[{"content":{"parts":[{"text":"[{\"i\":0,\"text\":\"สวัสดี\"}]"}]}}]}""".toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
            .build()

        val tempDir = Files.createTempDirectory("sub_refresh").toFile()
        try {
            var token = "stale-token"
            var refreshCalls = 0
            val baseUrl = "https://provider.example"
            val config = SubtitlePipelineConfig(
                subdlApiKey = "",
                openSubtitlesApiKey = "",
                geminiApiKey = "test-gemini-key",
                geminiBaseUrl = "https://gemini.example"
            )
            val manager = ThaiSubtitleManager(
                config = config,
                httpClient = client,
                retryBaseDelayMs = 1L,
                providerHosts = setOf("provider.example"),
                providerHeadersProvider = {
                    mapOf(
                        "User-Agent" to "viutvapp/1.12 LH",
                        "Referer" to baseUrl,
                        "Authorization" to "Bearer $token"
                    )
                },
                onRefreshProviderAuth = {
                    refreshCalls++
                    token = "fresh-token"
                    true
                }
            )
            val result = runBlocking {
                manager.fetchThaiSubtitle(
                    SubtitleSearchQuery(
                        title = "Provider Movie",
                        fallbackEnglishSubtitleUrl = "$baseUrl/subs/en.srt"
                    ),
                    tempDir
                )
            }
            assertNotNull(result)
            assertEquals(1, refreshCalls)
            assertEquals(2, subtitleAttempts)
            assertEquals(listOf("Bearer stale-token", "Bearer fresh-token"), capturedAuthHeaders)
            assertEquals(listOf("viutvapp/1.12 LH", "viutvapp/1.12 LH"), capturedUserAgents)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun step1_directSrtAndZipExtractionParity() {
        val manager = ThaiSubtitleManager()
        val srtBytes = "1\n00:00:01,000 --> 00:00:02,000\nสวัสดี\n".toByteArray(Charsets.UTF_8)
        val zipBytes = buildZipBytes(
            "readme.nfo" to "info".toByteArray(),
            "movie.th.srt" to srtBytes
        )
        val extracted = manager.extractSubtitleFromZip(zipBytes, SubtitleSearchQuery(title = "Movie"))
        assertNotNull(extracted)
        assertEquals("srt", extracted?.first)
        assertTrue(String(extracted!!.second, Charsets.UTF_8).contains("สวัสดี"))
    }

    @Test
    fun step2_channelLogoHelperUsesDistinctTvAndPhoneTargetSizes() {
        val tvSize = ChannelLogoHelper.resolveTargetLogoSizePx(isTv = true)
        val phoneSize = ChannelLogoHelper.resolveTargetLogoSizePx(isTv = false)
        assertEquals(626 to 352, tvSize)
        assertEquals(480 to 320, phoneSize)
        assertTrue(tvSize.first >= 313 * 2)
        assertTrue(tvSize.second >= 176 * 2)
    }

    @Test
    fun step3_myWatchListRemovedFromTvNavRailCatalog() {
        assertFalse(TvNavRailCatalog.browseItems.any { it.id == "watchlist_row" || it.label.contains("Watch List", ignoreCase = true) })
    }
}
