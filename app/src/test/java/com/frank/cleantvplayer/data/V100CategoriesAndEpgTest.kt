package com.frank.cleantvplayer.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V100CategoriesAndEpgTest {

    @Test
    fun parseTagsJson_handlesEmptyNullWrappersRenamedFieldsAndNumericIds() {
        assertTrue(CategoryRepository.parseTagsJson("").isEmpty())
        assertTrue(CategoryRepository.parseTagsJson("[]").isEmpty())
        assertTrue(CategoryRepository.parseTagsJson("null").isEmpty())
        assertTrue(CategoryRepository.parseTagsJson("not json").isEmpty())

        val wrappedData = """{"data":[{"category_id":42,"category_name":"Action"},{"tag_id":"sci-fi","tag_name":"Sci-Fi"}]}"""
        val res1 = CategoryRepository.parseTagsJson(wrappedData)
        assertEquals(2, res1.size)
        assertEquals("42", res1[0].id)
        assertEquals("Action", res1[0].name)
        assertEquals("sci-fi", res1[1].id)
        assertEquals("Sci-Fi", res1[1].name)

        val wrappedTags = """{"tags":[{"id":7,"title":"News"},{"id":"","name":""}]}"""
        val res2 = CategoryRepository.parseTagsJson(wrappedTags)
        assertEquals(1, res2.size)
        assertEquals("7", res2[0].id)
        assertEquals("News", res2[0].name)

        val topArray = """[{"id":"1","name":"Sports"},{"category_id":2,"title":"Kids"}]"""
        val res3 = CategoryRepository.parseTagsJson(topArray)
        assertEquals(2, res3.size)
        assertEquals("Sports", res3[0].name)
        assertEquals("Kids", res3[1].name)
    }

    @Test
    fun epgSanitizer_currentProgramHasNoFirstOrNullFallback_andDropsBadRanges() {
        val now = 1_000_000L
        val ch = Channel(
            streamId = 10,
            name = "Test TV",
            programs = listOf(
                EpgProgram(title = "Past Show", startEpochMs = now - 600_000L, endEpochMs = now - 100_000L),
                EpgProgram(title = "Bad Range", startEpochMs = now + 50_000L, endEpochMs = now + 10_000L),
                EpgProgram(title = "Future Show", startEpochMs = now + 100_000L, endEpochMs = now + 500_000L)
            )
        )
        assertNull("Must NOT fall back to past/future show as current", EpgSanitizer.currentProgram(ch, now))
        val effective = EpgSanitizer.effectivePrograms(ch)
        assertEquals(2, effective.size)
        assertEquals("Future Show", effective.last().title)

        val activeCh = ch.copy(
            programs = ch.programs + EpgProgram(
                title = "Live Now",
                startEpochMs = now - 10_000L,
                endEpochMs = now + 10_000L
            )
        )
        assertNotNull(EpgSanitizer.currentProgram(activeCh, now))
        assertEquals("Live Now", EpgSanitizer.currentProgram(activeCh, now)?.title)
    }

    @Test
    fun mergeDatedPrograms_mergesDedupesAndSortsByStart() {
        val base = listOf(
            Channel(
                streamId = 100,
                channelId = "ch100",
                name = "News 1",
                programs = listOf(EpgProgram(title = "Morning", startEpochMs = 1000L, endEpochMs = 2000L))
            )
        )
        val today = listOf(
            Channel(
                streamId = 100,
                name = "News 1",
                programs = listOf(
                    EpgProgram(title = "Morning", startEpochMs = 1000L, endEpochMs = 2000L), // duplicate
                    EpgProgram(title = "Noon", startEpochMs = 2000L, endEpochMs = 3000L)
                )
            )
        )
        val tomorrow = listOf(
            Channel(
                streamId = 999,
                channelId = "CH100",
                name = "News 1",
                programs = listOf(EpgProgram(title = "Tomorrow AM", startEpochMs = 5000L, endEpochMs = 6000L))
            )
        )

        val merged = EpgCategoryHelper.mergeDatedPrograms(base, listOf(today, tomorrow))
        assertEquals(1, merged.size)
        assertEquals(listOf("Morning", "Noon", "Tomorrow AM"), merged[0].programs.map { it.title })
    }

    @Test
    fun epgFreshness_detectsTtlAndDateRollover() {
        EpgCategoryHelper.markEpgLoaded(nowMs = 1_000_000L, currentDate = "2026-12-21")
        assertFalse(EpgCategoryHelper.isStale(nowMs = 1_000_000L + 60_000L, currentDate = "2026-12-21"))
        assertTrue(EpgCategoryHelper.isStale(nowMs = 1_000_000L + EpgCategoryHelper.EPG_TTL_MS + 1L, currentDate = "2026-12-21"))
        assertTrue(EpgCategoryHelper.isStale(nowMs = 1_000_000L + 60_000L, currentDate = "2026-12-22"))
    }
}
