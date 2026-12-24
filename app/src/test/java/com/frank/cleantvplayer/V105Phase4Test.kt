package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.EpgTimestampNormalizer
import com.frank.cleantvplayer.ui.TvNavActionType
import com.frank.cleantvplayer.ui.TvNavRailCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class V105Phase4Test {

    @Test
    fun classifyBody_rejectsErrorObjectsHtmlAndEmptyWrappers() {
        assertEquals(EpgTimestampNormalizer.BodyClass.ERROR_OBJECT, EpgTimestampNormalizer.classifyBody("""{"error":"unauthorized"}"""))
        assertEquals(EpgTimestampNormalizer.BodyClass.WRAPPER_EMPTY, EpgTimestampNormalizer.classifyBody("""{"data":[]}"""))
        assertEquals(EpgTimestampNormalizer.BodyClass.HTML, EpgTimestampNormalizer.classifyBody("<!DOCTYPE html><html><body>Login</body></html>"))
        assertEquals(EpgTimestampNormalizer.BodyClass.EMPTY, EpgTimestampNormalizer.classifyBody(""))
        assertEquals(EpgTimestampNormalizer.BodyClass.WRAPPER_DATA, EpgTimestampNormalizer.classifyBody("""{"data":[{"stream_id":1,"name":"CBS"}]}"""))
        assertEquals(EpgTimestampNormalizer.BodyClass.ARRAY, EpgTimestampNormalizer.classifyBody("""[{"stream_id":1,"name":"CBS"}]"""))
    }

    @Test
    fun parseChannelObject_mergesAllArraysAndPrefersProgramTitle() {
        val raw = """
            [{
              "stream_id": 99,
              "name": "CNN HD",
              "schedule": [],
              "programs": [
                {"id":"p1","name":"CNN HD","program_title":"Evening News","start":"2026-12-21 19:00","end":"2026-12-21 20:00"}
              ]
            }]
        """.trimIndent()
        val (channels, stats) = EpgTimestampNormalizer.parseChannelListWithStats(raw)
        assertEquals(EpgTimestampNormalizer.BodyClass.ARRAY, stats.bodyClass)
        assertEquals(1, channels.size)
        assertEquals(1, channels[0].programs.size)
        assertEquals("Evening News", channels[0].programs[0].title)
    }

    @Test
    fun parseEpochMs_naiveDefaultsToDeviceTimezone() {
        val expected = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getDefault()
        }.parse("2026-12-21 19:30:00")!!.time
        val actual = EpgTimestampNormalizer.parseEpochMs("2026-12-21 19:30:00")
        assertEquals(expected, actual)
    }

    @Test
    fun normalizeChannelName_stripsSuffixesAndNormalizesAmpersand() {
        assertEquals("hgtv", EpgCategoryHelper.normalizeChannelName("HGTV HD"))
        assertEquals("arts and entertainment", EpgCategoryHelper.normalizeChannelName("Arts & Entertainment FHD"))
        assertEquals("espn", EpgCategoryHelper.normalizeChannelName("ESPN 4K East"))
    }

    @Test
    fun enrichChannelsWithCachedEpg_populatesBareFavoriteRecords() {
        val bareFav = listOf(Channel(streamId = 10, name = "CBS HD"))
        val pool = listOf(
            Channel(
                streamId = 10,
                name = "CBS",
                programs = listOf(EpgProgram(id = "e1", title = "60 Minutes", startEpochMs = 1000L, endEpochMs = 2000L))
            )
        )
        val enriched = EpgCategoryHelper.enrichChannelsWithCachedEpg(bareFav, pool)
        assertEquals(1, enriched[0].programs.size)
        assertEquals("60 Minutes", enriched[0].programs[0].title)
    }

    @Test
    fun failureBackoff_startsAt5MinAndCapsAt60Min() {
        assertEquals(0L, EpgCategoryHelper.computeFailureBackoffMs(0))
        assertEquals(5L * 60_000L, EpgCategoryHelper.computeFailureBackoffMs(1))
        assertEquals(10L * 60_000L, EpgCategoryHelper.computeFailureBackoffMs(2))
        assertEquals(60L * 60_000L, EpgCategoryHelper.computeFailureBackoffMs(8))
    }

    @Test
    fun tvNavRail_deadClickSweep_allBrowseTargetsUseBrowseCategory() {
        val browseIds = setOf("home", "favorite_live", "favorites", "movies", "series", "live", "dvr")
        val items = TvNavRailCatalog.browseItems.filter { it.id in browseIds }
        assertEquals(browseIds.size, items.size)
        assertTrue(items.all { it.actionType == TvNavActionType.BROWSE_CATEGORY })
    }
}
