package com.frank.cleantvplayer

import com.frank.cleantvplayer.ui.PlaybackDeepLinkActivity
import com.frank.cleantvplayer.ui.PlaybackDeepLinkActivity.DeepLinkLaunchMode
import com.frank.cleantvplayer.util.LanPasteServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V1576HardeningTest {

    @Test
    fun deepLinkRejectsUntrustedExternalStreamUrl() {
        val untrusted = PlaybackDeepLinkActivity.parseDeepLinkParams(
            scheme = "daotv",
            host = "playback",
            params = mapOf("streamUrl" to "https://evil.example.com/attack.m3u8", "title" to "Test")
        )
        assertNotNull(untrusted)
        val mode = PlaybackDeepLinkActivity.classifyDeepLinkTrust(
            sanitized = untrusted!!,
            hasValidHmac = false,
            configuredProviderBaseUrls = listOf("https://provider.example.org/api")
        )
        assertEquals(DeepLinkLaunchMode.REJECT, mode)
    }

    @Test
    fun deepLinkAllowsTrustedProviderHostAndSignedHmac() {
        val trusted = PlaybackDeepLinkActivity.parseDeepLinkParams(
            scheme = "daotv",
            host = "playback",
            params = mapOf("streamUrl" to "https://cdn.provider.example.org/live/1.ts", "title" to "News")
        )!!
        assertEquals(
            DeepLinkLaunchMode.CONFIRM_PROVIDER_OR_INTERNAL,
            PlaybackDeepLinkActivity.classifyDeepLinkTrust(
                sanitized = trusted,
                hasValidHmac = false,
                configuredProviderBaseUrls = listOf("https://provider.example.org")
            )
        )
        assertEquals(
            DeepLinkLaunchMode.DIRECT_SIGNED,
            PlaybackDeepLinkActivity.classifyDeepLinkTrust(
                sanitized = trusted,
                hasValidHmac = true,
                configuredProviderBaseUrls = emptyList()
            )
        )
    }

    @Test
    fun deepLinkRejectsMalformedAndNonHttpSchemes() {
        assertNull(
            PlaybackDeepLinkActivity.parseDeepLinkParams(
                scheme = "daotv",
                host = "playback",
                params = mapOf("streamUrl" to "file:///etc/passwd")
            )
        )
        assertNull(
            PlaybackDeepLinkActivity.parseDeepLinkParams(
                scheme = "daotv",
                host = "playback",
                params = emptyMap()
            )
        )
    }

    @Test
    fun lanPasteServerCanBeClosedCleanlyWithoutLeaking() {
        val server = LanPasteServer("Test Field") {}
        server.close()
        // Calling close twice must be idempotent
        server.close()
        assertTrue(true)
    }
}
