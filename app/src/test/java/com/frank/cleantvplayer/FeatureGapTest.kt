package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.ChannelSortMode
import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.ReminderItem
import com.frank.cleantvplayer.util.SettingsBackup
import com.frank.cleantvplayer.util.SubtitleStylePreferences
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureGapTest {

    @Test
    fun testChannelSortingModes() {
        val ch1 = Channel(streamId = 1, name = "Zebra TV", streamType = "News")
        val ch2 = Channel(streamId = 2, name = "Alpha News", streamType = "General")
        val ch3 = Channel(streamId = 3, name = "Beta Sports", streamType = "Sports")

        val list = listOf(ch1, ch2, ch3)

        // A-Z sort
        val azSorted = list.sortedBy { it.name.lowercase() }
        assertEquals("Alpha News", azSorted[0].name)
        assertEquals("Beta Sports", azSorted[1].name)
        assertEquals("Zebra TV", azSorted[2].name)

        // Category sort
        val catSorted = list.sortedWith(compareBy<Channel> { it.streamType ?: "Other" }.thenBy { it.name.lowercase() })
        assertEquals("General", catSorted[0].streamType)
        assertEquals("News", catSorted[1].streamType)
        assertEquals("Sports", catSorted[2].streamType)
    }

    @Test
    fun testSettingsBackupSerialization() {
        val gson = Gson()
        val fav = FavoriteRecord(
            id = "101",
            title = "Test Movie",
            type = "MOVIE",
            streamId = 101
        )
        val reminder = ReminderItem(
            id = "rem_1",
            channelId = "1",
            channelName = "Ch 1",
            programTitle = "Morning News",
            startEpochMs = 1700000000000L
        )

        val backup = SettingsBackup(
            version = 1,
            favorites = listOf(fav),
            hiddenChannels = listOf("99"),
            sortMode = ChannelSortMode.A_TO_Z.name,
            reminders = listOf(reminder),
            searchHistory = listOf("action", "comedy"),
            subtitleStyles = mapOf("size" to "Large", "color" to "Yellow"),
            bufferPreset = "Large",
            fallbackToggles = mapOf("aggressive_retry" to true)
        )

        val json = gson.toJson(backup)
        assertNotNull(json)
        assertTrue(json.contains("Test Movie"))
        assertTrue(json.contains("Morning News"))
        assertTrue(json.contains("A_TO_Z"))

        val restored = gson.fromJson(json, SettingsBackup::class.java)
        assertEquals(1, restored.favorites?.size)
        assertEquals("Test Movie", restored.favorites?.get(0)?.title)
        assertEquals(1, restored.reminders?.size)
        assertEquals("A_TO_Z", restored.sortMode)
        assertEquals("Large", restored.bufferPreset)
    }

    @Test
    fun testSubtitleStyleConstants() {
        assertEquals("Small", SubtitleStylePreferences.SIZE_SMALL)
        assertEquals("Medium", SubtitleStylePreferences.SIZE_MEDIUM)
        assertEquals("Large", SubtitleStylePreferences.SIZE_LARGE)
        assertEquals("White", SubtitleStylePreferences.COLOR_WHITE)
        assertEquals("Yellow", SubtitleStylePreferences.COLOR_YELLOW)
        assertEquals("Cyan", SubtitleStylePreferences.COLOR_CYAN)
    }

    @Test
    fun testHomeScreenTimestampParsing() {
        // Epoch seconds
        val epochSec = com.frank.cleantvplayer.tv.HomeScreenProgramSync.parseTimestamp("1732924800", "UTC")
        assertEquals(1732924800000L, epochSec)

        // Epoch ms
        val epochMs = com.frank.cleantvplayer.tv.HomeScreenProgramSync.parseTimestamp("1732924800000", "UTC")
        assertEquals(1732924800000L, epochMs)

        // Null / blank
        val nullResult = com.frank.cleantvplayer.tv.HomeScreenProgramSync.parseTimestamp("", null)
        assertEquals(null, nullResult)

        // Diagnostics model
        val diag = com.frank.cleantvplayer.tv.HomeScreenDiagnostics(
            enabled = true,
            publishedChannels = 42,
            publishedPrograms = 150,
            lastSyncTimestamp = 1732924800000L,
            lastSyncResult = "OK (boot)"
        )
        assertTrue(diag.enabled)
        assertEquals(42, diag.publishedChannels)
        assertEquals(150, diag.publishedPrograms)
        assertEquals("OK (boot)", diag.lastSyncResult)
    }

    @Test
    fun testEpgCategoryGroupingFromTags() {
        val tags = listOf(
            com.frank.cleantvplayer.data.Tag(id = "ALL", name = "ALL"),
            com.frank.cleantvplayer.data.Tag(id = "FAVORITES", name = "FAVORITES"),
            com.frank.cleantvplayer.data.Tag(id = "ALL_EVENT_CHANNELS", name = "ALL EVENT CHANNELS"),
            com.frank.cleantvplayer.data.Tag(id = "SPORTS", name = "SPORTS"),
            com.frank.cleantvplayer.data.Tag(id = "UK", name = "UK")
        )
        val channels = listOf(
            Channel(streamId = 1, name = "Fav Channel", streamType = "1", tags = "uk, sports"),
            Channel(streamId = 2, name = "Netflix Event", streamType = "1", tags = "all event channels"),
            Channel(streamId = 3, name = "Sky Sports", streamType = "1", tags = "UK, Sports, Sky Sports UK"),
            Channel(streamId = 4, name = "ESPN", streamType = "1", tags = "sports"),
            Channel(streamId = 5, name = "No Tag", streamType = "1", tags = "")
        )

        val groups = com.frank.cleantvplayer.data.EpgCategoryHelper.groupChannels(
            channels = channels,
            tags = tags,
            isFavorite = { it.streamId == 1 }
        )

        assertEquals(listOf("★ Favorites", "ALL EVENT CHANNELS", "SPORTS", "UK", "Other"), groups.map { it.title })
        assertEquals(1, groups[0].channels.size)
        assertEquals(1, groups[1].channels.size)
        assertEquals(1, groups[2].channels.size)
        assertEquals(1, groups[3].channels.size)
        assertEquals(1, groups[4].channels.size)
    }
}
