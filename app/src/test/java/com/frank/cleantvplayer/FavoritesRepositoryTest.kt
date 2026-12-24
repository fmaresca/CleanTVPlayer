package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.PendingFavoriteOp
import com.frank.cleantvplayer.data.ServerFavoriteEntry
import com.frank.cleantvplayer.data.ServerFavoritesResult
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoritesRepositoryTest {

    private val gson = Gson()

    @Test
    fun testPendingSyncQueueCoalescesLatestActionPerStream() {
        val pending = LinkedHashMap<String, PendingFavoriteOp>()

        FavoritesRepository.coalescePendingOp(
            pending,
            PendingFavoriteOp(id = "101", streamId = 101, type = "LIVE", action = 1, timestampMs = 1000L)
        )
        FavoritesRepository.coalescePendingOp(
            pending,
            PendingFavoriteOp(id = "101", streamId = 101, type = "LIVE", action = 2, timestampMs = 2000L)
        )

        assertEquals(1, pending.size)
        val op = pending[FavoritesRepository.pendingOpKey("LIVE", 101)]!!
        assertEquals(2, op.action)
        assertEquals(2000L, op.timestampMs)

        // Separate media type with same numeric ID is tracked independently
        FavoritesRepository.coalescePendingOp(
            pending,
            PendingFavoriteOp(id = "101", streamId = 101, type = "MOVIE", action = 1, timestampMs = 3000L)
        )
        assertEquals(2, pending.size)
        assertEquals(1, pending[FavoritesRepository.pendingOpKey("MOVIE", 101)]?.action)
    }

    @Test
    fun testTwoWayMergeAddsServerChannelsPreservesImportedAndPendingAdds() {
        val favoritesMap = linkedMapOf(
            // Local provider favorite that is still on server
            "10" to FavoriteRecord(id = "10", title = "Channel 10", type = "LIVE", streamId = 10),
            // Local provider favorite removed on server, with NO pending add -> should be pruned
            "20" to FavoriteRecord(id = "20", title = "Channel 20", type = "LIVE", streamId = 20),
            // Local provider favorite NOT yet on server, WITH pending add -> MUST be preserved
            "30" to FavoriteRecord(id = "30", title = "Channel 30", type = "LIVE", streamId = 30),
            // Imported M3U favorite (no provider streamId) -> MUST be preserved
            "m3u_abc" to FavoriteRecord(id = "m3u_abc", title = "Imported News", type = "LIVE", streamId = null, streamUrl = "http://m3u/1.m3u8")
        )

        val pendingOps = listOf(
            PendingFavoriteOp(id = "30", streamId = 30, type = "LIVE", action = 1, timestampMs = 5000L)
        )

        val loadedChannels = listOf(
            Channel(streamId = 10, name = "Channel 10", logoUrl = "http://img/10.png", streamUrl = "http://live/10"),
            Channel(streamId = 40, name = "BBC World", logoUrl = "http://img/40.png", streamUrl = "http://live/40", isFavorite = true),
            Channel(streamId = 50, name = "CNN", logoUrl = "http://img/50.png", streamUrl = "http://live/50", isFavorite = false)
        )

        val serverResult = ServerFavoritesResult(
            isAuthoritative = true,
            entries = listOf(
                ServerFavoriteEntry(id = "10", streamId = 10, type = "LIVE"),
                ServerFavoriteEntry(id = "40", streamId = 40, type = "LIVE")
            ),
            statusCode = 200
        )

        val (added, removed) = FavoritesRepository.reconcileFavorites(
            favoritesMap = favoritesMap,
            pendingOps = pendingOps,
            serverResult = serverResult,
            loadedChannels = loadedChannels
        )

        assertEquals(1, added)
        assertEquals(1, removed)
        assertTrue(favoritesMap.containsKey("10"))
        assertFalse(favoritesMap.containsKey("20"))
        assertTrue(favoritesMap.containsKey("30"))
        assertTrue(favoritesMap.containsKey("m3u_abc"))
        assertTrue(favoritesMap.containsKey("40"))
        assertEquals("BBC World", favoritesMap["40"]?.title)
        assertEquals("http://img/40.png", favoritesMap["40"]?.posterUrl)
        assertEquals("http://live/40", favoritesMap["40"]?.streamUrl)
        assertFalse(favoritesMap.containsKey("50"))
    }

    @Test
    fun testNonAuthoritativeServerPullNeverWipesLocalFavorites() {
        val favoritesMap = linkedMapOf(
            "10" to FavoriteRecord(id = "10", title = "Channel 10", type = "LIVE", streamId = 10),
            "20" to FavoriteRecord(id = "20", title = "Channel 20", type = "LIVE", streamId = 20)
        )

        val nonAuthResult = ServerFavoritesResult(
            isAuthoritative = false,
            entries = emptyList(),
            statusCode = 404,
            errorMessage = "HTTP 404: Not Found"
        )

        val (added, removed) = FavoritesRepository.reconcileFavorites(
            favoritesMap = favoritesMap,
            pendingOps = emptyList(),
            serverResult = nonAuthResult,
            loadedChannels = emptyList()
        )

        assertEquals(0, added)
        assertEquals(0, removed)
        assertEquals(2, favoritesMap.size)
        assertTrue(favoritesMap.containsKey("10"))
        assertTrue(favoritesMap.containsKey("20"))
    }

    @Test
    fun testChannelIsFavoriteDeserializationAndServerFavoritesParsing() {
        val chTrue = gson.fromJson("""{"stream_id": 12, "name": "HBO", "is_favorite": true}""", Channel::class.java)
        val chAlt = gson.fromJson("""{"stream_id": 13, "name": "ESPN", "favorite": true}""", Channel::class.java)
        val chOmitted = gson.fromJson("""{"stream_id": 14, "name": "CNN"}""", Channel::class.java)

        assertEquals(true, chTrue.isFavorite)
        assertEquals(true, chAlt.isFavorite)
        assertNull(chOmitted.isFavorite)

        val wrappedJson = """{"data": [{"stream_id": 101, "name": "News 1", "title_type": 1}, {"title_id": 202, "title": "Action Movie", "title_type": 0}]}"""
        val parsed = MediaApiClient.parseServerFavoritesJson(wrappedJson)!!
        assertEquals(2, parsed.size)
        assertEquals(101, parsed[0].streamId)
        assertEquals("LIVE", parsed[0].type)
        assertEquals(202, parsed[1].streamId)
        assertEquals("MOVIE", parsed[1].type)
    }
}
