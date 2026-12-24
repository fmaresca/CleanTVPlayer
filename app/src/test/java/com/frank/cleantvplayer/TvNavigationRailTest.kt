package com.frank.cleantvplayer

import com.frank.cleantvplayer.ui.MainBrowseFragment
import com.frank.cleantvplayer.ui.TvNavActionType
import com.frank.cleantvplayer.ui.TvNavEntry
import com.frank.cleantvplayer.ui.TvNavRailCatalog
import com.frank.cleantvplayer.util.DeviceModeManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvNavigationRailTest {

    @Test
    fun tvNavRailExposesAllBrowseAndAllFifteenSettingsItems() {
        val expectedBrowse = listOf(
            "Search",
            "Home",
            "Continue Watching",
            "Favorite Live TV",
            "Favorites",
            "New Episodes",
            "Movies",
            "Shows & Series",
            "Live Channels",
            "DVR Recordings"
        )
        val expectedSettings = listOf(
            "Check for Updates",
            "Live TV EPG Guide",
            "DVR Scheduler & Manager",
            "Manage Continue Watching",
            "Browse by Category",
            "Channel Options (Sort & Hide)",
            "Import channels (M3U)",
            "Account & Subscription",
            "Customer Support",
            "Backup & Restore Settings",
            "Clear Cache",
            "DaoTV Labs & Fallbacks",
            "Interface Mode (TV / Phone)",
            "Backend Diagnostics",
            "Report Bugs",
            "Server Settings",
            "Logout",
            "Exit"
        )

        assertEquals(expectedBrowse, TvNavRailCatalog.browseItems.map { it.label })
        assertEquals(18, TvNavRailCatalog.settingsItems.size)
        assertEquals(expectedSettings, TvNavRailCatalog.settingsItems.map { it.label })

        val entries = TvNavRailCatalog.buildEntries()
        val headers = entries.filterIsInstance<TvNavEntry.SectionHeader>().map { it.title }
        assertEquals(listOf("Browse & Quick Jump", "Menu & Settings"), headers)

        val menuItems = entries.filterIsInstance<TvNavEntry.MenuItem>()
        assertEquals(expectedBrowse.size + expectedSettings.size, menuItems.size)
        assertTrue(
            menuItems.filter { it.label in expectedSettings }
                .all { it.actionType == TvNavActionType.MENU_ACTION && it.target == it.label }
        )
    }

    @Test
    fun scrollToCategoryResolvesExpectedHeaderIds() {
        assertNull(MainBrowseFragment.resolveTargetHeaderId("home"))
        assertEquals(10L, MainBrowseFragment.resolveTargetHeaderId("continue_watching"))
        assertEquals(49L, MainBrowseFragment.resolveTargetHeaderId("favorite_live"))
        assertEquals(50L, MainBrowseFragment.resolveTargetHeaderId("favorites"))
        assertEquals(200L, MainBrowseFragment.resolveTargetHeaderId("movies"))
        assertEquals(201L, MainBrowseFragment.resolveTargetHeaderId("series"))
        assertEquals(202L, MainBrowseFragment.resolveTargetHeaderId("live"))
        assertEquals(500L, MainBrowseFragment.resolveTargetHeaderId("dvr"))
        assertEquals(600L, MainBrowseFragment.resolveTargetHeaderId("imported"))
        assertEquals(999L, MainBrowseFragment.resolveTargetHeaderId("settings"))
    }

    @Test
    fun deviceModeManagerConstantsAreDistinct() {
        val modes = setOf(DeviceModeManager.MODE_AUTO, DeviceModeManager.MODE_TV, DeviceModeManager.MODE_PHONE)
        assertEquals(3, modes.size)
        assertEquals("tv", DeviceModeManager.MODE_TV)
        assertEquals("phone", DeviceModeManager.MODE_PHONE)
    }
}
