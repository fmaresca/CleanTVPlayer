package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.LoginRequest
import com.frank.cleantvplayer.data.LoginResponse
import com.frank.cleantvplayer.data.ServerFavoriteEntry
import com.frank.cleantvplayer.data.ServerFavoritesResult
import com.frank.cleantvplayer.data.StationInfoResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V108Phase7Test {

    @Test
    fun loginModels_toString_redactsPasswordAndToken() {
        val req = LoginRequest("frank@example.com", "mySuperSecret123")
        assertFalse(req.toString().contains("mySuperSecret123"))
        assertTrue(req.toString().contains("[redacted]"))

        val res = LoginResponse(token = "tok_live_secret_9876", error = 0, message = "OK")
        assertFalse(res.toString().contains("tok_live_secret_9876"))
        assertTrue(res.toString().contains("hasToken=true"))
    }

    @Test
    fun authOriginAndAutoLoginGate_enforcesOptInOriginAndLogout() {
        val o1 = AuthRepository.originOf("https://api.example.com/api/v4")
        val o2 = AuthRepository.originOf("https://api.example.com:443/other")
        val o3 = AuthRepository.originOf("https://evil.example.org/api")
        assertEquals(o1, o2)
        assertTrue(AuthRepository.isOriginMatch(o1, o2))
        assertFalse(AuthRepository.isOriginMatch(o1, o3))
        assertTrue(AuthRepository.isOriginMatch(null, o1)) // legacy upgrade pre-backfill

        // Auto-login allowed only when all 7 guards pass
        assertTrue(AuthRepository.shouldAutoLogin(true, true, true, true, false, false, false))
        assertFalse("Opt-out blocks auto-login", AuthRepository.shouldAutoLogin(false, true, true, true, false, false, false))
        assertFalse("Origin mismatch blocks auto-login", AuthRepository.shouldAutoLogin(true, true, true, false, false, false, false))
        assertFalse("Logout blocks auto-login", AuthRepository.shouldAutoLogin(true, true, true, true, true, false, false))
        assertFalse("require_manual_login blocks auto-login", AuthRepository.shouldAutoLogin(true, true, true, true, false, true, false))
        assertFalse("Second attempt in process blocked", AuthRepository.shouldAutoLogin(true, true, true, true, false, false, true))
    }

    @Test
    fun epgCategoryHelper_shouldFetchYesterday_onlyInRolloverWindow() {
        assertTrue(EpgCategoryHelper.shouldFetchYesterday(0))
        assertTrue(EpgCategoryHelper.shouldFetchYesterday(3))
        assertFalse(EpgCategoryHelper.shouldFetchYesterday(4))
        assertFalse(EpgCategoryHelper.shouldFetchYesterday(19))
    }

    @Test
    fun stationInfoResolver_gapShowsNextNeverGuideUnavailable() {
        val now = 1_700_000_000_000L
        val pool = listOf(
            Channel(
                streamId = 300,
                name = "PBS",
                programs = listOf(
                    EpgProgram(id = "n1", title = "Nature", description = "Wildlife", startEpochMs = now + 900_000L, endEpochMs = now + 4_500_000L)
                )
            )
        )
        val info = StationInfoResolver.resolve(Channel(streamId = 300, name = "PBS HD"), pool, now)
        assertNull(info.nowProgram)
        assertEquals("Nature", info.nextProgram?.title)
        val banner = info.formatBannerLines("PBS")
        assertTrue(banner.contains("Next: Nature"))
        assertFalse(banner.contains("Guide unavailable"))
    }

    @Test
    fun tombstone_blocksMultipleRemovedIdsFromResurrecting() {
        val localMap = mutableMapOf<String, FavoriteRecord>()
        val server = ServerFavoritesResult(
            isAuthoritative = true,
            entries = listOf(
                ServerFavoriteEntry(id = "A", streamId = 1, type = "LIVE", title = "Chan A"),
                ServerFavoriteEntry(id = "B", streamId = 2, type = "LIVE", title = "Chan B"),
                ServerFavoriteEntry(id = "C", streamId = 3, type = "LIVE", title = "Chan C")
            )
        )
        val tombstoned = setOf("LIVE:A", "LIVE:B")
        val (added, _) = FavoritesRepository.reconcileFavorites(
            favoritesMap = localMap,
            pendingOps = emptyList(),
            serverResult = server,
            isTombstoned = { t, id -> "${t.uppercase()}:$id" in tombstoned }
        )
        assertEquals(1, added)
        assertFalse(localMap.containsKey("A"))
        assertFalse(localMap.containsKey("B"))
        assertTrue(localMap.containsKey("C"))
    }
}
