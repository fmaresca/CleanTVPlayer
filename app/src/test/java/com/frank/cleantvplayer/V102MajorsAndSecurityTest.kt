package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.CategoryRepository
import com.frank.cleantvplayer.data.EpgCategoryHelper
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.Tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V102MajorsAndSecurityTest {

    @Test
    fun categoryRepository_legacyMissingSource_isNeverVodCapable() {
        assertEquals(CategoryRepository.Source.EMPTY, CategoryRepository.parseCachedSource(null))
        assertEquals(CategoryRepository.Source.EMPTY, CategoryRepository.parseCachedSource(""))
        assertEquals(CategoryRepository.Source.EMPTY, CategoryRepository.parseCachedSource("UNKNOWN"))
        assertEquals(CategoryRepository.Source.TAGS_API, CategoryRepository.parseCachedSource("TAGS_API"))
        assertEquals(CategoryRepository.Source.EPG_TAGS_API, CategoryRepository.parseCachedSource("EPG_TAGS_API"))
        assertEquals(CategoryRepository.Source.DERIVED_FROM_CHANNELS, CategoryRepository.parseCachedSource("DERIVED_FROM_CHANNELS"))

        val cachedFromEpg = CategoryRepository.LoadResult(
            tags = listOf(Tag(id = "NEWS", name = "News")),
            source = CategoryRepository.Source.CACHE,
            originalSource = CategoryRepository.Source.EPG_TAGS_API
        )
        assertTrue(cachedFromEpg.isCached)
        assertFalse(cachedFromEpg.isVodCapable)

        val cachedFromVod = CategoryRepository.LoadResult(
            tags = listOf(Tag(id = "10", name = "Action")),
            source = CategoryRepository.Source.CACHE,
            originalSource = CategoryRepository.Source.TAGS_API
        )
        assertTrue(cachedFromVod.isCached)
        assertTrue(cachedFromVod.isVodCapable)
    }

    @Test
    fun epgCategoryHelper_isStale_checksCoveringNowAndTotalPrograms() {
        val now = 1_700_000_000_000L
        val today = "2026-12-21"
        // Phase 4 Step 2.3 (vc105): after a completed load, honor 15-min TTL so coveringNow==0 doesn't perpetually re-fetch.
        EpgCategoryHelper.markEpgLoaded(now, today, totalPrograms = 25, coveringNow = 0)
        assertFalse(EpgCategoryHelper.isStale(now + 1000L, today))
        assertTrue(EpgCategoryHelper.isStale(now + EpgCategoryHelper.EPG_TTL_MS + 1000L, today))

        EpgCategoryHelper.markEpgLoaded(now, today, totalPrograms = 25, coveringNow = 5)
        assertFalse(EpgCategoryHelper.isStale(now + 1000L, today))
        assertTrue(EpgCategoryHelper.isStale(now + EpgCategoryHelper.EPG_TTL_MS + 1000L, today))
        assertTrue(EpgCategoryHelper.isStale(now + 1000L, "2026-12-22"))
    }

    @Test
    fun scrubbedUrlLabel_redactsPathEmbeddedAndQueryTokens() {
        val fakeToken = "abc123SECRETtoken987654321"
        val pathTokenUrl = "https://provider.example.com/4/tag/$fakeToken?foo=bar"
        val scrubbed = MediaApiClient.scrubbedUrlLabel(pathTokenUrl, fakeToken)
        assertFalse("Path token leaked in: $scrubbed", scrubbed.contains(fakeToken))
        assertFalse("Query param leaked in: $scrubbed", scrubbed.contains("foo=bar"))
        assertTrue(scrubbed.contains("<redacted>"))

        val shortToken = "tok12345"
        val shortUrl = "https://provider.example.com/4/tag/$shortToken"
        val scrubbedShort = MediaApiClient.scrubbedUrlLabel(shortUrl, shortToken)
        assertFalse("Short active token leaked in: $scrubbedShort", scrubbedShort.contains(shortToken))
        assertTrue(scrubbedShort.contains("<redacted>"))
    }
}
