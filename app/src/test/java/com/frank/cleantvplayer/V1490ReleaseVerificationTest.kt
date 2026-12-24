package com.frank.cleantvplayer

import com.frank.cleantvplayer.dvr.DvrScheduler
import com.frank.cleantvplayer.dvr.DvrServiceState
import com.frank.cleantvplayer.ui.PlaybackActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class V1490ReleaseVerificationTest {

    @Test
    fun testDvrPaddingAndConflictChecks() {
        val base = 1_700_000_000_000L
        val job1 = DvrScheduler.ScheduledDvrJob(
            recordingKey = "job1",
            title = "Show A",
            channelName = "Ch1",
            streamId = 1,
            streamUrl = "http://example.com/1",
            isLive = true,
            startEpochMs = base,
            durationMs = 30 * 60_000L,
            prePaddingMs = 2 * 60_000L,
            postPaddingMs = 5 * 60_000L
        )

        assertEquals(base - 2 * 60_000L, job1.effectiveStartMs)
        assertEquals(base + 35 * 60_000L, job1.effectiveEndMs)

        // Single tuner: overlapping job triggers conflict
        val singleTunerConflict = DvrScheduler.findConflictResult(
            jobs = listOf(job1),
            activeRecordings = emptyList(),
            startMs = base + 10 * 60_000L,
            endMs = base + 40 * 60_000L,
            maxConcurrentTuners = 1
        )
        assertTrue(singleTunerConflict.hasConflict)
        assertEquals(1, singleTunerConflict.conflictingJobs.size)

        // Dual tuner: 1 existing job + 1 new job fits within 2 tuners
        val dualTunerAllowed = DvrScheduler.findConflictResult(
            jobs = listOf(job1),
            activeRecordings = emptyList(),
            startMs = base + 10 * 60_000L,
            endMs = base + 40 * 60_000L,
            maxConcurrentTuners = 2
        )
        assertFalse(dualTunerAllowed.hasConflict)

        // Dual tuner: 1 scheduled job + 1 active recording -> 3rd recording conflicts
        val activeRec = DvrServiceState.ActiveRecordingInfo(
            recordingKey = "act1",
            title = "Live News",
            channelName = "Ch2",
            startedAtMs = base,
            durationMs = 60 * 60_000L,
            bytesWritten = 1024L,
            isDownload = false,
            statusText = "Recording",
            streamId = 2
        )
        val dualTunerSaturated = DvrScheduler.findConflictResult(
            jobs = listOf(job1),
            activeRecordings = listOf(activeRec),
            startMs = base + 5 * 60_000L,
            endMs = base + 20 * 60_000L,
            maxConcurrentTuners = 2
        )
        assertTrue(dualTunerSaturated.hasConflict)
        assertEquals(1, dualTunerSaturated.conflictingActive.size)

        // Exact boundary after post-padding does not conflict
        val adjacentNoConflict = DvrScheduler.findConflictResult(
            jobs = listOf(job1),
            activeRecordings = emptyList(),
            startMs = job1.effectiveEndMs,
            endMs = job1.effectiveEndMs + 30 * 60_000L,
            maxConcurrentTuners = 1
        )
        assertFalse(adjacentNoConflict.hasConflict)
    }

    @Test
    fun testClampBufferDurationsAndLiveTimeshiftBackBuffer() {
        val clamped = PlaybackActivity.clampBufferDurations(
            minBufferMs = 1000,
            maxBufferMs = 2000,
            bufferForPlaybackMs = 5000,
            bufferForPlaybackAfterRebufferMs = 8000
        )
        assertEquals(8000, clamped.minBufferMs)
        assertEquals(8000, clamped.maxBufferMs)
        assertEquals(5000, clamped.bufferForPlaybackMs)
        assertEquals(8000, clamped.bufferForPlaybackAfterRebufferMs)

        assertEquals(
            PlaybackActivity.LIVE_TIMESHIFT_BACK_BUFFER_MS,
            PlaybackActivity.computeLiveBackBufferMs(isLive = true, timeshiftEnabled = true)
        )
        assertEquals(
            0,
            PlaybackActivity.computeLiveBackBufferMs(isLive = true, timeshiftEnabled = false)
        )
        assertEquals(
            0,
            PlaybackActivity.computeLiveBackBufferMs(isLive = false, timeshiftEnabled = true)
        )
    }
}
