package com.frank.cleantvplayer

import com.frank.cleantvplayer.cast.CastManager
import com.frank.cleantvplayer.data.M3uParser
import com.frank.cleantvplayer.data.ProviderConfigLoader
import com.frank.cleantvplayer.ui.PlaybackActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BugFixVerificationTest {

    private fun readAsset(fileName: String): String {
        val candidates = listOf(
            File("src/main/assets/$fileName"),
            File("app/src/main/assets/$fileName")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Asset $fileName not found from cwd=${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun testProviderConfigLoaderWithAndWithoutBom() {
        val assetText = readAsset("provider_config.json")
        assertFalse("provider_config.json must not start with UTF-8 BOM", assetText.startsWith('\uFEFF'))

        val parsedClean = ProviderConfigLoader.parseConfigJson(assetText)
        assertTrue(parsedClean.baseUrl.isNotBlank())
        assertTrue(parsedClean.userAgent.isNotBlank())

        val parsedWithBom = ProviderConfigLoader.parseConfigJson("\uFEFF$assetText")
        assertEquals(parsedClean.baseUrl, parsedWithBom.baseUrl)
        assertEquals(parsedClean.userAgent, parsedWithBom.userAgent)
    }

    @Test
    fun testM3uParserNewsEnglishAndHttpReferrer() {
        val assetM3u = readAsset("DaoTV_News_English.m3u")
        val assetResult = M3uParser.parse(assetM3u, sourceUrl = "news-english", requireHttps = true)
        assertTrue("Expected bundled news channels to be parsed", assetResult.imported.isNotEmpty())
        val bbcAfrica = assetResult.imported.firstOrNull { it.streamUrl.contains(".mpd", ignoreCase = true) }
        assertNotNull("Expected DASH (.mpd) channel in DaoTV_News_English.m3u", bbcAfrica)

        val referrerSample = """
            #EXTM3U
            #EXTINF:-1 tvg-id="REF1" http-referrer="https://player.example.com/embed" group-title="News", Ref Attr Channel
            https://cdn.example.com/live/ref1.m3u8
            #EXTINF:-1 tvg-id="REF2" group-title="News", Ref VlcOpt Channel
            #EXTVLCOPT:http-referrer=https://vlc.example.com/watch
            https://cdn.example.com/live/ref2.m3u8
        """.trimIndent()

        val refResult = M3uParser.parse(referrerSample, requireHttps = true)
        assertEquals(2, refResult.imported.size)
        assertEquals("https://player.example.com/embed", refResult.imported[0].httpReferrer)
        assertEquals("https://vlc.example.com/watch", refResult.imported[1].httpReferrer)
    }

    @Test
    fun testCastManagerDetectContentType() {
        assertEquals(
            "application/x-mpegURL",
            CastManager.detectContentType("https://example.com/live/stream.m3u8?token=abc#frag", isLive = true)
        )
        assertEquals(
            "application/dash+xml",
            CastManager.detectContentType("https://example.com/dash/manifest.mpd?foo=1", isLive = true)
        )
        assertEquals(
            "video/mp4",
            CastManager.detectContentType("https://example.com/vod/movie.mp4", isLive = false)
        )
        assertEquals(
            "video/mp4",
            CastManager.detectContentType("https://example.com/vod/movie.m4v?hd=1", isLive = false)
        )
        assertEquals(
            "video/x-matroska",
            CastManager.detectContentType("https://example.com/vod/movie.mkv", isLive = false)
        )
        assertEquals(
            "video/webm",
            CastManager.detectContentType("https://example.com/vod/clip.webm", isLive = false)
        )
        assertEquals(
            "video/mp2t",
            CastManager.detectContentType("https://example.com/live/seg.ts", isLive = true)
        )
        assertEquals(
            "application/x-mpegURL",
            CastManager.detectContentType("https://example.com/live/extensionless", isLive = true)
        )
        assertEquals(
            "video/mp4",
            CastManager.detectContentType("https://example.com/vod/extensionless", isLive = false)
        )
    }

    @Test
    fun testPlaybackBufferClampingEdgeCases() {
        val raisedMin = PlaybackActivity.clampBufferDurations(
            minBufferMs = 1000,
            maxBufferMs = 10000,
            bufferForPlaybackMs = 3000,
            bufferForPlaybackAfterRebufferMs = 5000
        )
        assertEquals(5000, raisedMin.minBufferMs)
        assertEquals(10000, raisedMin.maxBufferMs)
        assertEquals(3000, raisedMin.bufferForPlaybackMs)
        assertEquals(5000, raisedMin.bufferForPlaybackAfterRebufferMs)

        val raisedMax = PlaybackActivity.clampBufferDurations(
            minBufferMs = 15000,
            maxBufferMs = 8000,
            bufferForPlaybackMs = 2000,
            bufferForPlaybackAfterRebufferMs = 4000
        )
        assertEquals(15000, raisedMax.minBufferMs)
        assertEquals(15000, raisedMax.maxBufferMs)

        val negativeInputs = PlaybackActivity.clampBufferDurations(
            minBufferMs = -500,
            maxBufferMs = -100,
            bufferForPlaybackMs = -200,
            bufferForPlaybackAfterRebufferMs = -300
        )
        assertEquals(0, negativeInputs.minBufferMs)
        assertEquals(0, negativeInputs.maxBufferMs)
        assertEquals(0, negativeInputs.bufferForPlaybackMs)
        assertEquals(0, negativeInputs.bufferForPlaybackAfterRebufferMs)
    }
}
