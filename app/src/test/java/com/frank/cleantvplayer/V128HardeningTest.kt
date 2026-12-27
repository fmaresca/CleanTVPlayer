package com.frank.cleantvplayer

import com.frank.cleantvplayer.playback.LiveChannelEntry
import com.frank.cleantvplayer.playback.LiveChannelRingBuffer
import com.frank.cleantvplayer.playback.LiveZapListBuilder
import com.frank.cleantvplayer.subtitles.ThaiSubtitleManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class V128HardeningTest {

    private fun srcFile(rel: String): File =
        File("src/$rel").takeIf { it.exists() } ?: File("app/src/$rel")

    @Test
    fun channelRecall_AtoBtoC_recallsBThenC_andClearsOnReset() {
        val buf = LiveChannelRingBuffer()
        val a = LiveChannelEntry("https://a/live.m3u8", "A", 1, userAgent = "UA-A", httpReferrer = "https://refA")
        val b = LiveChannelEntry("https://b/live.m3u8", "B", 2, userAgent = "UA-B", httpReferrer = "https://refB")
        val c = LiveChannelEntry("https://c/live.m3u8", "C", 3, userAgent = "UA-C", httpReferrer = "https://refC")

        buf.seedIfEmpty(a)
        assertNull(buf.peekPrevious())

        buf.transition(oldEntry = a, newEntry = b)
        assertEquals("A", buf.peekPrevious()?.title)

        buf.transition(oldEntry = b, newEntry = c)
        assertEquals("B", buf.peekPrevious()?.title)

        // First LAST -> B (carries headers)
        val flip1 = buf.flipDebounced(nowMs = 1_000L, minIntervalMs = 250L)
        assertNotNull(flip1)
        assertEquals("B", flip1?.title)
        assertEquals("UA-B", flip1?.userAgent)
        assertEquals("https://refB", flip1?.httpReferrer)

        // Repeat burst within 250ms ignored
        assertNull(buf.flipDebounced(nowMs = 1_150L, minIntervalMs = 250L))

        // Second LAST after debounce -> C
        val flip2 = buf.flipDebounced(nowMs = 1_300L, minIntervalMs = 250L)
        assertEquals("C", flip2?.title)

        // onNewIntent clear() drops prior session recall
        buf.clear()
        assertNull(buf.peekPrevious())
        assertNull(buf.flipDebounced(nowMs = 2_000L, minIntervalMs = 250L))
    }

    @Test
    fun zapListBuilder_deduplicatesAllThreePairsAndFiltersHidden() {
        val items = listOf(
            LiveChannelEntry("https://prov/1.m3u8", "Prov 1", 10),
            LiveChannelEntry("https://prov/1-dup.m3u8", "Prov 1 Same ID", 10),
            LiveChannelEntry("https://prov/1.m3u8", "Prov 1 Same URL", 11),
            LiveChannelEntry("https://prov/1.m3u8", "Imp Same URL as Prov", -1, isImported = true),
            LiveChannelEntry("https://imp/x.m3u8", "Imp X", -1, userAgent = "UA-X", isImported = true),
            LiveChannelEntry("https://imp/x.m3u8", "Imp X Dup", -1, isImported = true),
            LiveChannelEntry("https://prov/hidden.m3u8", "Hidden", 99)
        )
        val out = LiveZapListBuilder.build(items, hiddenKeys = setOf("id:99"), dedupe = true)
        assertEquals(listOf("Prov 1", "Imp X"), out.map { it.title })
        assertEquals("UA-X", out[1].userAgent)
    }

    @Test
    fun isThaiCacheFile_stripsUtf8Prefix_requiresSubExt_andRejectsDvrAndSaf() {
        assertTrue(ThaiSubtitleManager.isThaiCacheFile(File("subdl_movie.srt")))
        assertTrue(ThaiSubtitleManager.isThaiCacheFile(File("utf8_subdl_movie.srt")))
        assertTrue(ThaiSubtitleManager.isThaiCacheFile(File("utf8_opensubtitles_ep1.vtt")))
        assertTrue(ThaiSubtitleManager.isThaiCacheFile(File("ai_translated_123.srt")))
        assertTrue(ThaiSubtitleManager.isThaiCacheFile(File("utf8_thai_show.ass")))
        assertTrue(ThaiSubtitleManager.isThaiCacheFile(File("th_drama.srt")))
        assertTrue(ThaiSubtitleManager.isThaiCacheFile(File("en_source.srt")))

        // Must reject non-subtitle extensions and DVR/SAF/user files
        assertFalse(ThaiSubtitleManager.isThaiCacheFile(File("ai_notes.txt")))
        assertFalse(ThaiSubtitleManager.isThaiCacheFile(File("en_readme.json")))
        assertFalse(ThaiSubtitleManager.isThaiCacheFile(File("News_Recording_170000.srt")))
        assertFalse(ThaiSubtitleManager.isThaiCacheFile(File("saf_import_123456.srt")))
        assertFalse(ThaiSubtitleManager.isThaiCacheFile(File("utf8_saf_import_123456.srt")))
    }

    @Test
    fun playbackActivity_wiringVerifiedForRecallKeyRepeatPane2AndFailover() {
        val src = srcFile("main/java/com/frank/cleantvplayer/ui/PlaybackActivity.kt").readText()
        assertFalse("Split previousLiveChannel field must be removed", src.contains("previousLiveChannel"))
        assertTrue(src.contains("KeyEvent.KEYCODE_LAST_CHANNEL, 186"))
        assertTrue(src.contains("event.repeatCount == 0"))
        assertTrue(src.contains("if (isMultiView && focusedPane == 2)"))
        assertTrue(src.contains("refreshLiveEpgBanner("))
        assertTrue(src.contains("liveChannelRingBuffer.clear()"))
        assertTrue(src.contains("consecutiveUrlErrors2"))
        assertTrue(src.contains("altUa2"))
    }
}
