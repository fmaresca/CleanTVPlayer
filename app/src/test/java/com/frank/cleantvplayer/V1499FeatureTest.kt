package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.SearchMatcher
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V1499FeatureTest {

    @Test
    fun channelParsesChannelIdAndEpgProgramNameAlternate() {
        val json = """
            {
              "stream_id": 251,
              "name": "WABC",
              "channel_id": "ABC NEW YORK NY WABC",
              "stream_type": "US Locals",
              "tags": "uslocals,news",
              "schedule": [
                {
                  "id": "p1",
                  "name": "Eyewitness News at 6",
                  "startEpochMs": 1000,
                  "endEpochMs": 2000
                }
              ]
            }
        """.trimIndent()

        val channel = Gson().fromJson(json, Channel::class.java)
        assertEquals("ABC NEW YORK NY WABC", channel.channelId)
        assertEquals(1, channel.programs.size)
        assertEquals("Eyewitness News at 6", channel.programs[0].title)
    }

    @Test
    fun searchMatcherFindsNewYorkByCallsignAndChannelId() {
        val wabc = Channel(
            streamId = 251,
            name = "ABC 7",
            channelId = "ABC NEW YORK NY WABC",
            streamType = "US Locals",
            programs = listOf(EpgProgram(title = "Eyewitness News"))
        )
        val wwor = Channel(
            streamId = 252,
            name = "My9",
            channelId = "MYTV SECAUCUS NJ WWOR",
            streamType = "US Locals"
        )
        val laChannel = Channel(
            streamId = 300,
            name = "KABC",
            channelId = "ABC LOS ANGELES CA KABC",
            streamType = "US Locals"
        )

        assertTrue(SearchMatcher.matchesChannel(wabc, "New York"))
        assertTrue(SearchMatcher.matchesChannel(wwor, "New York"))
        assertFalse(SearchMatcher.matchesChannel(laChannel, "New York"))
        assertTrue(SearchMatcher.matchesChannel(wabc, "Eyewitness"))
        assertTrue(SearchMatcher.matchesChannel(wabc, "251"))
        assertTrue(SearchMatcher.matchesChannel(laChannel, "3", listPositionOneBased = 3))
    }

    @Test
    fun searchMatcherIsDiacriticAndCaseInsensitive() {
        assertTrue(SearchMatcher.matchesText("cafe", "Café Noir"))
        assertTrue(SearchMatcher.matchesText("NEW YORK", "abc new york wabc"))
    }
}
