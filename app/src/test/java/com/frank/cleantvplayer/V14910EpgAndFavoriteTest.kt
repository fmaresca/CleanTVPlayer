package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.EpgSanitizer
import com.frank.cleantvplayer.util.ChannelLogoHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V14910EpgAndFavoriteTest {

    @Test
    fun cwNewYorkDisplaysPix11ClarificationAndPreservesId() {
        val ch = Channel(
            streamId = 800,
            name = "The CW New York",
            channelId = "CW NEW YORK NY WPIX",
            programs = listOf(EpgProgram(title = "PIX11 Morning News at 7am", startEpochMs = 1000L, endEpochMs = 5000L))
        )
        assertEquals("800", ch.id)
        assertEquals("The CW New York (PIX11)", EpgSanitizer.displayChannelName(ch))
        assertFalse(EpgSanitizer.hasMismatchedEpgSource(ch))
        assertEquals("PIX11 Morning News at 7am", EpgSanitizer.currentProgram(ch, 2000L)?.title)
    }

    @Test
    fun mismatchedWpntAndKstcEpgSourcesAreSuppressed() {
        val tntUk = Channel(
            streamId = 1133,
            name = "TNT Sports 2 (FHD|50hz|5.1Sound) | UK",
            channelId = "22 THE POINT PITTSBURGH PA WPNT",
            programs = listOf(EpgProgram(title = "Paid Programming", startEpochMs = 1000L, endEpochMs = 5000L))
        )
        assertTrue(EpgSanitizer.hasMismatchedEpgSource(tntUk))
        assertTrue(EpgSanitizer.effectivePrograms(tntUk).isEmpty())
        assertNull(EpgSanitizer.currentProgram(tntUk))

        val kstcMismatch = Channel(
            streamId = 9999,
            name = "Random Channel",
            channelId = "45TV MINNEAPOLIS MN KSTC",
            programs = listOf(EpgProgram(title = "Paid Programming"))
        )
        assertTrue(EpgSanitizer.hasMismatchedEpgSource(kstcMismatch))
        assertTrue(EpgSanitizer.effectivePrograms(kstcMismatch).isEmpty())
    }

    @Test
    fun dummySelfNamedScheduleIsSuppressedForHonestNoGuideFallback() {
        val cwAtlanta = Channel(
            streamId = 5594,
            name = "The CW Atlanta",
            channelId = "CW ATLANTA GA WUPA",
            programs = listOf(EpgProgram(title = "The CW Atlanta"))
        )
        assertTrue(EpgSanitizer.effectivePrograms(cwAtlanta).isEmpty())
        assertNull(EpgSanitizer.currentProgram(cwAtlanta))
    }

    @Test
    fun channelLogoInitialsExtractCleanly() {
        assertEquals("TWC", ChannelLogoHelper.extractInitials("The Weather Channel | USA"))
        assertEquals("ACCU", ChannelLogoHelper.extractInitials("Accuweather | USA"))
        assertEquals("PIXL", ChannelLogoHelper.extractInitials("PIXL | USA"))
    }
}
