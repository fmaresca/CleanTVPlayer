package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.FavoritesRepository
import org.junit.Assert.assertEquals
import org.junit.Test

class V1577PinnedFavoritesTest {

    @Test
    fun canonicalLiveOrderPutsPinnedFirstThenSortOrderThenAlpha() {
        val records = listOf(
            FavoriteRecord(id = "1", title = "Zeta News", type = "LIVE", pinned = false, sortOrder = Int.MAX_VALUE),
            FavoriteRecord(id = "2", title = "Alpha Sports", type = "LIVE", pinned = false, sortOrder = Int.MAX_VALUE),
            FavoriteRecord(id = "3", title = "Bravo Movies", type = "LIVE", pinned = true, sortOrder = 2),
            FavoriteRecord(id = "4", title = "Charlie Local", type = "LIVE", pinned = true, sortOrder = 0),
            FavoriteRecord(id = "5", title = "Some Movie", type = "MOVIE", pinned = true, sortOrder = 0)
        )
        val sorted = FavoritesRepository.filterAndSortLiveRecords(records)
        assertEquals(listOf("4", "3", "2", "1"), sorted.map { it.id })
    }

    @Test
    fun legacyRecordsWithoutPinOrOrderDefaultToAlphabetical() {
        val records = listOf(
            FavoriteRecord(id = "b", title = "BBC", type = "LIVE"),
            FavoriteRecord(id = "a", title = "ABC", type = "LIVE"),
            FavoriteRecord(id = "c", title = "cnn", type = "LIVE")
        )
        val sorted = FavoritesRepository.filterAndSortLiveRecords(records)
        assertEquals(listOf("a", "b", "c"), sorted.map { it.id })
    }
}
