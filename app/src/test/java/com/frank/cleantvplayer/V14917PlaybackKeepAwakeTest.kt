package com.frank.cleantvplayer

import androidx.media3.common.Player
import com.frank.cleantvplayer.ui.PlaybackActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class V14917PlaybackKeepAwakeTest {

    @Test
    fun keepScreenOn_trueWhenPlayingOrActivelyBuffering() {
        assertTrue(PlaybackActivity.shouldKeepScreenOn(isPlaying1 = true, playWhenReady1 = true, state1 = Player.STATE_READY))
        assertTrue(PlaybackActivity.shouldKeepScreenOn(isPlaying1 = false, playWhenReady1 = true, state1 = Player.STATE_BUFFERING))
        // Multi-view secondary active keeps screen on even if primary is paused
        assertTrue(
            PlaybackActivity.shouldKeepScreenOn(
                isPlaying1 = false,
                playWhenReady1 = false,
                state1 = Player.STATE_READY,
                isPlaying2 = true,
                playWhenReady2 = true,
                state2 = Player.STATE_READY
            )
        )
    }

    @Test
    fun keepScreenOn_falseWhenPausedIdleOrEnded() {
        assertFalse(PlaybackActivity.shouldKeepScreenOn(isPlaying1 = false, playWhenReady1 = false, state1 = Player.STATE_READY))
        assertFalse(PlaybackActivity.shouldKeepScreenOn(isPlaying1 = false, playWhenReady1 = true, state1 = Player.STATE_IDLE))
        assertFalse(PlaybackActivity.shouldKeepScreenOn(isPlaying1 = false, playWhenReady1 = true, state1 = Player.STATE_ENDED))
    }

    @Test
    fun formatSleepRemainingLabel_showsRemainingMinutesWhenArmed() {
        assertEquals("Sleep", PlaybackActivity.formatSleepRemainingLabel(0L))
        assertEquals("Sleep (1m)", PlaybackActivity.formatSleepRemainingLabel(15_000L))
        assertEquals("Sleep (15m)", PlaybackActivity.formatSleepRemainingLabel(15 * 60 * 1000L))
        assertEquals("Sleep (14m)", PlaybackActivity.formatSleepRemainingLabel(13 * 60 * 1000L + 10_000L))
    }

    @Test
    fun isHttpAuthFailure_detects401And403() {
        assertTrue(PlaybackActivity.isHttpAuthStatusCode(401))
        assertTrue(PlaybackActivity.isHttpAuthStatusCode(403))
        assertFalse(PlaybackActivity.isHttpAuthStatusCode(500))
        assertFalse(PlaybackActivity.isHttpAuthFailure(IOException("timeout")))
        assertFalse(PlaybackActivity.isHttpAuthFailure(null))
    }
}
