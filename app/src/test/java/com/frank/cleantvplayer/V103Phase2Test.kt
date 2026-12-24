package com.frank.cleantvplayer

import android.content.DialogInterface
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.ui.DialogManager
import com.frank.cleantvplayer.ui.TvNavRailCatalog
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class V103Phase2Test {

    @Test
    fun singleFlightReAuth_coalescesConcurrent401sIntoOneLogin() = runBlocking {
        val currentToken = AtomicReference("stale-token")
        val loginCalls = AtomicInteger(0)

        val results = (1..5).map {
            async {
                MediaApiClient.executeSingleFlightReAuth(
                    failedToken = "stale-token",
                    currentTokenProvider = { currentToken.get() },
                    performLogin = {
                        loginCalls.incrementAndGet()
                        delay(40)
                        "fresh-token-123"
                    },
                    onTokenRefreshed = { newTok ->
                        currentToken.set(newTok)
                    }
                )
            }
        }.awaitAll()

        assertEquals("Concurrent 401s must coalesce to 1 login call", 1, loginCalls.get())
        assertTrue(results.all { it == "fresh-token-123" })
    }

    @Test
    fun dialogManager_lifecycleGuardsAndDefaultFocus() {
        assertTrue(DialogManager.canShow(isFinishing = false, isDestroyed = false))
        assertFalse(DialogManager.canShow(isFinishing = true, isDestroyed = false))
        assertFalse(DialogManager.canShow(isFinishing = false, isDestroyed = true))
        assertFalse(DialogManager.canShow(isFinishing = true, isDestroyed = true))

        assertEquals(DialogInterface.BUTTON_NEGATIVE, DialogManager.resolveDefaultButton(isDestructive = true))
        assertEquals(DialogInterface.BUTTON_POSITIVE, DialogManager.resolveDefaultButton(isDestructive = false))
    }

    @Test
    fun tvNavRail_hasZeroLeadingStarOnFavoriteLiveTv() {
        val allLabels = (TvNavRailCatalog.browseItems + TvNavRailCatalog.settingsItems).map { it.label }
        assertTrue(allLabels.none { it.contains("★ Favorite Live TV") })
        assertTrue(allLabels.contains("Favorite Live TV"))
    }
}
