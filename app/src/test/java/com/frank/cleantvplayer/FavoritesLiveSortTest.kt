package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.FavoritesRepository
import org.junit.Assert.assertEquals
import org.junit.Test

class FavoritesLiveSortTest {

    @Test
    fun testFilterAndSortLiveChannelsExcludesNonLiveAndSortsAlphabetically() {
        val records = listOf(
            FavoriteRecord(id = "10", title = "  zeta News  ", type = "LIVE", streamId = 10, posterUrl = "https://img/z.png", streamUrl = "https://stream/z.m3u8"),
            FavoriteRecord(id = "20", title = "A Quiet Place", type = "MOVIE", streamId = 20),
            FavoriteRecord(id = "30", title = "bbc World", type = "live", streamId = 30, posterUrl = "https://img/b.png", streamUrl = "https://stream/b.m3u8"),
            FavoriteRecord(id = "40", title = "Breaking Bad", type = "SERIES", streamId = 40),
            FavoriteRecord(id = "50", title = "Alpha TV", type = "LIVE", streamId = 50, posterUrl = "https://img/a.png", streamUrl = "https://stream/a.m3u8"),
            FavoriteRecord(id = "60", title = "CNN International", type = "LIVE", streamId = 60, posterUrl = "https://img/c.png", streamUrl = "https://stream/c.m3u8")
        )

        val channels = FavoritesRepository.filterAndSortLiveChannels(records)

        assertEquals(4, channels.size)
        assertEquals(listOf("50", "30", "60", "10"), channels.map { it.id })
        assertEquals(listOf("Alpha TV", "bbc World", "CNN International", "  zeta News  "), channels.map { it.name })
        assertEquals("https://img/b.png", channels[1].logoUrl)
        assertEquals("https://stream/b.m3u8", channels[1].streamUrl)
        assertEquals(30, channels[1].streamId)
    }
}
