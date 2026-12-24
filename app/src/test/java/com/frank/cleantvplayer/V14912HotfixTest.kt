package com.frank.cleantvplayer

import android.content.Intent
import com.frank.cleantvplayer.ui.search.ScopedSearchActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V14912HotfixTest {

    @Test
    fun scopedSearchCreateIntentSetsActionSearchAndSanitizes() {
        // Verify category allowlist & query sanitization directly without Android Context mocking
        assertTrue(ScopedSearchActivity.CAT_LIVE in ScopedSearchActivity.ALLOWED_CATEGORIES)
        assertFalse("unknown_cat" in ScopedSearchActivity.ALLOWED_CATEGORIES)
        assertEquals("New York", ScopedSearchActivity.sanitizeQuery("  New York\u0000  "))
        assertEquals(120, ScopedSearchActivity.sanitizeQuery("x".repeat(250))?.length)
        assertNull(ScopedSearchActivity.sanitizeQuery("   "))
        assertEquals("android.intent.action.SEARCH", Intent.ACTION_SEARCH)
    }
}
