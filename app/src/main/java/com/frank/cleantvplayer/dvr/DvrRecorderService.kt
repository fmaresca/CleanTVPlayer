package com.frank.cleantvplayer.dvr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.StatFs
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.data.ProviderSubtitle
import com.google.gson.Gson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class DvrRecorderService : Service() {
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val gson = Gson()

    internal data class JobControl(
        val recordingKey: String,
        val title: String,
        val cancelToken: AtomicBoolean,
        val keepPartialOnCancel: AtomicBoolean,
        val hasAcquiredTuner: AtomicBoolean,
        val notificationId: Int,
        @Volatile var coroutineJob: Job? = null
    )

    internal class JobRegistry {
        private val lock = Any()
        val activeJobs = ConcurrentHashMap<String, JobControl>()
        val activeJobsCount = AtomicInteger(0)

        fun tryRegister(recordingKey: String, jobControl: JobControl): Boolean {
            synchronized(lock) {
                if (activeJobs.containsKey(recordingKey)) return false
                activeJobs[recordingKey] = jobControl
                activeJobsCount.incrementAndGet()
                return true
            }
        }

        /**
         * Removes [jobControl] only if [activeJobs] still holds that exact instance.
         * Returns Pair(removed, remainingCount).
         */
        fun unregisterIfSame(recordingKey: String, jobControl: JobControl): Pair<Boolean, Int> {
            synchronized(lock) {
                val current = activeJobs[recordingKey]
                if (current !== jobControl) {
                    return false to activeJobsCount.get()
                }
                activeJobs.remove(recordingKey)
                val remaining = activeJobsCount.decrementAndGet().coerceAtLeast(0)
                activeJobsCount.set(remaining)
                return true to remaining
            }
        }

        fun clear() {
            synchronized(lock) {
                activeJobs.clear()
                activeJobsCount.set(0)
            }
        }
    }

    private val tunerGate = TunerGate { DvrScheduler.getMaxConcurrentTuners(applicationContext) }
    private val jobRegistry = JobRegistry()
    private val activeJobsCount get() = jobRegistry.activeJobsCount
    private val notificationSeq = AtomicInteger(0)
    private val resultNotificationSeq = AtomicInteger(0)
    private val activeJobs get() = jobRegistry.activeJobs
    private val activeCalls = ConcurrentHashMap.newKeySet<okhttp3.Call>()
    @Volatile private var lastStartId: Int = 0
    @Volatile private var latestForegroundNotification: android.app.Notification? = null
    private val powerLocksSync = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    private fun acquirePowerLocks() {
        synchronized(powerLocksSync) {
            if (wakeLock == null) {
                val pm = getSystemService(POWER_SERVICE) as? PowerManager
                wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DaoTV:DvrRecorderWakeLock")?.apply {
                    setReferenceCounted(true)
                }
            }
            if (wakeLock?.isHeld == false) {
                runCatching { wakeLock?.acquire(4L * 60L * 60L * 1000L) }
            } else {
                runCatching { wakeLock?.acquire(4L * 60L * 60L * 1000L) }
            }

            if (wifiLock == null) {
                val wm = applicationContext.getSystemService(WIFI_SERVICE) as? WifiManager
                @Suppress("DEPRECATION")
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                } else {
                    WifiManager.WIFI_MODE_FULL_HIGH_PERF
                }
                wifiLock = wm?.createWifiLock(mode, "DaoTV:DvrRecorderWifiLock")?.apply {
                    setReferenceCounted(true)
                }
            }
            runCatching { wifiLock?.acquire() }
        }
    }

    private fun releasePowerLocks(releaseAll: Boolean = false) {
        synchronized(powerLocksSync) {
            if (releaseAll) {
                while (wakeLock?.isHeld == true) {
                    runCatching { wakeLock?.release() }
                }
                while (wifiLock?.isHeld == true) {
                    runCatching { wifiLock?.release() }
                }
            } else {
                if (wakeLock?.isHeld == true) {
                    runCatching { wakeLock?.release() }
                }
                if (wifiLock?.isHeld == true) {
                    runCatching { wifiLock?.release() }
                }
            }
        }
    }

    private inline fun <T> executeTrackedCall(request: Request, block: (okhttp3.Response) -> T): T {
        val call = httpClient.newCall(request)
        activeCalls.add(call)
        return try {
            call.execute().use(block)
        } finally {
            activeCalls.remove(call)
        }
    }

    companion object {
        const val ACTION_START_RECORDING = "com.frank.cleantvplayer.action.START_RECORDING"
        const val ACTION_START_DOWNLOAD = "com.frank.cleantvplayer.action.START_DOWNLOAD"
        const val ACTION_CANCEL_DOWNLOAD = "com.frank.cleantvplayer.action.CANCEL_DOWNLOAD"
        const val ACTION_STOP_JOB = "com.frank.cleantvplayer.action.STOP_JOB"

        const val EXTRA_RECORDING_KEY = "extra_recording_key"
        const val EXTRA_CHANNEL_NAME = "extra_channel_name"
        const val EXTRA_KEEP_PARTIAL = "extra_keep_partial"
        const val EXTRA_SERIES_RULE_ID = "extra_series_rule_id"
        const val EXTRA_KEEP_POLICY = "extra_keep_policy"
        const val EXTRA_KEEP_COUNT = "extra_keep_count"

        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_STREAM_ID = "extra_stream_id"
        const val EXTRA_IS_LIVE = "extra_is_live"
        const val EXTRA_DURATION_MS = "extra_duration_ms"
        const val EXTRA_TOKEN = "extra_token"
        const val EXTRA_MEDIA_TYPE = "extra_media_type"
        const val EXTRA_SEASON = "extra_season"
        const val EXTRA_EPISODE = "extra_episode"

        private const val CHANNEL_ID = "dvr_recording_channel"
        private const val NOTIFICATION_ID = 2001
        private const val RESULT_NOTIFICATION_BASE_ID = 2100
        private const val SECONDARY_PROGRESS_BASE_ID = 2010
        private const val MIN_FREE_BYTES = 50L * 1024L * 1024L
        internal const val MIN_RECORDING_FREE_BYTES = 1536L * 1024L * 1024L // 1.5 GiB safety floor
        private const val STORAGE_CHECK_INTERVAL_MS = 30_000L

        internal fun hasSufficientRecordingSpace(
            availableBytes: Long,
            minBytes: Long = MIN_RECORDING_FREE_BYTES
        ): Boolean = availableBytes >= minBytes
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_CANCEL_DOWNLOAD -> {
                activeJobs.values.forEach {
                    it.keepPartialOnCancel.set(false)
                    it.cancelToken.set(true)
                    it.coroutineJob?.cancel()
                }
                if (activeJobs.isEmpty()) {
                    releasePowerLocks(releaseAll = true)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(lastStartId)
                }
                return START_NOT_STICKY
            }
            ACTION_STOP_JOB -> {
                val key = intent.getStringExtra(EXTRA_RECORDING_KEY)
                val keepPartial = intent.getBooleanExtra(EXTRA_KEEP_PARTIAL, false)
                if (!key.isNullOrBlank()) {
                    activeJobs[key]?.let {
                        val queuedOnly = !it.hasAcquiredTuner.get()
                        it.keepPartialOnCancel.set(if (queuedOnly) false else keepPartial)
                        it.cancelToken.set(true)
                        if (!keepPartial || queuedOnly) {
                            it.coroutineJob?.cancel()
                        }
                    }
                }
                if (activeJobs.isEmpty()) {
                    releasePowerLocks(releaseAll = true)
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf(lastStartId)
                }
                return START_NOT_STICKY
            }
        }

        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Untitled"
        val isDownload = intent?.action == ACTION_START_DOWNLOAD
        val streamUrl = intent?.getStringExtra(EXTRA_STREAM_URL)
        val streamId = intent?.getIntExtra(EXTRA_STREAM_ID, -1) ?: -1
        val isLive = intent?.getBooleanExtra(EXTRA_IS_LIVE, false) ?: false
        val durationMs = intent?.getLongExtra(EXTRA_DURATION_MS, 3600000L) ?: 3600000L
        val token = intent?.getStringExtra(EXTRA_TOKEN)?.takeIf { it.isNotBlank() }
            ?: com.frank.cleantvplayer.data.AuthRepository(this).token
        val mediaType = intent?.getStringExtra(EXTRA_MEDIA_TYPE) ?: if (isLive) "LIVE" else "MOVIE"
        val season = intent?.getIntExtra(EXTRA_SEASON, 1) ?: 1
        val episode = intent?.getIntExtra(EXTRA_EPISODE, 1) ?: 1
        val channelName = intent?.getStringExtra(EXTRA_CHANNEL_NAME)
        val seriesRuleId = intent?.getStringExtra(EXTRA_SERIES_RULE_ID)
        val keepPolicyStr = intent?.getStringExtra(EXTRA_KEEP_POLICY)
        val keepPolicy = keepPolicyStr?.let {
            runCatching { DvrScheduler.KeepPolicy.valueOf(it) }.getOrNull()
        } ?: DvrScheduler.KeepPolicy.UNTIL_DELETED
        val keepCount = intent?.getIntExtra(EXTRA_KEEP_COUNT, 5) ?: 5
        val recordingKey = intent?.getStringExtra(EXTRA_RECORDING_KEY)
            ?: "$title|$streamId|${System.currentTimeMillis()}"

        val cancelToken = AtomicBoolean(false)
        val keepPartial = AtomicBoolean(true)
        val hasAcquiredTuner = AtomicBoolean(false)
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }

        val placeholderNotif = buildProgressNotification(
            if (isDownload) "Downloading: $title" else "Recording: $title",
            0,
            indeterminate = true,
            showCancel = true,
            recordingKey = recordingKey
        )

        val tentativeSeq = notificationSeq.get()
        val notifId = if (activeJobs.isEmpty()) NOTIFICATION_ID else SECONDARY_PROGRESS_BASE_ID + (notificationSeq.getAndIncrement() % 10)
        val jobControl = JobControl(recordingKey, title, cancelToken, keepPartial, hasAcquiredTuner, notifId)

        if (!jobRegistry.tryRegister(recordingKey, jobControl)) {
            android.util.Log.i("DaoTV_DvrService", "Ignoring duplicate recording dispatch for key: $recordingKey")
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                latestForegroundNotification ?: placeholderNotif,
                fgsType
            )
            return START_NOT_STICKY
        }
        @Suppress("UNUSED_VARIABLE")
        val unusedSeq = tentativeSeq

        acquirePowerLocks()
        latestForegroundNotification = placeholderNotif
        // Always call startForeground on every start command to satisfy Android 8-15 FGS timing
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            placeholderNotif,
            fgsType
        )
        if (notifId != NOTIFICATION_ID) {
            getSystemService(NotificationManager::class.java).notify(notifId, placeholderNotif)
        }

        DvrServiceState.upsert(
            DvrServiceState.ActiveRecordingInfo(
                recordingKey = recordingKey,
                title = title,
                channelName = channelName,
                startedAtMs = System.currentTimeMillis(),
                durationMs = durationMs,
                bytesWritten = 0L,
                isDownload = isDownload,
                statusText = if (isDownload) "Queued download" else "Queued",
                streamId = streamId
            )
        )

        jobControl.coroutineJob = serviceScope.launch {
            var tunerAcquired = false
            try {
                tunerAcquired = tunerGate.acquire(cancelToken)
                hasAcquiredTuner.set(tunerAcquired)
                if (tunerAcquired && !cancelToken.get()) {
                    DvrServiceState.updateBytes(
                        recordingKey,
                        0L,
                        if (isDownload) "Downloading" else "Recording"
                    )
                    DvrScheduler.enforceStoragePolicy(applicationContext, seriesRuleId, keepPolicy, keepCount)
                    if (isDownload) {
                        downloadVodTitle(
                            title, streamUrl, streamId, mediaType, season, episode, token,
                            cancelToken, recordingKey, notifId
                        )
                    } else {
                        recordStream(
                            title, streamUrl, streamId, isLive, durationMs, token, mediaType, season, episode,
                            jobControl, channelName, seriesRuleId, keepPolicy, keepCount
                        )
                    }
                    DvrScheduler.enforceStoragePolicy(applicationContext, seriesRuleId, keepPolicy, keepCount)
                } else if (!tunerAcquired && cancelToken.get()) {
                    showResultNotification("Recording cancelled", title)
                }
            } finally {
                withContext(NonCancellable) {
                    if (tunerAcquired) {
                        tunerGate.release()
                    }
                    val (removed, _) = jobRegistry.unregisterIfSame(recordingKey, jobControl)
                    if (removed) {
                        DvrServiceState.remove(recordingKey)
                    }
                    RetentionWorker.purgeExpiredFiles(applicationContext)
                    if (notifId != NOTIFICATION_ID) {
                        getSystemService(NotificationManager::class.java).cancel(notifId)
                    }
                    withContext(Dispatchers.Main.immediate) {
                        if (activeJobs.isEmpty() && activeJobsCount.get() <= 0) {
                            releasePowerLocks(releaseAll = true)
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf(lastStartId)
                        }
                    }
                }
            }
        }

        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        activeJobs.values.forEach {
            it.keepPartialOnCancel.set(true)
            it.cancelToken.set(true)
            it.coroutineJob?.cancel()
        }
        activeCalls.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
        runCatching { httpClient.connectionPool.evictAll() }
        jobRegistry.clear()
        DvrServiceState.clearAll()
        releasePowerLocks(releaseAll = true)
        serviceScope.cancel()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(lastStartId)
    }

    private fun downloadVodTitle(
        title: String,
        initialUrl: String?,
        streamId: Int,
        mediaType: String,
        season: Int,
        episode: Int,
        token: String,
        cancelToken: AtomicBoolean,
        recordingKey: String,
        notifId: Int
    ) {
        val apiClient = MediaApiClient.getInstance(applicationContext)
        val userAgent = ProviderConfig.load(applicationContext).userAgent
        val effectiveToken = token.ifBlank { AuthRepository(applicationContext).getToken() }

        val linkResult = if (streamId > 0) {
            if (mediaType.equals("SERIES", ignoreCase = true)) {
                apiClient.getSeriesLinks(streamId, season, episode, effectiveToken)
            } else {
                apiClient.getMovieLinks(streamId, effectiveToken)
            }
        } else null

        val (targetUrl, qualityLabel) = when {
            !linkResult?.hdLink.isNullOrBlank() -> linkResult!!.hdLink!! to "HD"
            !linkResult?.sdLink.isNullOrBlank() -> linkResult!!.sdLink!! to "SD"
            !linkResult?.url.isNullOrBlank() -> linkResult!!.url!! to "Stream"
            !initialUrl.isNullOrBlank() -> initialUrl to "Stream"
            else -> null to ""
        }

        if (targetUrl.isNullOrBlank()) {
            showResultNotification("Download failed", "$title: No downloadable stream available")
            return
        }

        val dvrDir = getExternalFilesDir("DVR") ?: File(filesDir, "DVR")
        if (!dvrDir.exists()) dvrDir.mkdirs()

        val availBytes = try {
            StatFs(dvrDir.path).availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
        if (availBytes < MIN_FREE_BYTES) {
            showResultNotification("Download failed", "$title: Storage full")
            return
        }

        val sanitizedTitle = title.replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val timestamp = System.currentTimeMillis()
        val isHls = targetUrl.contains(".m3u8", ignoreCase = true)
        val extension = if (isHls) "ts" else "mp4"
        val mediaFile = File(dvrDir, "${sanitizedTitle}_$timestamp.$extension")
        val metaFile = File(dvrDir, "${sanitizedTitle}_$timestamp.json")
        var subFile: File? = null

        RetentionWorker.markTransferActive(mediaFile.absolutePath)
        try {
            if (isHls) {
                downloadHlsToFile(targetUrl, mediaFile, title, qualityLabel, userAgent, cancelToken, recordingKey, notifId)
            } else {
                downloadDirectToFile(targetUrl, mediaFile, title, qualityLabel, userAgent, cancelToken, recordingKey, notifId)
            }

            if (cancelToken.get() || !mediaFile.exists() || mediaFile.length() == 0L) {
                cleanupPartial(mediaFile, metaFile, subFile)
                showResultNotification(
                    if (cancelToken.get()) "Download cancelled" else "Download failed",
                    title
                )
                return
            }

            // Download best subtitle if provider returned any
            val bestSub = pickBestSubtitle(linkResult?.subtitles.orEmpty())
            if (bestSub != null) {
                subFile = downloadSubtitleFile(bestSub, "${sanitizedTitle}_$timestamp", userAgent)
            }

            val record = DvrRecording(
                id = "dvr_$timestamp",
                title = title,
                filePath = mediaFile.absolutePath,
                timestamp = timestamp,
                durationMs = 0L,
                isLive = false,
                metaFilePath = metaFile.absolutePath,
                source = "DOWNLOADED",
                quality = qualityLabel,
                subtitlePath = subFile?.absolutePath,
                sizeBytes = mediaFile.length()
            )
            try {
                com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(metaFile, gson.toJson(record))
            } catch (t: Throwable) {
                t.printStackTrace()
            }
            DvrScheduler.notifyDataChanged()
            DvrTranscodeWorker.enqueue(applicationContext, metaFile.absolutePath, title)
            com.frank.cleantvplayer.cloud.CloudUploadService.enqueueRecording(applicationContext, record, metaFile)
            showResultNotification("Download complete", "$title ($qualityLabel)")
        } catch (e: IOException) {
            cleanupPartial(mediaFile, metaFile, subFile)
            val msg = if (e.message?.contains("ENOSPC", ignoreCase = true) == true ||
                e.message?.contains("space", ignoreCase = true) == true
            ) {
                "$title: Storage full"
            } else {
                "$title: ${e.message ?: "Network error"}"
            }
            showResultNotification("Download failed", msg)
        } catch (e: IllegalStateException) {
            cleanupPartial(mediaFile, metaFile, subFile)
            showResultNotification("Download unavailable", "$title: ${e.message ?: "Unsupported stream"}")
        } catch (e: Exception) {
            cleanupPartial(mediaFile, metaFile, subFile)
            showResultNotification("Download failed", "$title: ${e.message ?: "Error"}")
        } finally {
            RetentionWorker.markTransferInactive(mediaFile.absolutePath)
        }
    }

    private fun downloadDirectToFile(
        url: String,
        dest: File,
        title: String,
        qualityLabel: String,
        userAgent: String,
        cancelToken: AtomicBoolean,
        recordingKey: String,
        notifId: Int
    ) {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).build()
        executeTrackedCall(request) { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty response")
            val total = body.contentLength()
            var downloaded = 0L
            var lastPct = -1
            body.byteStream().use { input ->
                FileOutputStream(dest).use { output ->
                    val buffer = ByteArray(16384)
                    while (!cancelToken.get()) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct && (pct % 5 == 0 || pct == 100)) {
                                lastPct = pct
                                DvrServiceState.updateBytes(recordingKey, downloaded, "Downloading ($pct%)")
                                updateProgressNotification("Downloading $qualityLabel ($pct%): $title", pct, false, notifId, recordingKey)
                            }
                        } else if (downloaded % (256 * 1024) < 16384) {
                            DvrServiceState.updateBytes(recordingKey, downloaded)
                        }
                    }
                    output.flush()
                }
            }
        }
    }

    private fun downloadHlsToFile(
        playlistUrl: String,
        dest: File,
        title: String,
        qualityLabel: String,
        userAgent: String,
        cancelToken: AtomicBoolean,
        recordingKey: String,
        notifId: Int
    ) {
        var activeUrl = playlistUrl
        var playlistText = fetchText(activeUrl, userAgent)
        checkDrm(playlistText)

        // Resolve master playlist if needed (prefer up to 1080p)
        if (playlistText.contains("#EXT-X-STREAM-INF")) {
            val variant = pickBestVariantUrl(activeUrl, playlistText)
                ?: throw IllegalStateException("No playable HLS variant")
            activeUrl = variant
            playlistText = fetchText(activeUrl, userAgent)
            checkDrm(playlistText)
        }

        val segmentUrls = parseSegmentUrls(activeUrl, playlistText)
        if (segmentUrls.isEmpty()) throw IllegalStateException("No segments in playlist")

        FileOutputStream(dest).use { output ->
            segmentUrls.forEachIndexed { idx, segUrl ->
                if (cancelToken.get()) return
                val req = Request.Builder().url(segUrl).header("User-Agent", userAgent).build()
                executeTrackedCall(req) { resp ->
                    if (!resp.isSuccessful) throw IOException("Segment HTTP ${resp.code}")
                    resp.body?.byteStream()?.use { input ->
                        input.copyTo(output, 16384)
                    }
                }
                val pct = (((idx + 1) * 100) / segmentUrls.size).coerceIn(0, 100)
                if (idx % 3 == 0 || idx == segmentUrls.lastIndex) {
                    DvrServiceState.updateBytes(recordingKey, dest.length(), "Downloading ($pct%)")
                    updateProgressNotification("Downloading $qualityLabel ($pct%): $title", pct, false, notifId, recordingKey)
                }
            }
            output.flush()
        }
    }

    private fun checkDrm(playlistText: String) {
        if (playlistText.contains("#EXT-X-KEY", ignoreCase = true)) {
            if (playlistText.contains("METHOD=AES-128", ignoreCase = true)) {
                throw IllegalStateException("Encrypted HLS stream not supported for offline download")
            }
            if (playlistText.contains("SAMPLE-AES", ignoreCase = true) ||
                playlistText.contains("widevine", ignoreCase = true) ||
                playlistText.contains("playready", ignoreCase = true)
            ) {
                throw IllegalStateException("DRM-protected stream")
            }
        }
    }

    private fun fetchText(url: String, userAgent: String): String {
        val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
        executeTrackedCall(req) { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("Empty playlist")
        }
    }

    private fun pickBestVariantUrl(baseUrl: String, masterText: String): String? =
        DvrTranscodePlanner.pickBestVariantUrl(
            baseUrl = baseUrl,
            masterText = masterText,
            profile = DvrScheduler.getCompressionProfile(applicationContext)
        )

    private fun parseSegmentUrls(baseUrl: String, mediaText: String): List<String> {
        return mediaText.lines()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { resolveUrl(baseUrl, it) }
    }

    private fun resolveUrl(baseUrl: String, relative: String): String {
        return if (relative.startsWith("http://", true) || relative.startsWith("https://", true)) {
            relative
        } else {
            URI(baseUrl).resolve(relative).toString()
        }
    }

    private fun pickBestSubtitle(subs: List<ProviderSubtitle>): ProviderSubtitle? {
        if (subs.isEmpty()) return null
        return subs.firstOrNull { it.iso_lang.equals("th", true) || it.display_language.contains("thai", true) }
            ?: subs.firstOrNull { it.iso_lang.equals("en", true) || it.display_language.contains("eng", true) }
            ?: subs.firstOrNull()
    }

    private fun downloadSubtitleFile(sub: ProviderSubtitle, baseName: String, userAgent: String): File? {
        if (sub.URL.isBlank()) return null
        val subDir = getExternalFilesDir("Subtitles") ?: return null
        if (!subDir.exists()) subDir.mkdirs()
        val ext = if (sub.URL.contains(".vtt", true)) "vtt" else "srt"
        val dest = File(subDir, "$baseName.$ext")
        return try {
            val req = Request.Builder().url(sub.URL).header("User-Agent", userAgent).build()
            executeTrackedCall(req) { resp ->
                if (!resp.isSuccessful) return null
                resp.body?.byteStream()?.use { input ->
                    FileOutputStream(dest).use { output -> input.copyTo(output) }
                }
            }
            if (dest.exists() && dest.length() > 0) dest else {
                dest.delete()
                null
            }
        } catch (_: Exception) {
            dest.delete()
            null
        }
    }

    private fun cleanupPartial(mediaFile: File, metaFile: File, subFile: File?) {
        mediaFile.delete()
        metaFile.delete()
        subFile?.delete()
    }

    private fun isStorageLow(dir: File): Boolean {
        val minFree = DvrScheduler.getMinFreeSpaceBytes(applicationContext)
        val avail = try {
            StatFs(dir.path).availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
        return avail < minFree
    }

    private suspend fun recordStream(
        title: String,
        initialUrl: String?,
        streamId: Int,
        isLive: Boolean,
        durationMs: Long,
        token: String?,
        mediaType: String = if (isLive) "LIVE" else "MOVIE",
        season: Int = 1,
        episode: Int = 1,
        jobControl: JobControl,
        channelName: String? = null,
        seriesRuleId: String? = null,
        keepPolicy: DvrScheduler.KeepPolicy = DvrScheduler.KeepPolicy.UNTIL_DELETED,
        keepCount: Int = 5
    ) {
        val cancelToken = jobControl.cancelToken
        val recordingKey = jobControl.recordingKey
        val notifId = jobControl.notificationId
        val userAgent = ProviderConfig.load(applicationContext).userAgent
        var effectiveToken = token?.takeIf { it.isNotBlank() } ?: AuthRepository(applicationContext).getToken()
        var targetUrl = initialUrl
        if (targetUrl.isNullOrBlank() && streamId > 0) {
            val apiClient = MediaApiClient.getInstance(applicationContext)
            var linkResult = apiClient.getStreamLinks(
                if (isLive) "LIVE" else mediaType,
                streamId,
                effectiveToken,
                season,
                episode
            )
            if (linkResult == null) {
                val freshToken = AuthRepository(applicationContext).getToken()
                if (freshToken.isNotBlank() && freshToken != effectiveToken) {
                    effectiveToken = freshToken
                    linkResult = apiClient.getStreamLinks(
                        if (isLive) "LIVE" else mediaType,
                        streamId,
                        effectiveToken,
                        season,
                        episode
                    )
                }
            }
            targetUrl = linkResult?.let {
                it.uhdLink ?: it.hdLink ?: it.sdLink ?: it.url
            }
        }

        if (targetUrl.isNullOrBlank()) {
            showResultNotification("Recording failed", "$title: No stream URL available")
            return
        }

        val dvrDir = getExternalFilesDir("DVR") ?: File(filesDir, "DVR")
        if (!dvrDir.exists()) dvrDir.mkdirs()

        val availBytes = try {
            StatFs(dvrDir.path).availableBytes
        } catch (_: Exception) {
            Long.MAX_VALUE
        }
        if (!hasSufficientRecordingSpace(availBytes)) {
            val availMb = (availBytes / (1024L * 1024L)).coerceAtLeast(0L)
            val msg = "Low storage (${availMb} MB free). Need at least 1.5 GB free to record."
            showResultNotification("Recording cancelled", "$title: $msg")
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(applicationContext, msg, android.widget.Toast.LENGTH_LONG).show()
            }
            return
        }

        val sanitizedTitle = title.replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val timestamp = System.currentTimeMillis()
        val isHlsUrl = targetUrl.contains(".m3u8", ignoreCase = true)
        val extension = if (isLive || isHlsUrl) "ts" else "mp4"
        var activeMediaFile = File(dvrDir, "${sanitizedTitle}_$timestamp.$extension")
        val metaFile = File(dvrDir, "${sanitizedTitle}_$timestamp.json")

        var recordingRecord = DvrRecording(
            id = "dvr_$timestamp",
            title = title,
            filePath = activeMediaFile.absolutePath,
            timestamp = timestamp,
            durationMs = durationMs,
            isLive = isLive,
            metaFilePath = metaFile.absolutePath,
            source = "RECORDED",
            seriesRuleId = seriesRuleId,
            keepPolicy = keepPolicy.name,
            mediaType = mediaType
        )

        RetentionWorker.markTransferActive(activeMediaFile.absolutePath)
        DvrServiceState.setFilePath(recordingKey, activeMediaFile.absolutePath)
        val startTime = System.currentTimeMillis()
        val deadline = startTime + durationMs
        val lowStorageStopped = AtomicBoolean(false)
        try {
            if (isHlsUrl) {
                recordLiveHls(targetUrl, activeMediaFile, title, userAgent, startTime, deadline, cancelToken, lowStorageStopped, recordingKey, notifId)
            } else {
                val request = Request.Builder().url(targetUrl).header("User-Agent", userAgent).build()
                executeTrackedCall(request) { response ->
                    if (!response.isSuccessful) {
                        throw IOException("HTTP ${response.code}")
                    }
                    val body = response.body ?: throw IOException("Empty response")
                    val contentType = response.header("Content-Type") ?: ""
                    val rawStream = body.byteStream()
                    val probe = ByteArray(16)
                    val probeRead = rawStream.read(probe)
                    val probeStr = if (probeRead > 0) String(probe, 0, probeRead, Charsets.UTF_8) else ""
                    if (contentType.contains("mpegurl", ignoreCase = true) || probeStr.trimStart().startsWith("#EXTM3U")) {
                        val rest = rawStream.bufferedReader().readText()
                        val initialPlaylist = probeStr + rest
                        if (!activeMediaFile.extension.equals("ts", ignoreCase = true)) {
                            RetentionWorker.markTransferInactive(activeMediaFile.absolutePath)
                            activeMediaFile = File(dvrDir, "${sanitizedTitle}_$timestamp.ts")
                            recordingRecord = recordingRecord.copy(filePath = activeMediaFile.absolutePath, isLive = true)
                            RetentionWorker.markTransferActive(activeMediaFile.absolutePath)
                            DvrServiceState.setFilePath(recordingKey, activeMediaFile.absolutePath)
                        }
                        recordLiveHls(
                            playlistUrl = targetUrl,
                            dest = activeMediaFile,
                            title = title,
                            userAgent = userAgent,
                            startTime = startTime,
                            deadline = deadline,
                            cancelToken = cancelToken,
                            lowStorageStopped = lowStorageStopped,
                            recordingKey = recordingKey,
                            notifId = notifId,
                            prefetchedPlaylist = initialPlaylist
                        )
                    } else {
                        var totalWritten = 0L
                        var lastNotifyMs = 0L
                        var lastStorageCheckMs = System.currentTimeMillis()
                        var consecutiveErrors = 0
                        val backoffStepsMs = longArrayOf(2000L, 4000L, 8000L, 15000L, 15000L)

                        // Write initial probed bytes from first connection
                        FileOutputStream(activeMediaFile, false).use { output ->
                            if (probeRead > 0) {
                                output.write(probe, 0, probeRead)
                                totalWritten += probeRead
                            }
                            val buffer = ByteArray(8192)
                            while (System.currentTimeMillis() < deadline && !cancelToken.get() && !lowStorageStopped.get()) {
                                val bytesRead = rawStream.read(buffer)
                                if (bytesRead == -1) break
                                output.write(buffer, 0, bytesRead)
                                totalWritten += bytesRead
                                val now = System.currentTimeMillis()
                                if (now - lastStorageCheckMs >= STORAGE_CHECK_INTERVAL_MS) {
                                    lastStorageCheckMs = now
                                    if (isStorageLow(dvrDir)) {
                                        android.util.Log.w(
                                            "DvrRecorderService",
                                            "Stopping recording '$title' early due to low storage"
                                        )
                                        lowStorageStopped.set(true)
                                        break
                                    }
                                }
                                if (now - lastNotifyMs >= 2000L) {
                                    lastNotifyMs = now
                                    val pct = (((now - startTime) * 100) / durationMs.coerceAtLeast(1L)).toInt().coerceIn(0, 100)
                                    DvrServiceState.updateBytes(recordingKey, totalWritten, "Recording ($pct%)")
                                    updateProgressNotification("Recording ($pct%): $title", pct, false, notifId, recordingKey)
                                }
                            }
                            output.flush()
                        }

                        // Bounded reconnect loop for live TS streams if connection drops before deadline
                        while (isLive && System.currentTimeMillis() < deadline && !cancelToken.get() && !lowStorageStopped.get() && consecutiveErrors < 5) {
                            val delayMs = backoffStepsMs[consecutiveErrors.coerceAtMost(backoffStepsMs.lastIndex)]
                            android.util.Log.w("DvrRecorderService", "Live TS stream ended early for '$title'; reconnecting in ${delayMs}ms (attempt ${consecutiveErrors + 1}/5)")
                            try {
                                Thread.sleep(delayMs)
                            } catch (_: InterruptedException) {
                                break
                            }
                            if (System.currentTimeMillis() >= deadline || cancelToken.get() || lowStorageStopped.get()) break

                            var bytesThisAttempt = 0L
                            try {
                                val reconnectReq = Request.Builder().url(targetUrl).header("User-Agent", userAgent).build()
                                executeTrackedCall(reconnectReq) { recResp ->
                                    if (!recResp.isSuccessful) throw IOException("HTTP ${recResp.code}")
                                    val recBody = recResp.body ?: throw IOException("Empty response")
                                    recBody.byteStream().use { recStream ->
                                        FileOutputStream(activeMediaFile, true).use { appendOut ->
                                            val buffer = ByteArray(8192)
                                            while (System.currentTimeMillis() < deadline && !cancelToken.get() && !lowStorageStopped.get()) {
                                                val bytesRead = recStream.read(buffer)
                                                if (bytesRead == -1) break
                                                appendOut.write(buffer, 0, bytesRead)
                                                bytesThisAttempt += bytesRead
                                                totalWritten += bytesRead
                                                if (bytesThisAttempt > 0L && consecutiveErrors > 0) {
                                                    consecutiveErrors = 0
                                                }
                                                val now = System.currentTimeMillis()
                                                if (now - lastStorageCheckMs >= STORAGE_CHECK_INTERVAL_MS) {
                                                    lastStorageCheckMs = now
                                                    if (isStorageLow(dvrDir)) {
                                                        lowStorageStopped.set(true)
                                                        break
                                                    }
                                                }
                                                if (now - lastNotifyMs >= 2000L) {
                                                    lastNotifyMs = now
                                                    val pct = (((now - startTime) * 100) / durationMs.coerceAtLeast(1L)).toInt().coerceIn(0, 100)
                                                    DvrServiceState.updateBytes(recordingKey, totalWritten, "Recording ($pct%)")
                                                    updateProgressNotification("Recording ($pct%): $title", pct, false, notifId, recordingKey)
                                                }
                                            }
                                            appendOut.flush()
                                        }
                                    }
                                }
                                if (bytesThisAttempt == 0L) {
                                    consecutiveErrors++
                                }
                            } catch (e: Exception) {
                                if (cancelToken.get()) break
                                consecutiveErrors++
                                android.util.Log.w("DvrRecorderService", "Reconnect failed for '$title': ${e.message}")
                            }
                        }
                    }
                }
            }

            val shouldDiscard = cancelToken.get() && !jobControl.keepPartialOnCancel.get()
            if (shouldDiscard || !activeMediaFile.exists() || activeMediaFile.length() == 0L) {
                cleanupPartial(activeMediaFile, metaFile, null)
                showResultNotification(
                    if (cancelToken.get()) "Recording cancelled" else "Recording failed",
                    title
                )
            } else {
                val actualDuration = (System.currentTimeMillis() - startTime).coerceAtLeast(1000L)
                val finalRecord = recordingRecord.copy(
                    durationMs = actualDuration,
                    sizeBytes = activeMediaFile.length(),
                    channelName = channelName
                )
                try {
                    com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(
                        metaFile,
                        gson.toJson(finalRecord)
                    )
                } catch (t: Throwable) {
                    t.printStackTrace()
                }
                DvrScheduler.notifyDataChanged()
                DvrTranscodeWorker.enqueue(applicationContext, metaFile.absolutePath, title)
                com.frank.cleantvplayer.cloud.CloudUploadService.enqueueRecording(applicationContext, finalRecord, metaFile)
                val resultTitle = when {
                    lowStorageStopped.get() -> "Recording stopped (low storage)"
                    cancelToken.get() -> "Recording stopped & saved"
                    else -> "Recording complete"
                }
                val resultBody = if (lowStorageStopped.get()) {
                    "$title — saved partial recording because free space fell below minimum"
                } else {
                    title
                }
                showResultNotification(resultTitle, resultBody)
            }
        } catch (e: CancellationException) {
            val shouldDiscard = !jobControl.keepPartialOnCancel.get() || !activeMediaFile.exists() || activeMediaFile.length() == 0L
            if (shouldDiscard) {
                cleanupPartial(activeMediaFile, metaFile, null)
                showResultNotification("Recording cancelled", title)
            } else {
                val actualDuration = (System.currentTimeMillis() - startTime).coerceAtLeast(1000L)
                val finalRecord = recordingRecord.copy(
                    durationMs = actualDuration,
                    sizeBytes = activeMediaFile.length(),
                    channelName = channelName
                )
                try {
                    com.frank.cleantvplayer.util.AtomicFileHelper.writeTextAtomic(
                        metaFile,
                        gson.toJson(finalRecord)
                    )
                } catch (t: Throwable) {
                    t.printStackTrace()
                }
                DvrScheduler.notifyDataChanged()
                DvrTranscodeWorker.enqueue(applicationContext, metaFile.absolutePath, title)
                com.frank.cleantvplayer.cloud.CloudUploadService.enqueueRecording(applicationContext, finalRecord, metaFile)
                showResultNotification("Recording stopped & saved", title)
            }
            throw e
        } catch (e: IllegalStateException) {
            cleanupPartial(activeMediaFile, metaFile, null)
            showResultNotification("Recording unavailable", "$title: ${e.message ?: "Unsupported stream"}")
        } catch (e: Exception) {
            e.printStackTrace()
            cleanupPartial(activeMediaFile, metaFile, null)
            showResultNotification("Recording failed", "$title: ${e.message ?: "Error"}")
        } finally {
            RetentionWorker.markTransferInactive(activeMediaFile.absolutePath)
        }
    }

    private suspend fun recordLiveHls(
        playlistUrl: String,
        dest: File,
        title: String,
        userAgent: String,
        startTime: Long,
        deadline: Long,
        cancelToken: AtomicBoolean,
        lowStorageStopped: AtomicBoolean,
        recordingKey: String,
        notifId: Int,
        prefetchedPlaylist: String? = null
    ) {
        var activeUrl = playlistUrl
        var playlistText = prefetchedPlaylist ?: fetchText(activeUrl, userAgent)
        checkDrm(playlistText)

        if (playlistText.contains("#EXT-X-STREAM-INF")) {
            val variant = pickBestVariantUrl(activeUrl, playlistText)
                ?: throw IllegalStateException("No playable HLS variant")
            activeUrl = variant
            playlistText = fetchText(activeUrl, userAgent)
            checkDrm(playlistText)
        }

        val seenKeys = LinkedHashSet<String>()
        val totalDuration = (deadline - startTime).coerceAtLeast(1L)
        var lastPct = -1
        var lastStorageCheckMs = System.currentTimeMillis()
        val storageDir = dest.parentFile ?: dest

        FileOutputStream(dest, false).use { output ->
            var firstPass = true
            while (System.currentTimeMillis() < deadline && !cancelToken.get() && !lowStorageStopped.get()) {
                val nowLoop = System.currentTimeMillis()
                if (nowLoop - lastStorageCheckMs >= STORAGE_CHECK_INTERVAL_MS) {
                    lastStorageCheckMs = nowLoop
                    if (isStorageLow(storageDir)) {
                        android.util.Log.w(
                            "DvrRecorderService",
                            "Stopping HLS recording '$title' early due to low storage"
                        )
                        lowStorageStopped.set(true)
                        break
                    }
                }
                val currentText = if (firstPass) {
                    firstPass = false
                    playlistText
                } else {
                    try {
                        fetchText(activeUrl, userAgent)
                    } catch (e: IOException) {
                        if (dest.exists() && dest.length() > 0L) {
                            // Transient network blip during live poll: wait and retry until deadline
                            delay(2000L)
                            continue
                        } else {
                            throw e
                        }
                    }
                }
                checkDrm(currentText)

                val mediaSequence = Regex("#EXT-X-MEDIA-SEQUENCE:(\\d+)")
                    .find(currentText)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L
                val targetDurationSec = Regex("#EXT-X-TARGETDURATION:(\\d+)")
                    .find(currentText)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 4L
                val segmentUrls = parseSegmentUrls(activeUrl, currentText)

                segmentUrls.forEachIndexed { idx, segUrl ->
                    if (System.currentTimeMillis() >= deadline || cancelToken.get() || lowStorageStopped.get()) return@forEachIndexed
                    val segNow = System.currentTimeMillis()
                    if (segNow - lastStorageCheckMs >= STORAGE_CHECK_INTERVAL_MS) {
                        lastStorageCheckMs = segNow
                        if (isStorageLow(storageDir)) {
                            android.util.Log.w(
                                "DvrRecorderService",
                                "Stopping HLS recording '$title' early due to low storage"
                            )
                            lowStorageStopped.set(true)
                            return@forEachIndexed
                        }
                    }
                    val segKey = "${mediaSequence + idx}|$segUrl"
                    if (seenKeys.add(segKey)) {
                        val req = Request.Builder().url(segUrl).header("User-Agent", userAgent).build()
                        executeTrackedCall(req) { resp ->
                            if (!resp.isSuccessful) throw IOException("Segment HTTP ${resp.code}")
                            resp.body?.byteStream()?.use { input ->
                                input.copyTo(output, 16384)
                            }
                        }
                        if (seenKeys.size > 600) {
                            val iter = seenKeys.iterator()
                            repeat(200) {
                                if (iter.hasNext()) {
                                    iter.next()
                                    iter.remove()
                                }
                            }
                        }
                    }
                }
                output.flush()

                val elapsed = (System.currentTimeMillis() - startTime).coerceAtLeast(0L)
                val pct = ((elapsed * 100) / totalDuration).toInt().coerceIn(0, 100)
                DvrServiceState.updateBytes(recordingKey, dest.length(), "Recording ($pct%)")
                if (pct != lastPct && (pct % 5 == 0 || pct == 100)) {
                    lastPct = pct
                    updateProgressNotification("Recording ($pct%): $title", pct, false, notifId, recordingKey)
                }

                if (currentText.contains("#EXT-X-ENDLIST")) break

                val pollWaitMs = ((targetDurationSec * 1000L) / 2L).coerceIn(1000L, 4000L)
                var waited = 0L
                while (waited < pollWaitMs && System.currentTimeMillis() < deadline && !cancelToken.get() && !lowStorageStopped.get()) {
                    val step = minOf(250L, pollWaitMs - waited)
                    delay(step)
                    waited += step
                }
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DVR & Downloads",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows notification while recording or downloading"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildProgressNotification(
        content: String,
        progress: Int,
        indeterminate: Boolean,
        showCancel: Boolean,
        recordingKey: String? = null
    ): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DaoTV")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .setProgress(100, progress, indeterminate)

        if (showCancel) {
            val cancelIntent = Intent(this, DvrRecorderService::class.java).apply {
                if (!recordingKey.isNullOrBlank()) {
                    action = ACTION_STOP_JOB
                    putExtra(EXTRA_RECORDING_KEY, recordingKey)
                    putExtra(EXTRA_KEEP_PARTIAL, false)
                } else {
                    action = ACTION_CANCEL_DOWNLOAD
                }
            }
            val cancelPi = PendingIntent.getService(
                this,
                recordingKey?.hashCode() ?: 1,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPi)
        }
        return builder.build()
    }

    private fun updateProgressNotification(
        content: String,
        progress: Int,
        indeterminate: Boolean,
        notifId: Int = NOTIFICATION_ID,
        recordingKey: String? = null
    ) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(
            notifId,
            buildProgressNotification(content, progress, indeterminate, showCancel = true, recordingKey = recordingKey)
        )
    }

    private fun showResultNotification(title: String, content: String) {
        if (!com.frank.cleantvplayer.util.ReminderNotificationManager.areNotificationsEnabled(this)) return
        val manager = getSystemService(NotificationManager::class.java)
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .build()
        val id = RESULT_NOTIFICATION_BASE_ID + (resultNotificationSeq.getAndIncrement() % 50)
        manager.notify(id, notif)
    }

    override fun onDestroy() {
        releasePowerLocks(releaseAll = true)
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
