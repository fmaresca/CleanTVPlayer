package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgGroup
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.LiveSportsHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V15710LiveSportsTest {

    @Test
    fun sportsDetectionMatchesSportsAndRejectsNonSports() {
        assertTrue(LiveSportsHelper.isSportsGroupTitle("US Sports"))
        assertTrue(LiveSportsHelper.isSportsGroupTitle("Premier League"))
        assertFalse(LiveSportsHelper.isSportsGroupTitle("Kids & Cartoons"))
        assertFalse(LiveSportsHelper.isSportsGroupTitle("Documentaries"))

        assertTrue(LiveSportsHelper.isSportsChannel(Channel(streamId = 1, name = "ESPN HD")))
        assertFalse(LiveSportsHelper.isSportsChannel(Channel(streamId = 2, name = "Cooking Channel")))
    }

    @Test
    fun liveSportsNowPrioritizesCurrentlyAiringChannels() {
        val now = 100_000L
        val groups = listOf(
            EpgGroup(
                title = "Sports",
                channels = listOf(
                    Channel(streamId = 10, name = "Alpha Sports", programs = emptyList()),
                    Channel(
                        streamId = 11,
                        name = "Zeta Sports",
                        programs = listOf(EpgProgram(title = "Live Match", startEpochMs = 50_000L, endEpochMs = 200_000L))
                    )
                )
            ),
            EpgGroup(
                title = "Movies",
                channels = listOf(Channel(streamId = 20, name = "Cinema 1"))
            )
        )
        val live = LiveSportsHelper.getLiveSportsNow(groups, now)
        assertEquals(2, live.size)
        assertEquals(11, live[0].first.streamId) // airing now comes first
        assertEquals(10, live[1].first.streamId)
    }
}
