package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.EpgSanitizer
import com.frank.cleantvplayer.data.JumpBackInStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class V1579JumpBackInTest {

    @Test
    fun progressMathAndRemainingLabels() {
        val start = 1_000_000L
        val end = start + 3_600_000L
        assertEquals(0, JumpBackInStore.computeProgressPercent(start, end, start))
        assertEquals(50, JumpBackInStore.computeProgressPercent(start, end, start + 1_800_000L))
        assertEquals(100, JumpBackInStore.computeProgressPercent(start, end, end + 5_000L))
        assertEquals(0, JumpBackInStore.computeProgressPercent(end, start, start))

        assertEquals("30m left", JumpBackInStore.formatRemaining(end, start + 1_800_000L))
        assertEquals("1h 15m left", JumpBackInStore.formatRemaining(start + 75 * 60_000L, start))
        assertEquals("Ending", JumpBackInStore.formatRemaining(start, start + 1_000L))
        assertEquals("████░░░░", JumpBackInStore.buildProgressBar(50, 8))
    }

    @Test
    fun nextProgramReturnsUpcomingAfterCurrent() {
        val now = 100_000L
        val ch = Channel(
            streamId = 7,
            name = "Test TV",
            programs = listOf(
                EpgProgram(title = "Current Show", startEpochMs = 50_000L, endEpochMs = 150_000L),
                EpgProgram(title = "Up Next Show", startEpochMs = 150_000L, endEpochMs = 250_000L)
            )
        )
        assertEquals("Current Show", EpgSanitizer.currentProgram(ch, now)?.title)
        assertEquals("Up Next Show", EpgSanitizer.nextProgram(ch, now)?.title)
        assertNull(EpgSanitizer.nextProgram(ch, 260_000L))
    }
}
