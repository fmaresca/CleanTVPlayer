package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.ServerFavoriteEntry
import com.frank.cleantvplayer.data.ServerFavoritesResult
import com.frank.cleantvplayer.data.StationInfoResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V109Phase8Test {

    @Test
    fun stationInfoResolver_coveringGapAndEmptyFixtures() {
        val now = 1_700_001_000_000L
        val pool = listOf(
            Channel(
                streamId = 1,
                name = "CBS",
                programs = listOf(
                    EpgProgram(id = "c1", title = "Evening News", description = "Top stories", startEpochMs = now - 600_000L, endEpochMs = now + 600_000L),
                    EpgProgram(id = "c2", title = "Late Show", description = "Comedy", startEpochMs = now + 600_000L, endEpochMs = now + 4_200_000L)
                )
            ),
            Channel(
                streamId = 2,
                name = "PBS",
                programs = listOf(
                    EpgProgram(id = "p1", title = "Nova", description = "Science", startEpochMs = now + 1_200_000L, endEpochMs = now + 4_800_000L)
                )
            )
        )

        val covering = StationInfoResolver.resolve(Channel(streamId = 1, name = "CBS HD"), pool, now)
        assertEquals("Evening News", covering.nowProgram?.title)
        assertEquals("Late Show", covering.nextProgram?.title)
        assertEquals("Top stories", covering.description)

        val gap = StationInfoResolver.resolve(Channel(streamId = 2, name = "PBS"), pool, now)
        assertNull(gap.nowProgram)
        assertEquals("Nova", gap.nextProgram?.title)
        assertTrue(gap.formatBannerLines("PBS").contains("Next: Nova"))
        assertFalse(gap.formatBannerLines("PBS").contains("Guide unavailable"))

        val empty = StationInfoResolver.resolve(Channel(streamId = 999, name = "Unknown"), pool, now)
        assertNull(empty.nowProgram)
        assertNull(empty.nextProgram)
        assertTrue(empty.formatBannerLines("Unknown").contains("Guide unavailable"))
    }

    @Test
    fun authOriginMigration_blankOrNullMatchesOnceOnDefaultOrigin() {
        val defOrigin = AuthRepository.originOf("https://api.example.com/api")
        assertTrue(AuthRepository.isOriginMatch(null, defOrigin))
        assertTrue(AuthRepository.isOriginMatch("", defOrigin))
        assertTrue(AuthRepository.isOriginMatch("   ", defOrigin))
        assertFalse(AuthRepository.isOriginMatch("https://other.example.com:443", defOrigin))
    }

    @Test
    fun epgRollover_yesterdayGate() {
        assertTrue(EpgCategoryHelper.shouldFetchYesterday(0))
        assertTrue(EpgCategoryHelper.shouldFetchYesterday(2))
        assertFalse(EpgCategoryHelper.shouldFetchYesterday(5))
    }

    @Test
    fun tombstone_regressionCheck() {
        val localMap = mutableMapOf<String, FavoriteRecord>()
        val server = ServerFavoritesResult(
            isAuthoritative = true,
            entries = listOf(ServerFavoriteEntry(id = "77", streamId = 77, type = "LIVE", title = "Removed"))
        )
        val (added, _) = FavoritesRepository.reconcileFavorites(
            favoritesMap = localMap,
            pendingOps = emptyList(),
            serverResult = server,
            isTombstoned = { t, id -> t.equals("LIVE", true) && id == "77" }
        )
        assertEquals(0, added)
        assertFalse(localMap.containsKey("77"))
    }
}
