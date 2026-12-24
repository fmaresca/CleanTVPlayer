package com.frank.cleantvplayer.util

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.FavoriteRecord
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.MediaCategory
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.data.ServerFavoritesResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BugReportAndFavoritesV98Test {

    @Test
    fun bugReportPayload_redactsTokensUrlsAndApiKeys() {
        val rawDesc = "Error with Bearer fakeBearerToken123456 and token: mySecretTok99 and password=pass1234 and api_key: AIzaSyFakeKey12345678901234567890 and https://portal.example.com/epg.php?token=secretQuery email fake.user@example.org username: fakeuser99 user=acct42"
        val rawDiag = "Base URL: https://provider.example.com\nSession Token: abc123def456\nkey=sk-FakeKey12345678901234567890\nStreamHealth: healthy=5"

        val payload = BugReportHelper.buildRedactedPayload(
            issueType = "Live TV/EPG",
            versionName = "1.49.40",
            versionCode = 99L,
            buildDate = "2026-12-21",
            deviceLabel = "ONN 4K Pro",
            androidRelease = "12",
            sdkInt = 31,
            formFactor = "TV",
            screenContext = "TV Home / Options & Settings",
            userDescription = rawDesc,
            includeDiagnostics = true,
            rawDiagnostics = rawDiag,
            maxCharsForDeepLink = null
        )

        assertFalse(payload.contains("fakeBearerToken123456"))
        assertFalse(payload.contains("mySecretTok99"))
        assertFalse(payload.contains("pass1234"))
        assertFalse(payload.contains("AIzaSyFakeKey"))
        assertFalse(payload.contains("sk-FakeKey"))
        assertFalse(payload.contains("provider.example.com"))
        assertFalse(payload.contains("portal.example.com"))
        assertFalse(payload.contains("secretQuery"))
        assertFalse(payload.contains("abc123def456"))
        assertFalse(payload.contains("fake.user@example.org"))
        assertFalse(payload.contains("fakeuser99"))
        assertFalse(payload.contains("acct42"))
        assertTrue(payload.contains("[redacted-email]"))
        assertTrue(payload.contains("[redacted]"))
        assertTrue(payload.contains("StreamHealth: healthy=5"))
    }

    @Test
    fun bugReportPayload_truncatesOnlyDiagnosticsForTelegramCap() {
        val longDiag = "Line ok\n".repeat(400)
        val shortPayload = BugReportHelper.buildRedactedPayload(
            issueType = "Playback/buffering",
            versionName = "1.49.39",
            versionCode = 98L,
            buildDate = "2026-12-21",
            deviceLabel = "Galaxy S25 FE",
            androidRelease = "15",
            sdkInt = 35,
            formFactor = "Phone",
            screenContext = "Phone Home",
            userDescription = "Stream froze after 10 min",
            includeDiagnostics = true,
            rawDiagnostics = longDiag,
            maxCharsForDeepLink = BugReportHelper.MAX_TELEGRAM_TEXT_CHARS
        )
        assertTrue(shortPayload.length <= BugReportHelper.MAX_TELEGRAM_TEXT_CHARS)
        assertTrue(shortPayload.contains("Stream froze after 10 min"))
        assertTrue(shortPayload.endsWith(BugReportHelper.TRUNCATION_NOTICE))

        val fullPayload = BugReportHelper.buildRedactedPayload(
            issueType = "Playback/buffering",
            versionName = "1.49.39",
            versionCode = 98L,
            buildDate = "2026-12-21",
            deviceLabel = "Galaxy S25 FE",
            androidRelease = "15",
            sdkInt = 35,
            formFactor = "Phone",
            screenContext = "Phone Home",
            userDescription = "Stream froze after 10 min",
            includeDiagnostics = true,
            rawDiagnostics = longDiag,
            maxCharsForDeepLink = null
        )
        assertTrue(fullPayload.length > BugReportHelper.MAX_TELEGRAM_TEXT_CHARS)
        assertFalse(fullPayload.contains(BugReportHelper.TRUNCATION_NOTICE))
    }

    @Test
    fun favoritesReconcile_keepsLegacyVodAndLive_andDoesNotAutoImportHomeFavoriteRow() {
        val map = LinkedHashMap<String, FavoriteRecord>()
        map["555"] = FavoriteRecord(
            id = "555",
            title = "Legacy Movie Fav",
            type = "MOVIE",
            streamId = 555,
            userInitiated = null
        )
        map["101"] = FavoriteRecord(
            id = "101",
            title = "News Live Fav",
            type = "LIVE",
            streamId = 101,
            userInitiated = null
        )
        val homeCats = listOf(
            MediaCategory(
                header = "Favorite Movies",
                items = listOf(
                    MediaItem(code = 999, rawId = "999", title = "Spurious Auto Movie", explicitType = "MOVIE")
                )
            )
        )
        val channels = listOf(Channel(streamId = 101, name = "News Live Fav", isFavorite = true))

        FavoritesRepository.reconcileFavorites(
            favoritesMap = map,
            pendingOps = emptyList(),
            serverResult = ServerFavoritesResult(entries = emptyList(), isAuthoritative = false),
            loadedChannels = channels,
            homeCategories = homeCats
        )

        assertTrue("Legacy VOD fav must be preserved", map.containsKey("555"))
        assertTrue("LIVE fav must be preserved", map.containsKey("101"))
        assertFalse("Spurious homeCategories favorite row item must NOT be auto-imported", map.containsKey("999"))
    }

    @Test
    fun mediaItemFormatMetadataText_usesImdbPrefixWithoutStarGlyph() {
        val item = MediaItem(code = 1, rawId = "1", title = "Test Movie", year = "2024", imdb = "8.5")
        val meta = item.formatMetadataText("120 mins")
        assertEquals("2024 • 120 mins • IMDb 8.5", meta)
        assertFalse(meta!!.contains("★"))
    }
}
