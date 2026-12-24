package com.frank.cleantvplayer.dvr

import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.Settings
import android.widget.Toast
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.EpgProgram
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.frank.cleantvplayer.ui.DvrSchedulerActivity
import com.frank.cleantvplayer.util.FallbackPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

object DvrScheduler {
    private const val PREFS_DVR = "viutv_dvr_schedules"
    private const val KEY_SCHEDULED_JOBS = "scheduled_dvr_jobs_json"
    private const val KEY_SERIES_RULES = "series_pass_rules_json"
    private const val KEY_DEFAULT_PRE_PADDING_MS = "pref_default_pre_padding_ms"
    private const val KEY_DEFAULT_POST_PADDING_MS = "pref_default_post_padding_ms"
    private const val KEY_MAX_CONCURRENT_TUNERS = "pref_max_concurrent_tuners"
    private const val KEY_MIN_FREE_SPACE_BYTES = "pref_min_free_space_bytes"
    private const val KEY_COMPRESSION_PROFILE = "pref_compression_profile"
    private const val KEY_COMPRESS_ONLY_WHEN_IDLE = "pref_compress_only_when_idle"

    const val EXTRA_RECORDING_KEY = "extra_recording_key"

    const val PRE_PADDING_MS = 2 * 60 * 1000L // 2 minutes
    const val POST_PADDING_MS = 5 * 60 * 1000L // 5 minutes
    const val DEFAULT_MIN_FREE_SPACE_BYTES = 500L * 1024L * 1024L // 500 MB

    enum class Recurrence {
        ONCE, DAILY, WEEKDAYS, WEEKENDS, WEEKLY
    }

    enum class KeepPolicy {
        UNTIL_DELETED, UNTIL_SPACE_NEEDED, KEEP_LAST_N
    }

    enum class JobStatus {
        SCHEDULED, RECORDING, COMPLETED, FAILED, CANCELLED
    }

    enum class CompressionProfile(val label: String, val maxHeight: Int) {
        OFF("Original — No Re-encoding", Int.MAX_VALUE),
        TV_1080P_HEVC("1080p HEVC — Best for Large TVs", 1080),
        COMPACT_720P_HEVC("720p HEVC — Maximum Savings", 720)
    }

    data class ScheduledDvrJob(
        val recordingKey: String,
        val title: String,
        val streamUrl: String?,
        val streamId: Int,
        val isLive: Boolean,
        val startEpochMs: Long,
        val durationMs: Long,
        val id: String = recordingKey,
        val channelId: String? = null,
        val channelName: String? = null,
        val mediaType: String = if (isLive) "LIVE" else "MOVIE",
        val prePaddingMs: Long = 0L,
        val postPaddingMs: Long = 0L,
        val recurrence: Recurrence = Recurrence.ONCE,
        val daysOfWeek: Set<Int> = emptySet(),
        val seriesRuleId: String? = null,
        val priority: Int = 5,
        val keepPolicy: KeepPolicy = KeepPolicy.UNTIL_DELETED,
        val keepCount: Int = 5,
        val status: JobStatus = JobStatus.SCHEDULED,
        val isExactAlarm: Boolean = true
    ) {
        val effectiveStartMs: Long get() = startEpochMs - prePaddingMs.coerceAtLeast(0L)
        val effectiveEndMs: Long get() = startEpochMs + durationMs + postPaddingMs.coerceAtLeast(0L)
        val effectiveDurationMs: Long get() = (durationMs + prePaddingMs.coerceAtLeast(0L) + postPaddingMs.coerceAtLeast(0L)).coerceAtLeast(60_000L)

        /**
         * Normalizes fields that Gson may leave null when deserializing legacy JSON objects.
         */
        @Suppress("USELESS_ELVIS")
        fun normalized(): ScheduledDvrJob = copy(
            id = (id ?: recordingKey).ifBlank { recordingKey },
            mediaType = (mediaType ?: if (isLive) "LIVE" else "MOVIE"),
            recurrence = recurrence ?: Recurrence.ONCE,
            daysOfWeek = daysOfWeek ?: emptySet(),
            priority = if (priority <= 0) 5 else priority,
            keepPolicy = keepPolicy ?: KeepPolicy.UNTIL_DELETED,
            keepCount = if (keepCount <= 0) 5 else keepCount,
            status = status ?: JobStatus.SCHEDULED
        )
    }

    data class SeriesPassRule(
        val ruleId: String = UUID.randomUUID().toString(),
        val queryTitle: String,
        val channelId: String? = null,
        val channelName: String? = null,
        val streamId: Int? = null,
        val streamUrl: String? = null,
        val prePaddingMs: Long = PRE_PADDING_MS,
        val postPaddingMs: Long = POST_PADDING_MS,
        val priority: Int = 5,
        val keepPolicy: KeepPolicy = KeepPolicy.KEEP_LAST_N,
        val keepCount: Int = 5,
        val enabled: Boolean = true
    ) {
        @Suppress("USELESS_ELVIS")
        fun normalized(): SeriesPassRule = copy(
            ruleId = (ruleId ?: UUID.randomUUID().toString()),
            priority = if (priority <= 0) 5 else priority,
            keepPolicy = keepPolicy ?: KeepPolicy.KEEP_LAST_N,
            keepCount = if (keepCount <= 0) 5 else keepCount
        )
    }

    data class StorageStats(
        val usedBytes: Long,
        val freeBytes: Long,
        val fileCount: Int
    )

    private val gson = Gson()
    private val listeners = mutableSetOf<() -> Unit>()

    fun addChangeListener(listener: () -> Unit) {
        synchronized(listeners) { listeners.add(listener) }
    }

    fun removeChangeListener(listener: () -> Unit) {
        synchronized(listeners) { listeners.remove(listener) }
    }

    private fun notifyListeners() {
        val copy = synchronized(listeners) { listeners.toList() }
        copy.forEach { it.invoke() }
    }

    fun notifyDataChanged() {
        notifyListeners()
    }

    private fun showToast(context: Context, message: String, duration: Int = Toast.LENGTH_SHORT) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            Toast.makeText(context, message, duration).show()
        } else if (context is Activity) {
            Handler(Looper.getMainLooper()).post {
                if (!context.isFinishing && !context.isDestroyed) {
                    Toast.makeText(context, message, duration).show()
                }
            }
        }
    }

    // --- DVR Settings ---

    fun getDefaultPrePaddingMs(context: Context): Long =
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .getLong(KEY_DEFAULT_PRE_PADDING_MS, PRE_PADDING_MS)

    fun setDefaultPrePaddingMs(context: Context, ms: Long) {
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .edit().putLong(KEY_DEFAULT_PRE_PADDING_MS, ms.coerceAtLeast(0L)).apply()
    }

    fun getDefaultPostPaddingMs(context: Context): Long =
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .getLong(KEY_DEFAULT_POST_PADDING_MS, POST_PADDING_MS)

    fun setDefaultPostPaddingMs(context: Context, ms: Long) {
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .edit().putLong(KEY_DEFAULT_POST_PADDING_MS, ms.coerceAtLeast(0L)).apply()
    }

    fun getMaxConcurrentTuners(context: Context): Int =
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .getInt(KEY_MAX_CONCURRENT_TUNERS, 1).coerceIn(1, 2)

    fun setMaxConcurrentTuners(context: Context, tuners: Int) {
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .edit().putInt(KEY_MAX_CONCURRENT_TUNERS, tuners.coerceIn(1, 2)).apply()
    }

    fun getMinFreeSpaceBytes(context: Context): Long =
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .getLong(KEY_MIN_FREE_SPACE_BYTES, DEFAULT_MIN_FREE_SPACE_BYTES)

    fun setMinFreeSpaceBytes(context: Context, bytes: Long) {
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .edit().putLong(KEY_MIN_FREE_SPACE_BYTES, bytes.coerceAtLeast(100L * 1024L * 1024L)).apply()
    }

    fun getCompressionProfile(context: Context): CompressionProfile {
        val raw = context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .getString(KEY_COMPRESSION_PROFILE, CompressionProfile.TV_1080P_HEVC.name)
        return raw?.let { runCatching { CompressionProfile.valueOf(it) }.getOrNull() }
            ?: CompressionProfile.TV_1080P_HEVC
    }

    fun setCompressionProfile(context: Context, profile: CompressionProfile) {
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .edit().putString(KEY_COMPRESSION_PROFILE, profile.name).apply()
    }

    fun isCompressOnlyWhenIdle(context: Context): Boolean =
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .getBoolean(KEY_COMPRESS_ONLY_WHEN_IDLE, true)

    fun setCompressOnlyWhenIdle(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_COMPRESS_ONLY_WHEN_IDLE, enabled).apply()
    }

    // --- Quick Schedule Dialog ---

    fun showScheduleDialog(
        activity: Activity,
        title: String,
        streamUrl: String?,
        streamId: Int,
        isLive: Boolean,
        defaultStartEpochMs: Long = System.currentTimeMillis(),
        defaultDurationMs: Long = 3600000L,
        channelName: String? = null,
        channelId: String? = null,
        mediaType: String = if (isLive) "LIVE" else "MOVIE"
    ) {
        if (!FallbackPreferences.isDvrEnabled(activity)) {
            showToast(activity, "Background DVR Engine is disabled in DVR Settings")
            return
        }
        val prePad = getDefaultPrePaddingMs(activity)
        val postPad = getDefaultPostPaddingMs(activity)
        val preMin = prePad / 60000L
        val postMin = postPad / 60000L

        val options = arrayOf(
            "Record Now (30 Minutes)",
            "Record Now (1 Hour)",
            "Record Now (2 Hours)",
            "Schedule with Padding (-${preMin}m / +${postMin}m)",
            "Schedule Exact Time (${defaultDurationMs / 60000} Min)",
            "Open Full DVR Scheduler",
            "Cancel"
        )

        AlertDialog.Builder(activity)
            .setTitle("DVR: $title")
            .setItems(options) { dialog, which ->
                when (which) {
                    0 -> startImmediateRecording(activity, title, streamUrl, streamId, isLive, 30 * 60 * 1000L, mediaType = mediaType, channelName = channelName)
                    1 -> startImmediateRecording(activity, title, streamUrl, streamId, isLive, 60 * 60 * 1000L, mediaType = mediaType, channelName = channelName)
                    2 -> startImmediateRecording(activity, title, streamUrl, streamId, isLive, 120 * 60 * 1000L, mediaType = mediaType, channelName = channelName)
                    3 -> scheduleFutureRecordingWithConflictCheck(
                        activity,
                        ScheduledDvrJob(
                            recordingKey = "$title|$streamId|$defaultStartEpochMs",
                            title = title,
                            streamUrl = streamUrl,
                            streamId = streamId,
                            isLive = isLive,
                            startEpochMs = defaultStartEpochMs,
                            durationMs = defaultDurationMs,
                            channelId = channelId,
                            channelName = channelName,
                            mediaType = mediaType,
                            prePaddingMs = prePad,
                            postPaddingMs = postPad
                        )
                    )
                    4 -> scheduleFutureRecordingWithConflictCheck(
                        activity,
                        ScheduledDvrJob(
                            recordingKey = "$title|$streamId|$defaultStartEpochMs",
                            title = title,
                            streamUrl = streamUrl,
                            streamId = streamId,
                            isLive = isLive,
                            startEpochMs = defaultStartEpochMs,
                            durationMs = defaultDurationMs,
                            channelId = channelId,
                            channelName = channelName,
                            mediaType = mediaType
                        )
                    )
                    5 -> {
                        activity.startActivity(Intent(activity, DvrSchedulerActivity::class.java))
                    }
                    else -> dialog.dismiss()
                }
            }
            .show()
    }

    private fun scheduleFutureRecordingWithConflictCheck(activity: Activity, job: ScheduledDvrJob) {
        val conflictResult = findConflictResult(activity, job.effectiveStartMs, job.effectiveEndMs, excludeKey = job.recordingKey)
        if (conflictResult.isEmpty) {
            scheduleJob(activity, job)
            return
        }
        val conflictNames = conflictResult.summary()
        val maxTuners = getMaxConcurrentTuners(activity)
        val totalOverlapping = conflictResult.conflictingJobs.size + conflictResult.conflictingActive.size
        val actions = mutableListOf<String>()
        val handlers = mutableListOf<() -> Unit>()

        actions.add("Keep Existing (Cancel New)")
        handlers.add { }

        if (canReplaceExisting(conflictResult)) {
            actions.add("Replace Existing (${conflictResult.conflictingJobs.joinToString(", ") { it.title }})")
            handlers.add {
                conflictResult.conflictingJobs.forEach { cancelScheduledJob(activity, it.recordingKey) }
                scheduleJob(activity, job)
            }
        }

        actions.add("Trim Padding to Fit")
        handlers.add {
            val (trimmedStart, trimmedEnd) = trimPaddingForConflicts(
                activity,
                job.effectiveStartMs,
                job.effectiveEndMs,
                excludeKey = job.recordingKey
            )
            val remaining = findConflictResult(activity, trimmedStart, trimmedEnd, excludeKey = job.recordingKey)
            if (!remaining.isEmpty) {
                showToast(activity, "Core recording window still overlaps with: ${remaining.summary()}", Toast.LENGTH_LONG)
            } else {
                val newPre = (job.startEpochMs - trimmedStart).coerceAtLeast(0L)
                val newPost = (trimmedEnd - (job.startEpochMs + job.durationMs)).coerceAtLeast(0L)
                scheduleJob(activity, job.copy(prePaddingMs = newPre, postPaddingMs = newPost))
            }
        }

        if (maxTuners >= 2 && totalOverlapping < maxTuners) {
            actions.add("Record Both (Use Tuner 2)")
            handlers.add { scheduleJob(activity, job) }
        }

        AlertDialog.Builder(activity)
            .setTitle("Recording Conflict")
            .setMessage("\"${job.title}\" overlaps with: $conflictNames")
            .setItems(actions.toTypedArray()) { _, idx ->
                handlers[idx].invoke()
            }
            .show()
    }

    fun scheduleSeries(
        context: Context,
        seriesTitle: String,
        streamUrl: String?,
        streamId: Int,
        matchingStartTimes: List<Pair<Long, Long>>,
        channelId: String? = null,
        channelName: String? = null
    ): Int {
        if (!FallbackPreferences.isDvrEnabled(context)) {
            showToast(context, "Background DVR Engine is disabled in DVR Settings")
            return 0
        }
        val prePad = getDefaultPrePaddingMs(context)
        val postPad = getDefaultPostPaddingMs(context)
        val rule = SeriesPassRule(
            queryTitle = seriesTitle,
            channelId = channelId,
            channelName = channelName,
            streamId = if (streamId > 0) streamId else null,
            streamUrl = streamUrl,
            prePaddingMs = prePad,
            postPaddingMs = postPad
        )
        saveSeriesRule(context, rule)

        var scheduledCount = 0
        val now = System.currentTimeMillis()
        for ((startMs, durationMs) in matchingStartTimes) {
            if (startMs + durationMs > now) {
                val job = ScheduledDvrJob(
                    recordingKey = "$seriesTitle|$streamId|$startMs",
                    title = seriesTitle,
                    streamUrl = streamUrl,
                    streamId = streamId,
                    isLive = true,
                    startEpochMs = startMs,
                    durationMs = durationMs,
                    channelId = channelId,
                    channelName = channelName,
                    mediaType = "SERIES",
                    prePaddingMs = prePad,
                    postPaddingMs = postPad,
                    seriesRuleId = rule.ruleId,
                    keepPolicy = rule.keepPolicy,
                    keepCount = rule.keepCount
                )
                if (scheduleJob(context, job, allowInexact = true)) {
                    scheduledCount++
                }
            }
        }
        if (scheduledCount > 0) {
            showToast(context, "Series Pass created: scheduled $scheduledCount upcoming \"$seriesTitle\" airings", Toast.LENGTH_LONG)
        } else {
            showToast(context, "Series Pass saved for \"$seriesTitle\" (will auto-schedule when EPG updates)", Toast.LENGTH_LONG)
        }
        return scheduledCount
    }

    fun startImmediateRecording(
        context: Context,
        title: String,
        streamUrl: String?,
        streamId: Int,
        isLive: Boolean,
        durationMs: Long,
        mediaType: String = if (isLive) "LIVE" else "MOVIE",
        channelName: String? = null
    ) {
        if (!FallbackPreferences.isDvrEnabled(context)) {
            showToast(context, "Background DVR Engine is disabled in DVR Settings")
            return
        }
        val recordingKey = "$title|$streamId|${System.currentTimeMillis()}"
        val intent = Intent(context, DvrRecorderService::class.java).apply {
            action = DvrRecorderService.ACTION_START_RECORDING
            putExtra(DvrRecorderService.EXTRA_RECORDING_KEY, recordingKey)
            putExtra(DvrRecorderService.EXTRA_TITLE, title)
            putExtra(DvrRecorderService.EXTRA_CHANNEL_NAME, channelName)
            putExtra(DvrRecorderService.EXTRA_STREAM_URL, streamUrl)
            putExtra(DvrRecorderService.EXTRA_STREAM_ID, streamId)
            putExtra(DvrRecorderService.EXTRA_IS_LIVE, isLive)
            putExtra(DvrRecorderService.EXTRA_DURATION_MS, durationMs)
            putExtra(DvrRecorderService.EXTRA_MEDIA_TYPE, mediaType)
            putExtra(DvrRecorderService.EXTRA_TOKEN, AuthRepository(context).token)
        }
        androidx.core.content.ContextCompat.startForegroundService(context, intent)
        showToast(context, "Recording starting…")
    }

    fun stopActiveRecording(context: Context, recordingKey: String, keepPartial: Boolean) {
        val intent = Intent(context, DvrRecorderService::class.java).apply {
            action = DvrRecorderService.ACTION_STOP_JOB
            putExtra(DvrRecorderService.EXTRA_RECORDING_KEY, recordingKey)
            putExtra(DvrRecorderService.EXTRA_KEEP_PARTIAL, keepPartial)
        }
        context.startService(intent)
    }

    // --- Scheduled Jobs CRUD + AlarmManager ---

    fun getScheduledJobs(context: Context): List<ScheduledDvrJob> =
        loadScheduledJobs(context)
            .map { it.normalized() }
            .sortedBy { it.startEpochMs }

    fun findJobByKey(context: Context, recordingKey: String): ScheduledDvrJob? =
        getScheduledJobs(context).firstOrNull { it.recordingKey == recordingKey }

    fun findMatchingScheduledJob(context: Context, title: String?, streamId: Int): ScheduledDvrJob? {
        val jobs = getScheduledJobs(context).filter { it.status == JobStatus.SCHEDULED }
        if (streamId > 0) {
            jobs.firstOrNull { it.streamId == streamId }?.let { return it }
        }
        val norm = normalizeTitle(title)
        if (norm.isBlank()) return null
        return jobs.firstOrNull { normalizeTitle(it.title) == norm }
    }

    fun findMatchingRecording(recordings: List<DvrRecording>, title: String?, streamId: Int): DvrRecording? {
        val rawTitle = title?.trim().orEmpty()
        val norm = normalizeTitle(rawTitle)
        if (norm.isBlank()) return null
        return recordings.firstOrNull { rec ->
            val recNorm = normalizeTitle(rec.title)
            recNorm == norm ||
                rec.title.startsWith("$rawTitle - ", ignoreCase = true) ||
                rec.title.startsWith("$rawTitle:", ignoreCase = true)
        }
    }

    private fun normalizeTitle(t: String?): String =
        t?.lowercase()?.replace(Regex("[^a-z0-9]"), "")?.trim().orEmpty()

    fun scheduleJob(
        context: Context,
        job: ScheduledDvrJob,
        allowInexact: Boolean = false
    ): Boolean {
        if (!FallbackPreferences.isDvrEnabled(context)) {
            showToast(context, "Background DVR Engine is disabled in DVR Settings")
            return false
        }
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val requestCode = job.recordingKey.hashCode()
        val pendingIntent = buildAlarmPendingIntent(context, job, requestCode)
        val triggerAtMs = maxOf(job.effectiveStartMs, System.currentTimeMillis())

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
            if (!allowInexact && context is Activity) {
                AlertDialog.Builder(context)
                    .setTitle("Exact Alarm Permission")
                    .setMessage("Exact alarms are disabled for DaoTV. Allow exact alarms in Settings for on-time DVR recordings, or use inexact scheduling.")
                    .setPositiveButton("Open Settings") { _, _ ->
                        try {
                            val settingsIntent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                data = android.net.Uri.parse("package:${context.packageName}")
                            }
                            context.startActivity(settingsIntent)
                        } catch (_: Exception) {}
                    }
                    .setNegativeButton("Schedule Inexact") { _, _ ->
                        try {
                            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                            saveScheduledJob(context, job.copy(isExactAlarm = false, status = JobStatus.SCHEDULED))
                            val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(triggerAtMs))
                            showToast(context, "DVR Scheduled (inexact) for $timeStr: ${job.title}", Toast.LENGTH_LONG)
                        } catch (_: Exception) {}
                    }
                    .show()
                return false
            }
            return try {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                saveScheduledJob(context, job.copy(isExactAlarm = false, status = JobStatus.SCHEDULED))
                true
            } catch (_: Exception) {
                false
            }
        }

        return try {
            alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
            saveScheduledJob(context, job.copy(isExactAlarm = true, status = JobStatus.SCHEDULED))
            if (!allowInexact && context is Activity) {
                val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(triggerAtMs))
                showToast(context, "DVR Scheduled for $timeStr: ${job.title}", Toast.LENGTH_LONG)
            }
            true
        } catch (e: SecurityException) {
            try {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pendingIntent)
                saveScheduledJob(context, job.copy(isExactAlarm = false, status = JobStatus.SCHEDULED))
                if (!allowInexact && context is Activity) {
                    val timeStr = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(triggerAtMs))
                    showToast(context, "DVR Scheduled (inexact) for $timeStr: ${job.title}", Toast.LENGTH_LONG)
                }
                true
            } catch (_: Exception) {
                if (context is Activity) {
                    showToast(context, "Permission error scheduling alarm: ${e.message}", Toast.LENGTH_LONG)
                }
                false
            }
        }
    }

    fun cancelScheduledJob(context: Context, recordingKey: String) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val requestCode = recordingKey.hashCode()
        val intent = Intent(context, DvrAlarmReceiver::class.java).apply {
            action = "com.frank.cleantvplayer.action.DVR_ALARM.$requestCode"
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            alarmManager.cancel(pi)
            pi.cancel()
        }
        removeScheduledJob(context, recordingKey)
    }

    fun updateScheduledJob(
        context: Context,
        oldRecordingKey: String,
        updatedJob: ScheduledDvrJob,
        allowInexact: Boolean = false
    ): Boolean {
        cancelScheduledJob(context, oldRecordingKey)
        return scheduleJob(context, updatedJob, allowInexact)
    }

    fun updateJobStatus(context: Context, recordingKey: String, status: JobStatus) {
        val jobs = loadScheduledJobs(context).map { it.normalized() }.toMutableList()
        val idx = jobs.indexOfFirst { it.recordingKey == recordingKey }
        if (idx >= 0) {
            jobs[idx] = jobs[idx].copy(status = status)
            saveScheduledJobsList(context, jobs)
            notifyListeners()
        }
    }

    private fun buildAlarmPendingIntent(context: Context, job: ScheduledDvrJob, requestCode: Int): PendingIntent {
        val intent = Intent(context, DvrAlarmReceiver::class.java).apply {
            action = "com.frank.cleantvplayer.action.DVR_ALARM.$requestCode"
            putExtra(EXTRA_RECORDING_KEY, job.recordingKey)
            putExtra(DvrRecorderService.EXTRA_TITLE, job.title)
            putExtra(DvrRecorderService.EXTRA_CHANNEL_NAME, job.channelName)
            putExtra(DvrRecorderService.EXTRA_STREAM_URL, job.streamUrl)
            putExtra(DvrRecorderService.EXTRA_STREAM_ID, job.streamId)
            putExtra(DvrRecorderService.EXTRA_IS_LIVE, job.isLive)
            putExtra(DvrRecorderService.EXTRA_DURATION_MS, job.effectiveDurationMs)
            putExtra(DvrRecorderService.EXTRA_MEDIA_TYPE, job.mediaType)
            putExtra(DvrRecorderService.EXTRA_SERIES_RULE_ID, job.seriesRuleId)
            putExtra(DvrRecorderService.EXTRA_KEEP_POLICY, job.keepPolicy.name)
            putExtra(DvrRecorderService.EXTRA_KEEP_COUNT, job.keepCount)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    @Synchronized
    fun saveScheduledJob(context: Context, job: ScheduledDvrJob) {
        val jobs = loadScheduledJobs(context).map { it.normalized() }
            .filterNot { it.recordingKey == job.recordingKey }
            .toMutableList()
        jobs.add(job.normalized())
        saveScheduledJobsList(context, jobs)
        notifyListeners()
    }

    @Synchronized
    fun removeScheduledJob(context: Context, recordingKey: String) {
        val jobs = loadScheduledJobs(context).filterNot { it.recordingKey == recordingKey }
        saveScheduledJobsList(context, jobs)
        notifyListeners()
    }

    @Synchronized
    fun reschedulePendingAlarms(context: Context) {
        val now = System.currentTimeMillis()
        val jobs = loadScheduledJobs(context).map { it.normalized() }
        val activeJobs = filterJobsForBootReschedule(jobs, now)
        if (activeJobs.size != jobs.size) {
            saveScheduledJobsList(context, activeJobs)
        }
        activeJobs.forEach { job ->
            if (job.effectiveStartMs > now) {
                scheduleJob(context, job, allowInexact = true)
            }
        }
    }

    fun filterJobsForBootReschedule(jobs: List<ScheduledDvrJob>, nowMs: Long): List<ScheduledDvrJob> =
        jobs.map { it.normalized() }.filter { it.effectiveEndMs > nowMs && it.status == JobStatus.SCHEDULED }

    fun serializeJobs(jobs: List<ScheduledDvrJob>): String = gson.toJson(jobs)

    fun deserializeJobs(json: String): List<ScheduledDvrJob> {
        return try {
            val type = object : TypeToken<List<ScheduledDvrJob>>() {}.type
            (gson.fromJson<List<ScheduledDvrJob>>(json, type) ?: emptyList()).map { it.normalized() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    // --- Recurrence Engine ---

    fun computeNextOccurrenceMs(
        currentStartMs: Long,
        recurrence: Recurrence,
        daysOfWeek: Set<Int> = emptySet(),
        nowMs: Long = currentStartMs
    ): Long? {
        if (recurrence == Recurrence.ONCE) return null
        val origCal = Calendar.getInstance().apply { timeInMillis = currentStartMs }
        val allowedDays = if (recurrence == Recurrence.WEEKLY && daysOfWeek.isEmpty()) {
            setOf(origCal.get(Calendar.DAY_OF_WEEK))
        } else {
            daysOfWeek
        }
        val minTarget = maxOf(currentStartMs, nowMs)
        val targetDateCal = Calendar.getInstance().apply { timeInMillis = minTarget }
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, targetDateCal.get(Calendar.YEAR))
            set(Calendar.MONTH, targetDateCal.get(Calendar.MONTH))
            set(Calendar.DAY_OF_MONTH, targetDateCal.get(Calendar.DAY_OF_MONTH))
            set(Calendar.HOUR_OF_DAY, origCal.get(Calendar.HOUR_OF_DAY))
            set(Calendar.MINUTE, origCal.get(Calendar.MINUTE))
            set(Calendar.SECOND, origCal.get(Calendar.SECOND))
            set(Calendar.MILLISECOND, origCal.get(Calendar.MILLISECOND))
        }
        if (cal.timeInMillis <= minTarget) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        for (step in 0..7) {
            val dow = cal.get(Calendar.DAY_OF_WEEK)
            val matches = when (recurrence) {
                Recurrence.ONCE -> false
                Recurrence.DAILY -> true
                Recurrence.WEEKDAYS -> dow in Calendar.MONDAY..Calendar.FRIDAY
                Recurrence.WEEKENDS -> dow == Calendar.SATURDAY || dow == Calendar.SUNDAY
                Recurrence.WEEKLY -> dow in allowedDays
            }
            if (matches && cal.timeInMillis > minTarget) return cal.timeInMillis
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return null
    }

    // --- Conflict Detection ---

    data class ConflictResult(
        val conflictingJobs: List<ScheduledDvrJob>,
        val conflictingActive: List<DvrServiceState.ActiveRecordingInfo>
    ) {
        val isEmpty: Boolean get() = conflictingJobs.isEmpty() && conflictingActive.isEmpty()
        val hasConflict: Boolean get() = !isEmpty
        fun summary(): String = (
            conflictingJobs.map { it.title } +
                conflictingActive.map { "${it.title} (Recording Now)" }
            ).joinToString(", ")
    }

    fun canReplaceExisting(conflictResult: ConflictResult): Boolean =
        conflictResult.conflictingJobs.isNotEmpty() && conflictResult.conflictingActive.isEmpty()

    fun findConflictResult(
        context: Context,
        startMs: Long,
        endMs: Long,
        excludeKey: String? = null,
        maxConcurrentTuners: Int = getMaxConcurrentTuners(context)
    ): ConflictResult {
        val jobs = getScheduledJobs(context).filter { it.status == JobStatus.SCHEDULED }
        val active = DvrServiceState.getSnapshot()
        return findConflictResult(jobs, active, startMs, endMs, excludeKey, maxConcurrentTuners)
    }

    fun checkImmediateRecordingConflict(
        context: Context,
        durationMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): ConflictResult {
        return findConflictResult(
            context = context,
            startMs = nowMs,
            endMs = nowMs + durationMs.coerceAtLeast(60_000L),
            maxConcurrentTuners = getMaxConcurrentTuners(context)
        )
    }

    fun findConflictResult(
        jobs: List<ScheduledDvrJob>,
        activeRecordings: List<DvrServiceState.ActiveRecordingInfo>,
        startMs: Long,
        endMs: Long,
        excludeKey: String? = null,
        maxConcurrentTuners: Int = 1
    ): ConflictResult {
        if (endMs <= startMs) return ConflictResult(emptyList(), emptyList())
        val overlappingJobs = jobs.filter { job ->
            job.recordingKey != excludeKey &&
                job.effectiveStartMs < endMs &&
                job.effectiveEndMs > startMs
        }
        val overlappingActive = activeRecordings.filter { act ->
            act.recordingKey != excludeKey &&
                !act.isDownload &&
                act.startedAtMs < endMs &&
                (act.startedAtMs + act.durationMs) > startMs
        }

        // Check peak simultaneous recordings within [startMs, endMs)
        val events = mutableListOf<Pair<Long, Int>>()
        overlappingJobs.forEach { job ->
            val s = maxOf(startMs, job.effectiveStartMs)
            val e = minOf(endMs, job.effectiveEndMs)
            if (e > s) {
                events.add(s to 1)
                events.add(e to -1)
            }
        }
        overlappingActive.forEach { act ->
            val s = maxOf(startMs, act.startedAtMs)
            val e = minOf(endMs, act.startedAtMs + act.durationMs)
            if (e > s) {
                events.add(s to 1)
                events.add(e to -1)
            }
        }
        // Sort by timestamp, processing ends (-1) before starts (+1) at exact boundaries
        events.sortWith(compareBy<Pair<Long, Int>> { it.first }.thenBy { it.second })

        var concurrent = 0
        var peakExisting = 0
        for ((_, delta) in events) {
            concurrent += delta
            if (concurrent > peakExisting) peakExisting = concurrent
        }

        return if (peakExisting + 1 > maxConcurrentTuners.coerceAtLeast(1)) {
            ConflictResult(overlappingJobs, overlappingActive)
        } else {
            ConflictResult(emptyList(), emptyList())
        }
    }

    fun findConflicts(
        context: Context,
        startMs: Long,
        endMs: Long,
        excludeKey: String? = null,
        maxConcurrentTuners: Int = getMaxConcurrentTuners(context)
    ): List<ScheduledDvrJob> =
        findConflictResult(context, startMs, endMs, excludeKey, maxConcurrentTuners).conflictingJobs

    fun findConflicts(
        jobs: List<ScheduledDvrJob>,
        activeRecordings: List<DvrServiceState.ActiveRecordingInfo>,
        startMs: Long,
        endMs: Long,
        excludeKey: String? = null,
        maxConcurrentTuners: Int = 1
    ): List<ScheduledDvrJob> =
        findConflictResult(jobs, activeRecordings, startMs, endMs, excludeKey, maxConcurrentTuners).conflictingJobs

    fun trimPaddingForConflicts(
        context: Context,
        startMs: Long,
        endMs: Long,
        excludeKey: String? = null
    ): Pair<Long, Long> {
        var newStart = startMs
        var newEnd = endMs
        val intervals = mutableListOf<Pair<Long, Long>>()
        getScheduledJobs(context).filter {
            it.recordingKey != excludeKey && it.status == JobStatus.SCHEDULED &&
                it.effectiveStartMs < newEnd && it.effectiveEndMs > newStart
        }.forEach { intervals.add(it.effectiveStartMs to it.effectiveEndMs) }

        DvrServiceState.getSnapshot().filter {
            it.recordingKey != excludeKey && !it.isDownload &&
                it.startedAtMs < newEnd && (it.startedAtMs + it.durationMs) > newStart
        }.forEach { intervals.add(it.startedAtMs to (it.startedAtMs + it.durationMs)) }

        for ((otherStart, otherEnd) in intervals) {
            if (otherEnd in (newStart + 1) until newEnd) {
                newStart = maxOf(newStart, otherEnd)
            } else if (otherStart in (newStart + 1) until newEnd) {
                newEnd = minOf(newEnd, otherStart)
            }
        }
        if (newEnd <= newStart) {
            return startMs to endMs
        }
        return newStart to newEnd
    }

    // --- Series Pass Rules & EPG Sync ---

    fun getSeriesRules(context: Context): List<SeriesPassRule> {
        val json = context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .getString(KEY_SERIES_RULES, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<SeriesPassRule>>() {}.type
            (gson.fromJson<List<SeriesPassRule>>(json, type) ?: emptyList())
                .map { it.normalized() }
                .sortedBy { it.priority }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun saveSeriesRule(context: Context, rule: SeriesPassRule) {
        val rules = getSeriesRules(context).filterNot { it.ruleId == rule.ruleId }.toMutableList()
        rules.add(rule.normalized())
        saveSeriesRulesList(context, rules.sortedBy { it.priority })
        notifyListeners()
    }

    @Synchronized
    fun deleteSeriesRule(context: Context, ruleId: String) {
        val rules = getSeriesRules(context).filterNot { it.ruleId == ruleId }
        saveSeriesRulesList(context, rules)
        notifyListeners()
    }

    @Synchronized
    fun moveSeriesRulePriority(context: Context, ruleId: String, delta: Int) {
        val rules = getSeriesRules(context).toMutableList()
        val idx = rules.indexOfFirst { it.ruleId == ruleId }
        if (idx < 0) return
        val targetIdx = (idx + delta).coerceIn(0, rules.lastIndex)
        if (idx == targetIdx) return
        val item = rules.removeAt(idx)
        rules.add(targetIdx, item)
        val reindexed = rules.mapIndexed { i, r -> r.copy(priority = i + 1) }
        saveSeriesRulesList(context, reindexed)
        notifyListeners()
    }

    private fun saveSeriesRulesList(context: Context, rules: List<SeriesPassRule>) {
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SERIES_RULES, gson.toJson(rules))
            .apply()
    }

    fun findMatchingProgramsForRule(
        rule: SeriesPassRule,
        channels: List<Channel>,
        existingJobs: List<ScheduledDvrJob>,
        existingRecordings: List<DvrRecording>,
        nowMs: Long = System.currentTimeMillis()
    ): List<ScheduledDvrJob> {
        if (!rule.enabled) return emptyList()
        val queryNorm = normalizeTitle(rule.queryTitle)
        if (queryNorm.isBlank()) return emptyList()

        val existingKeys = existingJobs.map { it.recordingKey }.toHashSet()
        val existingRecKeys = existingRecordings.map { "${normalizeTitle(it.title)}|${it.timestamp / 60000L}" }.toHashSet()

        val newJobs = mutableListOf<ScheduledDvrJob>()
        for (channel in channels) {
            if (!rule.channelId.isNullOrBlank() && channel.id != rule.channelId && channel.streamId != rule.streamId) {
                continue
            }
            for (prog in channel.programs) {
                if (prog.endEpochMs <= nowMs) continue
                val progNorm = normalizeTitle(prog.title)
                if (!progNorm.contains(queryNorm)) continue

                val key = "${prog.title}|${channel.streamId}|${prog.startEpochMs}"
                val recKey = "${progNorm}|${prog.startEpochMs / 60000L}"
                if (key in existingKeys || recKey in existingRecKeys) continue

                val durationMs = (prog.endEpochMs - prog.startEpochMs).coerceAtLeast(5 * 60 * 1000L)
                existingKeys.add(key)
                newJobs.add(
                    ScheduledDvrJob(
                        recordingKey = key,
                        title = prog.title,
                        streamUrl = channel.streamUrl,
                        streamId = channel.streamId,
                        isLive = true,
                        startEpochMs = prog.startEpochMs,
                        durationMs = durationMs,
                        channelId = channel.id,
                        channelName = channel.name,
                        mediaType = "SERIES",
                        prePaddingMs = rule.prePaddingMs,
                        postPaddingMs = rule.postPaddingMs,
                        seriesRuleId = rule.ruleId,
                        priority = rule.priority,
                        keepPolicy = rule.keepPolicy,
                        keepCount = rule.keepCount
                    )
                )
            }
        }
        return newJobs
    }

    fun syncSeriesRulesWithEpg(context: Context, channels: List<Channel>): Int {
        if (!FallbackPreferences.isDvrEnabled(context) || channels.isEmpty()) return 0
        val rules = getSeriesRules(context).filter { it.enabled }
        if (rules.isEmpty()) return 0

        val existingJobs = getScheduledJobs(context).toMutableList()
        val existingRecordings = DvrManager.getRecordings(context)
        val now = System.currentTimeMillis()
        var added = 0
        for (rule in rules) {
            val candidates = findMatchingProgramsForRule(rule, channels, existingJobs, existingRecordings, now)
            for (job in candidates) {
                if (scheduleJob(context, job, allowInexact = true)) {
                    existingJobs.add(job)
                    added++
                }
            }
        }
        return added
    }

    // --- Storage Quota & Auto-Cleanup ---

    fun getDvrStorageStats(context: Context): StorageStats {
        val dvrDir = context.getExternalFilesDir("DVR") ?: File(context.filesDir, "DVR")
        if (!dvrDir.exists()) dvrDir.mkdirs()
        val files = dvrDir.listFiles()?.toList().orEmpty()
        val used = files.sumOf { it.length() }
        val free = try {
            StatFs(dvrDir.path).availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
        val mediaCount = files.count { !it.extension.equals("json", true) }
        return StorageStats(usedBytes = used, freeBytes = free, fileCount = mediaCount)
    }

    fun enforceStoragePolicy(
        context: Context,
        seriesRuleId: String? = null,
        keepPolicy: KeepPolicy = KeepPolicy.UNTIL_DELETED,
        keepCount: Int = 5
    ) {
        val recordings = DvrManager.getRecordings(context)
        if (recordings.isEmpty()) return

        // 1. Enforce KEEP_LAST_N for the given series rule
        if (!seriesRuleId.isNullOrBlank() && keepPolicy == KeepPolicy.KEEP_LAST_N && keepCount > 0) {
            val seriesRecs = recordings
                .filter { it.seriesRuleId == seriesRuleId }
                .sortedByDescending { it.timestamp }
            if (seriesRecs.size > keepCount) {
                seriesRecs.drop(keepCount).forEach { rec ->
                    DvrManager.deleteRecording(rec, context)
                }
            }
        }

        // 2. Enforce UNTIL_SPACE_NEEDED when free space drops below configured floor
        val minFree = getMinFreeSpaceBytes(context)
        var free = getDvrStorageStats(context).freeBytes
        if (free < minFree) {
            val posRepo = PlaybackPositionRepository.getInstance(context)
            val candidates = DvrManager.getRecordings(context)
                .filter { it.keepPolicy == KeepPolicy.UNTIL_SPACE_NEEDED.name }
                .sortedWith(
                    compareByDescending<DvrRecording> { posRepo.getPosition(it.id)?.isWatched == true }
                        .thenBy { it.timestamp }
                )
            for (rec in candidates) {
                if (free >= minFree) break
                DvrManager.deleteRecording(rec, context)
                free = getDvrStorageStats(context).freeBytes
            }
        }
    }

    // --- Persistence helpers ---

    private fun loadScheduledJobs(context: Context): List<ScheduledDvrJob> {
        val json = context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .getString(KEY_SCHEDULED_JOBS, null) ?: return emptyList()
        return try {
            val type = object : TypeToken<List<ScheduledDvrJob>>() {}.type
            gson.fromJson<List<ScheduledDvrJob>>(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun saveScheduledJobsList(context: Context, jobs: List<ScheduledDvrJob>) {
        context.getSharedPreferences(PREFS_DVR, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SCHEDULED_JOBS, gson.toJson(jobs))
            .apply()
    }

    @Synchronized
    internal fun restoreScheduledJobFromBackup(context: Context, job: ScheduledDvrJob) {
        val normalized = job.normalized()
        if (normalized.recordingKey.isBlank() || normalized.title.isBlank()) return
        saveScheduledJob(context, normalized)
        if (normalized.status == JobStatus.SCHEDULED &&
            normalized.effectiveEndMs > System.currentTimeMillis() &&
            FallbackPreferences.isDvrEnabled(context)
        ) {
            val am = runCatching { context.getSystemService(Context.ALARM_SERVICE) }.getOrNull()
            if (am is AlarmManager) {
                runCatching { scheduleJob(context, normalized, allowInexact = true) }
            }
        }
    }

    @Synchronized
    internal fun cancelAlarmOnly(context: Context, recordingKey: String) {
        if (recordingKey.isBlank()) return
        val am = runCatching { context.getSystemService(Context.ALARM_SERVICE) }.getOrNull() as? AlarmManager
            ?: return
        val requestCode = recordingKey.hashCode()
        val intent = Intent(context, DvrAlarmReceiver::class.java).apply {
            action = "com.frank.cleantvplayer.action.DVR_ALARM.$requestCode"
        }
        val pi = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            runCatching { am.cancel(pi) }
            runCatching { pi.cancel() }
        }
    }

    @Synchronized
    internal fun rescheduleFutureScheduledJobs(
        context: Context,
        jobs: List<ScheduledDvrJob>,
        nowMs: Long = System.currentTimeMillis()
    ) {
        if (!FallbackPreferences.isDvrEnabled(context)) return
        val am = runCatching { context.getSystemService(Context.ALARM_SERVICE) }.getOrNull() as? AlarmManager
            ?: return
        @Suppress("UNUSED_VARIABLE")
        val unused = am
        jobs.forEach { raw ->
            val job = raw.normalized()
            if (job.status == JobStatus.SCHEDULED && job.effectiveEndMs > nowMs) {
                runCatching { scheduleJob(context, job, allowInexact = true) }
            }
        }
    }

    @Synchronized
    internal fun replaceAllScheduledJobs(context: Context, jobs: List<ScheduledDvrJob>) {
        saveScheduledJobsList(context, jobs.map { it.normalized() })
        notifyListeners()
    }

    @Synchronized
    internal fun replaceAllSeriesRules(context: Context, rules: List<SeriesPassRule>) {
        saveSeriesRulesList(context, rules.map { it.normalized() }.sortedBy { it.priority })
        notifyListeners()
    }
}
