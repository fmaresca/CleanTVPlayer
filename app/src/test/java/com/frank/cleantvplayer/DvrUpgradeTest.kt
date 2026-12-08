package com.frank.cleantvplayer

import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.dvr.DvrManager
import com.frank.cleantvplayer.dvr.DvrScheduler
import com.frank.cleantvplayer.dvr.DvrServiceState
import com.frank.cleantvplayer.dvr.TunerGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Calendar
import java.util.concurrent.atomic.AtomicBoolean

class DvrUpgradeTest {

    @Test
    fun testConflictDetectionWithPaddingAndTunerLimits() {
        val base = 1_760_000_000_000L
        val job1 = DvrScheduler.ScheduledDvrJob(
            recordingKey = "job1",
            title = "News at 6",
            streamUrl = "https://example.com/1.m3u8",
            streamId = 1,
            isLive = true,
            startEpochMs = base,
            durationMs = 30 * 60_000L,
            prePaddingMs = 2 * 60_000L,
            postPaddingMs = 5 * 60_000L
        )
        // Overlaps only because of post-padding (base + 32m < base + 35m)
        val overlappingStart = base + 32 * 60_000L
        val overlappingEnd = base + 62 * 60_000L

        val conflictsTuner1 = DvrScheduler.findConflicts(
            jobs = listOf(job1),
            activeRecordings = emptyList(),
            startMs = overlappingStart,
            endMs = overlappingEnd,
            maxConcurrentTuners = 1
        )
        assertEquals(1, conflictsTuner1.size)
        assertEquals("job1", conflictsTuner1[0].recordingKey)

        // With 2 tuners, 1 overlapping job does NOT exceed tuner limit
        val conflictsTuner2 = DvrScheduler.findConflicts(
            jobs = listOf(job1),
            activeRecordings = emptyList(),
            startMs = overlappingStart,
            endMs = overlappingEnd,
            maxConcurrentTuners = 2
        )
        assertTrue(conflictsTuner2.isEmpty())

        // Without padding (job2 starts at base + 35m), no conflict even on 1 tuner
        val nonOverlapping = DvrScheduler.findConflicts(
            jobs = listOf(job1),
            activeRecordings = emptyList(),
            startMs = base + 35 * 60_000L,
            endMs = base + 65 * 60_000L,
            maxConcurrentTuners = 1
        )
        assertTrue(nonOverlapping.isEmpty())
    }

    @Test
    fun testRecurrenceNextOccurrenceCalculation() {
        // Friday 2026-12-11 20:00:00
        val friCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 11, 20, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val friMs = friCal.timeInMillis

        assertNull(DvrScheduler.computeNextOccurrenceMs(friMs, DvrScheduler.Recurrence.ONCE))

        // DAILY -> Saturday
        val dailyNext = DvrScheduler.computeNextOccurrenceMs(friMs, DvrScheduler.Recurrence.DAILY)!!
        val dailyCal = Calendar.getInstance().apply { timeInMillis = dailyNext }
        assertEquals(Calendar.SATURDAY, dailyCal.get(Calendar.DAY_OF_WEEK))
        assertEquals(20, dailyCal.get(Calendar.HOUR_OF_DAY))

        // WEEKDAYS from Friday -> Monday (crosses weekend)
        val weekdayNext = DvrScheduler.computeNextOccurrenceMs(friMs, DvrScheduler.Recurrence.WEEKDAYS)!!
        val weekdayCal = Calendar.getInstance().apply { timeInMillis = weekdayNext }
        assertEquals(Calendar.MONDAY, weekdayCal.get(Calendar.DAY_OF_WEEK))

        // WEEKENDS from Friday -> Saturday
        val weekendNext = DvrScheduler.computeNextOccurrenceMs(friMs, DvrScheduler.Recurrence.WEEKENDS)!!
        val weekendCal = Calendar.getInstance().apply { timeInMillis = weekendNext }
        assertEquals(Calendar.SATURDAY, weekendCal.get(Calendar.DAY_OF_WEEK))

        // WEEKLY with Wednesday across week boundary -> next Wednesday
        val weeklyNext = DvrScheduler.computeNextOccurrenceMs(
            friMs,
            DvrScheduler.Recurrence.WEEKLY,
            daysOfWeek = setOf(Calendar.WEDNESDAY)
        )!!
        val weeklyCal = Calendar.getInstance().apply { timeInMillis = weeklyNext }
        assertEquals(Calendar.WEDNESDAY, weeklyCal.get(Calendar.DAY_OF_WEEK))
        assertEquals(16, weeklyCal.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun testSeriesRuleMatchingAndDeduplication() {
        val now = 1_760_000_000_000L
        val rule = DvrScheduler.SeriesPassRule(
            ruleId = "rule-1",
            queryTitle = "Evening News",
            channelId = "ch-1",
            channelName = "Channel 1",
            streamId = 101,
            prePaddingMs = 120_000L,
            postPaddingMs = 300_000L
        )
        val progPast = EpgProgram(title = "Evening News", startEpochMs = now - 3600_000L, endEpochMs = now - 1800_000L)
        val progUpcoming1 = EpgProgram(title = "Evening News Special", startEpochMs = now + 3600_000L, endEpochMs = now + 5400_000L)
        val progUpcoming2 = EpgProgram(title = "Evening News", startEpochMs = now + 7200_000L, endEpochMs = now + 9000_000L)
        val progOther = EpgProgram(title = "Sports Night", startEpochMs = now + 3600_000L, endEpochMs = now + 5400_000L)

        val ch1 = Channel(101, "Channel 1", "https://example.com/101.m3u8", programs = listOf(progPast, progUpcoming1, progUpcoming2, progOther))
        val ch2 = Channel(102, "Channel 2", "https://example.com/102.m3u8", programs = listOf(progUpcoming2))

        val existingJob = DvrScheduler.ScheduledDvrJob(
            recordingKey = "${progUpcoming2.title}|101|${progUpcoming2.startEpochMs}",
            title = progUpcoming2.title,
            streamUrl = ch1.streamUrl,
            streamId = 101,
            isLive = true,
            startEpochMs = progUpcoming2.startEpochMs,
            durationMs = 1800_000L
        )

        val matched = DvrScheduler.findMatchingProgramsForRule(
            rule = rule,
            channels = listOf(ch1, ch2),
            existingJobs = listOf(existingJob),
            existingRecordings = emptyList(),
            nowMs = now
        )
        // Only progUpcoming1 on ch1 should match (progPast is in past, progUpcoming2 is deduplicated, ch2 doesn't match channelId)
        assertEquals(1, matched.size)
        assertEquals("Evening News Special", matched[0].title)
        assertEquals("rule-1", matched[0].seriesRuleId)
    }

    @Test
    fun testJobSerializationUpdateCancelAndRebootRescheduleRoundTrip() {
        val now = 1_760_000_000_000L
        val futureJob = DvrScheduler.ScheduledDvrJob(
            recordingKey = "future|1|${now + 3600_000L}",
            title = "Future Show",
            streamUrl = "https://example.com/1.m3u8",
            streamId = 1,
            isLive = true,
            startEpochMs = now + 3600_000L,
            durationMs = 1800_000L,
            recurrence = DvrScheduler.Recurrence.WEEKDAYS,
            keepPolicy = DvrScheduler.KeepPolicy.KEEP_LAST_N,
            keepCount = 3
        )
        val expiredJob = futureJob.copy(
            recordingKey = "expired|1|${now - 7200_000L}",
            title = "Expired Show",
            startEpochMs = now - 7200_000L
        )

        val json = DvrScheduler.serializeJobs(listOf(futureJob, expiredJob))
        val restored = DvrScheduler.deserializeJobs(json)
        assertEquals(2, restored.size)
        assertEquals(DvrScheduler.Recurrence.WEEKDAYS, restored[0].recurrence)
        assertEquals(3, restored[0].keepCount)

        // Update
        val updated = restored.map {
            if (it.recordingKey == futureJob.recordingKey) it.copy(title = "Future Show Updated") else it
        }
        assertEquals("Future Show Updated", updated[0].title)

        // Reboot reschedule filters out expired jobs
        val rebootList = DvrScheduler.filterJobsForBootReschedule(updated, now)
        assertEquals(1, rebootList.size)
        assertEquals("Future Show Updated", rebootList[0].title)

        // Cancel removes matching key
        val afterCancel = rebootList.filterNot { it.recordingKey == futureJob.recordingKey }
        assertTrue(afterCancel.isEmpty())

        // Legacy JSON without new fields normalizes cleanly
        val legacyJson = """[{"recordingKey":"leg|1|9999999999999","title":"Legacy","streamUrl":null,"streamId":1,"isLive":true,"startEpochMs":9999999999999,"durationMs":600000}]"""
        val legacyParsed = DvrScheduler.deserializeJobs(legacyJson)
        assertEquals(1, legacyParsed.size)
        assertEquals(DvrScheduler.Recurrence.ONCE, legacyParsed[0].recurrence)
        assertEquals(DvrScheduler.JobStatus.SCHEDULED, legacyParsed[0].status)
        assertNotNull(legacyParsed[0].daysOfWeek)
    }

    @Test
    fun testDvrManagerDeleteRecordingRemovesAllFiles() {
        val mediaFile = File.createTempFile("dvr_test_", ".ts")
        val metaFile = File.createTempFile("dvr_test_", ".json")
        val subFile = File.createTempFile("dvr_test_", ".srt")
        mediaFile.writeText("ts-bytes")
        metaFile.writeText("{}")
        subFile.writeText("1\n00:00:00,000 --> 00:00:01,000\nHello")

        val recording = DvrRecording(
            id = "dvr_test_1",
            title = "Test Recording",
            filePath = mediaFile.absolutePath,
            timestamp = System.currentTimeMillis(),
            durationMs = 60_000L,
            isLive = true,
            metaFilePath = metaFile.absolutePath,
            subtitlePath = subFile.absolutePath
        )

        val result = DvrManager.deleteRecording(recording, context = null)
        assertTrue(result)
        assertFalse(mediaFile.exists())
        assertFalse(metaFile.exists())
        assertFalse(subFile.exists())
    }

    @Test
    fun testActiveRecordingConflictDetection() {
        val base = 1_760_000_000_000L
        val active = DvrServiceState.ActiveRecordingInfo(
            recordingKey = "active-1",
            title = "Live Match",
            channelName = "Sports 1",
            startedAtMs = base,
            durationMs = 60 * 60_000L,
            bytesWritten = 1024L,
            isDownload = false,
            statusText = "Recording",
            streamId = 10
        )
        val conflict1 = DvrScheduler.findConflictResult(
            jobs = emptyList(),
            activeRecordings = listOf(active),
            startMs = base + 10 * 60_000L,
            endMs = base + 40 * 60_000L,
            maxConcurrentTuners = 1
        )
        assertFalse(conflict1.isEmpty)
        assertEquals(1, conflict1.conflictingActive.size)
        assertEquals("active-1", conflict1.conflictingActive[0].recordingKey)

        val conflict2 = DvrScheduler.findConflictResult(
            jobs = emptyList(),
            activeRecordings = listOf(active),
            startMs = base + 10 * 60_000L,
            endMs = base + 40 * 60_000L,
            maxConcurrentTuners = 2
        )
        assertTrue(conflict2.isEmpty)
    }

    @Test
    fun testWeeklyEmptyDaysAndOffline30DaysRecurrence() {
        // Friday 2026-12-11 20:00:00
        val friCal = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 11, 20, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val friMs = friCal.timeInMillis

        // WEEKLY with empty daysOfWeek -> advances 7 days to next Friday (Dec 18), not 1 day
        val nextFriMs = DvrScheduler.computeNextOccurrenceMs(
            friMs,
            DvrScheduler.Recurrence.WEEKLY,
            daysOfWeek = emptySet()
        )!!
        val nextFriCal = Calendar.getInstance().apply { timeInMillis = nextFriMs }
        assertEquals(Calendar.FRIDAY, nextFriCal.get(Calendar.DAY_OF_WEEK))
        assertEquals(18, nextFriCal.get(Calendar.DAY_OF_MONTH))

        // Offline for 30 days: nowMs = friMs + 30 days + 1 hour (21:00)
        val offlineNowMs = friMs + 30L * 24L * 3600_000L + 3600_000L
        val dailyAfterOffline = DvrScheduler.computeNextOccurrenceMs(
            friMs,
            DvrScheduler.Recurrence.DAILY,
            nowMs = offlineNowMs
        )!!
        assertTrue(dailyAfterOffline > offlineNowMs)
        val dailyCal = Calendar.getInstance().apply { timeInMillis = dailyAfterOffline }
        assertEquals(20, dailyCal.get(Calendar.HOUR_OF_DAY))

        val weeklyAfterOffline = DvrScheduler.computeNextOccurrenceMs(
            friMs,
            DvrScheduler.Recurrence.WEEKLY,
            daysOfWeek = emptySet(),
            nowMs = offlineNowMs
        )!!
        assertTrue(weeklyAfterOffline > offlineNowMs)
        val weeklyCal = Calendar.getInstance().apply { timeInMillis = weeklyAfterOffline }
        assertEquals(Calendar.FRIDAY, weeklyCal.get(Calendar.DAY_OF_WEEK))
        assertEquals(20, weeklyCal.get(Calendar.HOUR_OF_DAY))
    }

    @Test
    fun testFindMatchingRecordingAvoidsPrefixFalsePositives() {
        val recordings = listOf(
            DvrRecording("1", "Italian Job", "/tmp/1.mp4", 1000L, 60000L),
            DvrRecording("2", "CNN International", "/tmp/2.ts", 2000L, 60000L),
            DvrRecording("3", "CNN - Evening News", "/tmp/3.ts", 3000L, 60000L)
        )

        assertNull(DvrScheduler.findMatchingRecording(recordings, "It", -1))

        val cnnMatch = DvrScheduler.findMatchingRecording(recordings, "CNN", -1)
        assertNotNull(cnnMatch)
        assertEquals("3", cnnMatch!!.id)
    }

    @Test
    fun testCancellingActiveRecordingReleasesTunerAndWakesNextQueuedJob() = runBlocking {
        val gate = TunerGate { 1 }
        val activeCancel = AtomicBoolean(false)
        val queuedCancel = AtomicBoolean(false)
        val activeStarted = CompletableDeferred<Unit>()
        val queuedAcquired = CompletableDeferred<Unit>()

        val job1 = launch(Dispatchers.Default) {
            val acquired = gate.acquire(activeCancel)
            assertTrue(acquired)
            activeStarted.complete(Unit)
            try {
                delay(10_000L)
            } finally {
                withContext(NonCancellable) {
                    if (acquired) gate.release()
                }
            }
        }
        activeStarted.await()

        val job2 = launch(Dispatchers.Default) {
            val acquired = gate.acquire(queuedCancel)
            assertTrue(acquired)
            queuedAcquired.complete(Unit)
            gate.release()
        }

        // Wait until job2 is queued
        withTimeout(2_000L) {
            while (gate.snapshotState().second == 0) delay(10L)
        }

        // Cancel active recording job1
        activeCancel.set(true)
        job1.cancel()
        job1.join()

        // job2 must wake up and acquire the tuner
        withTimeout(2_000L) { queuedAcquired.await() }
        job2.join()
        assertEquals(0 to 0, gate.snapshotState())
    }

    @Test
    fun testCancellingQueuedJobRemovesWaiterWithoutStarvingSubsequentJobs() = runBlocking {
        val gate = TunerGate { 1 }
        val c1 = AtomicBoolean(false)
        val c2 = AtomicBoolean(false)
        val c3 = AtomicBoolean(false)
        val job1Started = CompletableDeferred<Unit>()
        val job1Gate = CompletableDeferred<Unit>()
        val job3Acquired = CompletableDeferred<Unit>()

        val job1 = launch(Dispatchers.Default) {
            assertTrue(gate.acquire(c1))
            job1Started.complete(Unit)
            job1Gate.await()
            gate.release()
        }
        job1Started.await()

        val job2 = launch(Dispatchers.Default) {
            try {
                gate.acquire(c2)
            } catch (_: CancellationException) {
                // Expected on cancel
            }
        }
        withTimeout(2_000L) {
            while (gate.snapshotState().second < 1) delay(10L)
        }

        val job3 = launch(Dispatchers.Default) {
            assertTrue(gate.acquire(c3))
            job3Acquired.complete(Unit)
            gate.release()
        }
        withTimeout(2_000L) {
            while (gate.snapshotState().second < 2) delay(10L)
        }

        // Cancel queued job2
        c2.set(true)
        job2.cancel()
        job2.join()

        // Waiter count must drop to 1 (only job3)
        assertEquals(1 to 1, gate.snapshotState())

        // Release job1 -> job3 acquires immediately without starvation
        job1Gate.complete(Unit)
        job1.join()
        withTimeout(2_000L) { job3Acquired.await() }
        job3.join()
        assertEquals(0 to 0, gate.snapshotState())
    }

    @Test
    fun testStopAndSaveOnQueuedJobExitsImmediately() = runBlocking {
        val gate = TunerGate { 1 }
        val activeStarted = CompletableDeferred<Unit>()
        val activeHold = CompletableDeferred<Unit>()

        val job1 = launch(Dispatchers.Default) {
            assertTrue(gate.acquire(AtomicBoolean(false)))
            activeStarted.complete(Unit)
            activeHold.await()
            gate.release()
        }
        activeStarted.await()

        val queuedCancel = AtomicBoolean(false)
        val hasAcquired = AtomicBoolean(false)
        var exitedCleanly = false
        val job2 = launch(Dispatchers.Default) {
            try {
                val acquired = gate.acquire(queuedCancel)
                hasAcquired.set(acquired)
            } catch (_: CancellationException) {
                exitedCleanly = true
            }
        }
        withTimeout(2_000L) {
            while (gate.snapshotState().second < 1) delay(10L)
        }

        // Simulate ACTION_STOP_JOB with keepPartial=true on a queued job (hasAcquiredTuner == false)
        assertFalse(hasAcquired.get())
        queuedCancel.set(true)
        job2.cancel()
        withTimeout(2_000L) { job2.join() }
        assertTrue(exitedCleanly)
        assertEquals(1 to 0, gate.snapshotState())

        activeHold.complete(Unit)
        job1.join()
    }

    @Test
    fun testReplaceExistingBlockedWhenActiveRecordingConflicts() {
        val base = 1_760_000_000_000L
        val scheduled = DvrScheduler.ScheduledDvrJob(
            recordingKey = "sched-1",
            title = "Scheduled Show",
            streamUrl = "https://example.com/1.m3u8",
            streamId = 1,
            isLive = true,
            startEpochMs = base,
            durationMs = 30 * 60_000L
        )
        val active = DvrServiceState.ActiveRecordingInfo(
            recordingKey = "active-1",
            title = "Active Show",
            channelName = "Ch 2",
            startedAtMs = base,
            durationMs = 30 * 60_000L,
            bytesWritten = 512L,
            isDownload = false,
            statusText = "Recording",
            streamId = 2
        )

        val onlyScheduledConflict = DvrScheduler.findConflictResult(
            jobs = listOf(scheduled),
            activeRecordings = emptyList(),
            startMs = base,
            endMs = base + 30 * 60_000L,
            maxConcurrentTuners = 1
        )
        assertTrue(DvrScheduler.canReplaceExisting(onlyScheduledConflict))

        val bothConflict = DvrScheduler.findConflictResult(
            jobs = listOf(scheduled),
            activeRecordings = listOf(active),
            startMs = base,
            endMs = base + 30 * 60_000L,
            maxConcurrentTuners = 1
        )
        assertFalse(bothConflict.isEmpty)
        assertFalse(DvrScheduler.canReplaceExisting(bothConflict))
    }
}
