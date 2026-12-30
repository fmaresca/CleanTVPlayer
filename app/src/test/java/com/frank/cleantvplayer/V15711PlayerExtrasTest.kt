package com.frank.cleantvplayer

import com.frank.cleantvplayer.playback.PlayerExtrasHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V15711PlayerExtrasTest {

    @Test
    fun boundedReconnectBackoffRespectsMaxAttemptsAndCaps() {
        assertTrue(PlayerExtrasHelper.shouldRetryReconnect(0))
        assertTrue(PlayerExtrasHelper.shouldRetryReconnect(1))
        assertTrue(PlayerExtrasHelper.shouldRetryReconnect(2))
        assertFalse(PlayerExtrasHelper.shouldRetryReconnect(3))
        assertFalse(PlayerExtrasHelper.shouldRetryReconnect(-1))

        assertEquals(1_500L, PlayerExtrasHelper.reconnectDelayMs(0))
        assertEquals(3_000L, PlayerExtrasHelper.reconnectDelayMs(1))
        assertEquals(6_000L, PlayerExtrasHelper.reconnectDelayMs(2))
        assertEquals(12_000L, PlayerExtrasHelper.reconnectDelayMs(4))
    }

    @Test
    fun healthBadgeClassifiesGoodFairPoor() {
        assertTrue(PlayerExtrasHelper.formatHealthBadge(0, 4500).contains("Good"))
        assertTrue(PlayerExtrasHelper.formatHealthBadge(12, 3000).contains("Fair"))
        assertTrue(PlayerExtrasHelper.formatHealthBadge(40, 2000).contains("Poor"))
        assertTrue(PlayerExtrasHelper.formatHealthBadge(0, 300).contains("Poor"))
    }
}
