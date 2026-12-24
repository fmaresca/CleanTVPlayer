package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.ServerFavoriteEntry
import com.frank.cleantvplayer.data.ServerFavoritesResult
import com.frank.cleantvplayer.data.StationInfoResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V107Phase6Test {

    @Test
    fun reconcileFavorites_tombstoneBlocksServerResurrection() {
        val localMap = mutableMapOf<String, FavoriteRecord>()
        val serverResult = ServerFavoritesResult(
            isAuthoritative = true,
            entries = listOf(
                ServerFavoriteEntry(id = "101", streamId = 101, type = "LIVE", title = "News One"),
                ServerFavoriteEntry(id = "102", streamId = 102, type = "LIVE", title = "Sports HD")
            )
        )
        val channels = listOf(
            Channel(streamId = 101, name = "News One", isFavorite = true),
            Channel(streamId = 102, name = "Sports HD", isFavorite = true)
        )

        val (added, removed) = FavoritesRepository.reconcileFavorites(
            favoritesMap = localMap,
            pendingOps = emptyList(),
            serverResult = serverResult,
            loadedChannels = channels,
            isTombstoned = { type, id -> type.equals("LIVE", true) && id == "101" }
        )

        assertEquals(1, added)
        assertEquals(0, removed)
        assertFalse("Tombstoned favorite must NOT be resurrected", localMap.containsKey("101"))
        assertTrue(localMap.containsKey("102"))
    }

    @Test
    fun stationInfoResolver_sortsUpcomingAndSurfacesDescription() {
        val now = 1_700_000_000_000L
        val pool = listOf(
            Channel(
                streamId = 77,
                name = "CNN",
                programs = listOf(
                    EpgProgram(id = "p3", title = "Late Show", description = "Late recap", startEpochMs = now + 7_200_000L, endEpochMs = now + 10_800_000L),
                    EpgProgram(id = "p1", title = "Live Now", description = "Breaking coverage", startEpochMs = now - 600_000L, endEpochMs = now + 600_000L),
                    EpgProgram(id = "p2", title = "Next Up", description = "Evening brief", startEpochMs = now + 600_000L, endEpochMs = now + 4_200_000L)
                )
            )
        )
        val info = StationInfoResolver.resolve(Channel(streamId = 77, name = "CNN"), pool, now)
        assertEquals("Live Now", info.nowProgram?.title)
        assertEquals("Next Up", info.nextProgram?.title)
        assertEquals("Late Show", info.nextNextProgram?.title)
        assertEquals("Breaking coverage", info.description)
        val banner = info.formatBannerLines("CNN")
        assertTrue(banner.contains("Breaking coverage"))
        assertTrue(banner.contains("Next: Next Up"))
    }
}
