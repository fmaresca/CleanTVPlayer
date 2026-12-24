package com.frank.cleantvplayer

import com.frank.cleantvplayer.ui.search.ScopedSearchActivity
import org.junit.Assert.assertEquals
import org.junit.Test

class V14913ScopeAndLifecycleTest {

    @Test
    fun resolveCategoryExtraHonorsAllowedCategoriesAndFallsBackSafely() {
        assertEquals(
            ScopedSearchActivity.CAT_MOVIES,
            ScopedSearchActivity.resolveCategoryExtra("movies")
        )
        assertEquals(
            ScopedSearchActivity.CAT_LIVE,
            ScopedSearchActivity.resolveCategoryExtra("  live  ")
        )
        assertEquals(
            ScopedSearchActivity.CAT_EVERYTHING,
            ScopedSearchActivity.resolveCategoryExtra(null)
        )
        assertEquals(
            ScopedSearchActivity.CAT_EVERYTHING,
            ScopedSearchActivity.resolveCategoryExtra("   ")
        )
        assertEquals(
            ScopedSearchActivity.CAT_EVERYTHING,
            ScopedSearchActivity.resolveCategoryExtra("bogus_category")
        )
    }
}
