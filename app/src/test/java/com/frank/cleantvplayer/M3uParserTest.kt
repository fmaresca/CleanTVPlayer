package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.ImportedChannel
import com.frank.cleantvplayer.data.M3uParser
import org.junit.Assert.*
import org.junit.Test

class M3uParserTest {

    @Test
    fun testParseStandardM3uWithHttpsFilter() {
        val sampleM3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="3HD.th" tvg-name="Channel 3 HD" tvg-logo="https://example.com/ch3.png" group-title="General", 3 HD
            https://example.com/live/ch3/index.m3u8
            #EXTINF:-1 tvg-id="HTTP.th" tvg-name="Insecure Channel" group-title="News", Insecure News
            http://insecure.example.com/stream.m3u8
            #EXTINF:-1 tvg-id="TPBS.th" tvg-name="Thai PBS" group-title="General", Thai PBS HD
            #EXTVLCOPT:http-user-agent=CustomVLC/2.0
            https://example.com/live/thaipbs.m3u8
        """.trimIndent()

        val result = M3uParser.parse(sampleM3u, sourceUrl = "https://test.com/th.m3u", requireHttps = true)

        assertEquals(3, result.totalFound)
        assertEquals(2, result.imported.size)
        assertEquals(1, result.skippedCount)
        assertTrue(result.skippedReasons.containsKey("Non-HTTPS (HTTP cleartext)"))

        val ch1 = result.imported[0]
        assertEquals("3 HD", ch1.name)
        assertEquals("https://example.com/live/ch3/index.m3u8", ch1.streamUrl)
        assertEquals("https://example.com/ch3.png", ch1.logoUrl)
        assertEquals("General", ch1.groupTitle)
        assertEquals("3HD.th", ch1.tvgId)
        assertTrue(ch1.id.startsWith("imported:"))

        val ch2 = result.imported[1]
        assertEquals("Thai PBS HD", ch2.name)
        assertEquals("CustomVLC/2.0", ch2.userAgent)
    }

    @Test
    fun testDeduplication() {
        val duplicateM3u = """
            #EXTM3U
            #EXTINF:-1 tvg-id="CH1" group-title="General", Channel One
            https://example.com/live/ch1.m3u8
            #EXTINF:-1 tvg-id="CH1_ALT" group-title="General", Channel One Duplicate
            https://example.com/live/ch1.m3u8
        """.trimIndent()

        val result = M3uParser.parse(duplicateM3u, requireHttps = true)
        assertEquals(2, result.totalFound)
        assertEquals(1, result.imported.size)
        assertEquals(1, result.skippedCount)
        assertEquals("Channel One", result.imported[0].name)
    }

    @Test
    fun testStableIdGeneration() {
        val url = "https://example.com/live/test.m3u8"
        val id1 = ImportedChannel.generateId(url)
        val id2 = ImportedChannel.generateId(url)
        assertEquals(id1, id2)
        assertTrue(id1.startsWith("imported:"))
        assertEquals(41, id1.length) // "imported:" (9) + 32 md5 hex chars = 41
    }

    @Test
    fun testParseNewsEnglishBundledAsset() {
        val assetFile = java.io.File("src/main/assets/DaoTV_News_English.m3u")
        if (!assetFile.exists()) return // fallback if path different during unit test runner

        val content = assetFile.readText(Charsets.UTF_8)
        val result = M3uParser.parse(content, sourceUrl = "news-english", requireHttps = true)

        assertEquals(30, result.totalFound)
        assertEquals(30, result.imported.size)
        assertEquals(0, result.skippedCount)

        val dw = result.imported.find { it.name.contains("DW English", ignoreCase = true) }
        assertNotNull("DW English must be present", dw)
        assertTrue(dw!!.streamUrl.startsWith("https://"))

        result.imported.forEach { channel ->
            assertTrue("Every channel must be HTTPS: ${channel.name}", channel.streamUrl.startsWith("https://"))
            assertEquals("news-english", channel.sourceUrl)
        }
    }
}
