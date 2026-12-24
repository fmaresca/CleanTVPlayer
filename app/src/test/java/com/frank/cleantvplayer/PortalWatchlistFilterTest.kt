package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.WatchLaterRepository
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalWatchlistFilterTest {

    @Test
    fun testIsWatchListHeaderDetectsWatchlistVariants() {
        assertTrue(WatchLaterRepository.isWatchListHeader("My Watch List"))
        assertTrue(WatchLaterRepository.isWatchListHeader("  my watchlist "))
        assertTrue(WatchLaterRepository.isWatchListHeader("🕒 Watch Later"))
        assertFalse(WatchLaterRepository.isWatchListHeader("My Favorites"))
        assertFalse(WatchLaterRepository.isWatchListHeader("Noteworthy"))
    }
}
