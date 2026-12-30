package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.ui.PlaybackDeepLinkActivity
import com.frank.cleantvplayer.ui.PlaybackDeepLinkActivity.DeepLinkLaunchMode
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V1578PhaseAHardeningTest {

    @Test
    fun deepLinkSeparatesProviderImportedAndUnknownHosts() {
        val imp = PlaybackDeepLinkActivity.parseDeepLinkParams(
            scheme = "daotv",
            host = "playback",
            params = mapOf("streamUrl" to "https://m3u.custom.net/live/news.ts", "title" to "News")
        )!!
        assertEquals(
            DeepLinkLaunchMode.CONFIRM_UNTRUSTED_EXTERNAL,
            PlaybackDeepLinkActivity.classifyDeepLinkTrust(
                sanitized = imp,
                hasValidHmac = false,
                configuredProviderBaseUrls = listOf("https://provider.example.org"),
                importedChannelUrls = listOf("https://m3u.custom.net/live/news.ts")
            )
        )
        assertEquals(
            DeepLinkLaunchMode.REJECT,
            PlaybackDeepLinkActivity.classifyDeepLinkTrust(
                sanitized = imp,
                hasValidHmac = false,
                configuredProviderBaseUrls = listOf("https://provider.example.org"),
                importedChannelUrls = emptyList()
            )
        )
    }

    @Test
    fun legacyFavoritesJsonSchemasLoadWithoutLoss() {
        val gson = Gson()
        val listType = object : TypeToken<List<FavoriteRecord>>() {}.type

        // vc142/vc143 schema (no pinned or sortOrder fields — Gson leaves nullable Int? as null, never 0!)
        val legacyJson = """[{"id":"10","title":"Alpha","type":"LIVE","streamId":10}]"""
        val legacy: List<FavoriteRecord> = gson.fromJson(legacyJson, listType)
        assertEquals(1, legacy.size)
        assertFalse(legacy[0].pinned)
        assertEquals(null, legacy[0].sortOrder)

        // vc144 schema (with pinned and sortOrder)
        val v144Json = """[{"id":"20","title":"Beta","type":"LIVE","streamId":20,"pinned":true,"sortOrder":0}]"""
        val v144: List<FavoriteRecord> = gson.fromJson(v144Json, listType)
        assertTrue(v144[0].pinned)
        assertEquals(0, v144[0].sortOrder)

        val merged = FavoritesRepository.filterAndSortLiveRecords(legacy + v144)
        assertEquals(listOf("20", "10"), merged.map { it.id })
    }
}
