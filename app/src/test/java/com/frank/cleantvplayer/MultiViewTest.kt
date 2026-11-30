package com.frank.cleantvplayer

import com.frank.cleantvplayer.ui.MultiViewPickerItem
import com.frank.cleantvplayer.ui.PlaybackActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MultiViewTest {

    @Test
    fun testIntentExtrasConstants() {
        assertEquals("extra_start_multiview", PlaybackActivity.EXTRA_START_MULTIVIEW)
        assertEquals("extra_second_stream_url", PlaybackActivity.EXTRA_SECOND_STREAM_URL)
        assertEquals("extra_second_title", PlaybackActivity.EXTRA_SECOND_TITLE)
        assertEquals("extra_second_stream_id", PlaybackActivity.EXTRA_SECOND_STREAM_ID)
        assertEquals("extra_second_is_imported", PlaybackActivity.EXTRA_SECOND_IS_IMPORTED)
        assertEquals("extra_second_poster_url", PlaybackActivity.EXTRA_SECOND_POSTER_URL)
    }

    @Test
    fun testMultiViewPickerItemConstruction() {
        val item = MultiViewPickerItem(
            title = "DW English (1080p)",
            streamUrl = "https://amagi.tv/dw.m3u8",
            streamId = 13,
            isImported = false,
            logoUrl = "https://example.com/dw.png",
            epgNow = "DW News Live"
        )
        assertEquals("DW English (1080p)", item.title)
        assertEquals("https://amagi.tv/dw.m3u8", item.streamUrl)
        assertEquals(13, item.streamId)
        assertFalse(item.isImported)
        assertEquals("https://example.com/dw.png", item.logoUrl)
        assertEquals("DW News Live", item.epgNow)
    }

    @Test
    fun testMultiViewChannelFiltering() {
        val channels = listOf(
            MultiViewPickerItem("Channel 1", "https://example.com/ch1.m3u8", 1, false, null, "Prog 1"),
            MultiViewPickerItem("Channel 2", "https://example.com/ch2.m3u8", 2, false, null, "Prog 2"),
            MultiViewPickerItem("Channel 3", "https://example.com/ch3.m3u8", 3, true, null, "Prog 3")
        )

        val excludeId = 1
        val excludeUrl = "https://example.com/ch1.m3u8"

        val filtered = channels.filter {
            it.streamId != excludeId && it.streamUrl != excludeUrl
        }

        assertEquals(2, filtered.size)
        assertFalse(filtered.any { it.streamId == 1 })
        assertTrue(filtered.any { it.streamId == 2 })
        assertTrue(filtered.any { it.streamId == 3 })
    }
}
