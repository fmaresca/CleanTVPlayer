package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.GlobalSearchHelper
import com.frank.cleantvplayer.data.MediaCategory
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.PortalMirrorHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PortalMirrorAndSearchTest {

    @Test
    fun testPortalRowOrderingAndViewAllRule() {
        val shuffled = listOf(
            MediaCategory(header = "Recent Episodes"),
            MediaCategory(header = "Most Popular"),
            MediaCategory(header = "Noteworthy"),
            MediaCategory(header = "Critically Acclaimed"),
            MediaCategory(header = "My Favorites"),
            MediaCategory(header = "New Movie Arrivals"),
            MediaCategory(header = "Continue Watching"),
            MediaCategory(header = "Recently Added Movies")
        )

        val ordered = PortalMirrorHelper.orderPortalCategories(shuffled)
        assertEquals(
            listOf(
                "Noteworthy",
                "Continue Watching",
                "My Favorites",
                "Critically Acclaimed",
                "Most Popular",
                "New Movie Arrivals",
                "Recently Added Movies",
                "Recent Episodes"
            ),
            ordered.map { it.header }
        )

        // First four must NOT show View All
        assertFalse(PortalMirrorHelper.shouldShowViewAll("Noteworthy"))
        assertFalse(PortalMirrorHelper.shouldShowViewAll("Continue Watching"))
        assertFalse(PortalMirrorHelper.shouldShowViewAll("My Favorites"))
        assertFalse(PortalMirrorHelper.shouldShowViewAll("Critically Acclaimed"))

        // Last four MUST show View All
        assertTrue(PortalMirrorHelper.shouldShowViewAll("Most Popular"))
        assertTrue(PortalMirrorHelper.shouldShowViewAll("New Movie Arrivals"))
        assertTrue(PortalMirrorHelper.shouldShowViewAll("Recently Added Movies"))
        assertTrue(PortalMirrorHelper.shouldShowViewAll("Recent Episodes"))
    }

    @Test
    fun testExactMatchSortedFirst() {
        val items = listOf(
            MediaItem(title = "The Brutalist: Behind the Scenes"),
            MediaItem(title = "Another Brutalist Film"),
            MediaItem(title = "The Brutalist")
        )
        val sorted = GlobalSearchHelper.sortExactFirst(items, "the brutalist") { it.title }
        assertEquals("The Brutalist", sorted[0].title)
        assertEquals("The Brutalist: Behind the Scenes", sorted[1].title)
        assertEquals("Another Brutalist Film", sorted[2].title)
    }
}
