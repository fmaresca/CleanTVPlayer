package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.EpgSanitizer
import com.frank.cleantvplayer.ui.search.ScopedSearchActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V14911HardeningTest {

    @Test
    fun epgSanitizerFiltersMultiSlotChannelNamePlaceholders() {
        val multiSlotDummy = Channel(
            streamId = 81,
            name = "TBS | USA",
            channelId = "US: TBS EAST",
            programs = listOf(
                EpgProgram(title = "TBS | USA", startEpochMs = 1000L, endEpochMs = 2000L),
                EpgProgram(title = "  tbs | usa ", startEpochMs = 2000L, endEpochMs = 3000L),
                EpgProgram(title = "", startEpochMs = 3000L, endEpochMs = 4000L)
            )
        )
        assertTrue(EpgSanitizer.effectivePrograms(multiSlotDummy).isEmpty())
        assertNull(EpgSanitizer.currentProgram(multiSlotDummy, 1500L))
    }

    @Test
    fun epgSanitizerFiltersDisplayNamePlaceholderAndKeepsRealPrograms() {
        val mixed = Channel(
            streamId = 800,
            name = "The CW New York",
            channelId = "CW NEW YORK NY WPIX",
            programs = listOf(
                EpgProgram(title = "The CW New York (PIX11)", startEpochMs = 1000L, endEpochMs = 2000L),
                EpgProgram(title = "PIX11 Morning News at 7am", startEpochMs = 2000L, endEpochMs = 5000L)
            )
        )
        val filtered = EpgSanitizer.effectivePrograms(mixed)
        assertEquals(1, filtered.size)
        assertEquals("PIX11 Morning News at 7am", filtered[0].title)
    }

    @Test
    fun scopedSearchQuerySanitizationCapsLengthAndStripsControlChars() {
        val longInput = "  news\u0000" + "a".repeat(200)
        val sanitized = ScopedSearchActivity.sanitizeQuery(longInput)
        assertEquals(120, sanitized?.length)
        assertFalse(sanitized!!.contains('\u0000'))
        assertNull(ScopedSearchActivity.sanitizeQuery("   \u0007  "))
        assertTrue(ScopedSearchActivity.CAT_LIVE in ScopedSearchActivity.ALLOWED_CATEGORIES)
    }
}
