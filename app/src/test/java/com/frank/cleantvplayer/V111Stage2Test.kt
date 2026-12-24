package com.frank.cleantvplayer

import com.frank.cleantvplayer.ui.search.VoiceSearchHelper
import com.frank.cleantvplayer.util.LocalCrashCapture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V111Stage2Test {

    @Test
    fun buildConfig_versionIsAtLeast1500Vc111() {
        assertTrue(BuildConfig.VERSION_NAME.isNotBlank())
        assertTrue(BuildConfig.VERSION_CODE >= 111)
    }

    @Test
    fun localCrashCapture_scrubsTokensAndUrls() {
        val fake = RuntimeException("Failed GET https://example.com/4/epgjson.php?token=secret1234567890&date=2026-12-22")
        val scrubbed = LocalCrashCapture.formatAndScrubCrash("main", fake)
        assertFalse("Raw token must not survive scrub", scrubbed.contains("secret1234567890"))
        assertTrue("Crash report should preserve thread header", scrubbed.contains("Thread: main"))
    }

    @Test
    fun voiceSearchHelper_differentiatesErrorMessages() {
        val noMatch = VoiceSearchHelper.messageForResultCode(android.speech.RecognizerIntent.RESULT_NO_MATCH)
        val netErr = VoiceSearchHelper.messageForResultCode(android.speech.RecognizerIntent.RESULT_NETWORK_ERROR)
        assertTrue(noMatch.contains("No speech matched"))
        assertTrue(netErr.contains("network error"))
    }
}
