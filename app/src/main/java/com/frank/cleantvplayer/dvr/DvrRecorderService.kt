package com.frank.cleantvplayer.dvr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.StatFs
import androidx.core.app.NotificationCompat
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.data.ProviderSubtitle
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.util.concurrent.TimeUnit

class DvrRecorderService : Service() {
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val gson = Gson()

    @Volatile
    private var isCancelled = false

    companion object {
        const val ACTION_START_RECORDING = "com.frank.cleantvplayer.action.START_RECORDING"
        const val ACTION_START_DOWNLOAD = "com.frank.cleantvplayer.action.START_DOWNLOAD"
        const val ACTION_CANCEL_DOWNLOAD = "com.frank.cleantvplayer.action.CANCEL_DOWNLOAD"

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
        private const val RESULT_NOTIFICATION_ID = 2002
        private const val MIN_FREE_BYTES = 50L * 1024L * 1024L
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL_DOWNLOAD) {
            isCancelled = true
            return START_NOT_STICKY
        }

        isCancelled = false
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Untitled"
        val isDownload = intent?.action == ACTION_START_DOWNLOAD

        startForeground(
            NOTIFICATION_ID,
            buildProgressNotification(
                if (isDownload) "Downloading: $title" else "Recording: $title",
                0,
                indeterminate = true,
                showCancel = isDownload
            )
        )

        val streamUrl = intent?.getStringExtra(EXTRA_STREAM_URL)
        val streamId = intent?.getIntExtra(EXTRA_STREAM_ID, -1) ?: -1
        val isLive = intent?.getBooleanExtra(EXTRA_IS_LIVE, false) ?: false
        val durationMs = intent?.getLongExtra(EXTRA_DURATION_MS, 3600000L) ?: 3600000L
        val token = intent?.getStringExtra(EXTRA_TOKEN) ?: ""
        val mediaType = intent?.getStringExtra(EXTRA_MEDIA_TYPE) ?: if (isLive) "LIVE" else "MOVIE"
        val season = intent?.getIntExtra(EXTRA_SEASON, 1) ?: 1
        val episode = intent?.getIntExtra(EXTRA_EPISODE, 1) ?: 1

        serviceScope.launch {
            try {
                if (isDownload) {
                    downloadVodTitle(title, streamUrl, streamId, mediaType, season, episode, token)
                } else {
                    recordStream(title, streamUrl, streamId, isLive, durationMs, token, mediaType, season, episode)
                }
            } finally {
                RetentionWorker.purgeExpiredFiles(applicationContext)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }

        return START_NOT_STICKY
    }

    private fun downloadVodTitle(
        title: String,
        initialUrl: String?,
        streamId: Int,
        mediaType: String,
        season: Int,
        episode: Int,
        token: String
    ) {
        val apiClient = MediaApiClient.getInstance(applicationContext)
        val userAgent = ProviderConfig.load(applicationContext).userAgent

        val linkResult = if (streamId > 0) {
            if (mediaType.equals("SERIES", ignoreCase = true)) {
                apiClient.getSeriesLinks(streamId, season, episode, token)
            } else {
                apiClient.getMovieLinks(streamId, token)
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
                downloadHlsToFile(targetUrl, mediaFile, title, qualityLabel, userAgent)
            } else {
                downloadDirectToFile(targetUrl, mediaFile, title, qualityLabel, userAgent)
            }

            if (isCancelled || !mediaFile.exists() || mediaFile.length() == 0L) {
                cleanupPartial(mediaFile, metaFile, subFile)
                showResultNotification(
                    if (isCancelled) "Download cancelled" else "Download failed",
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
                subtitlePath = subFile?.absolutePath
            )
            metaFile.writeText(gson.toJson(record))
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
        userAgent: String
    ) {
        val request = Request.Builder().url(url).header("User-Agent", userAgent).build()
        httpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body ?: throw IOException("Empty response")
            val total = body.contentLength()
            var downloaded = 0L
            var lastPct = -1
            body.byteStream().use { input ->
                FileOutputStream(dest).use { output ->
                    val buffer = ByteArray(16384)
                    while (!isCancelled) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (total > 0) {
                            val pct = ((downloaded * 100) / total).toInt().coerceIn(0, 100)
                            if (pct != lastPct && (pct % 5 == 0 || pct == 100)) {
                                lastPct = pct
                                updateProgressNotification("Downloading $qualityLabel ($pct%): $title", pct, false)
                            }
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
        userAgent: String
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
                if (isCancelled) return
                val req = Request.Builder().url(segUrl).header("User-Agent", userAgent).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("Segment HTTP ${resp.code}")
                    resp.body?.byteStream()?.use { input ->
                        input.copyTo(output, 16384)
                    }
                }
                val pct = (((idx + 1) * 100) / segmentUrls.size).coerceIn(0, 100)
                if (idx % 3 == 0 || idx == segmentUrls.lastIndex) {
                    updateProgressNotification("Downloading $qualityLabel ($pct%): $title", pct, false)
                }
            }
            output.flush()
        }
    }

    private fun checkDrm(playlistText: String) {
        if (playlistText.contains("#EXT-X-KEY", ignoreCase = true) &&
            (playlistText.contains("SAMPLE-AES", ignoreCase = true) ||
                playlistText.contains("widevine", ignoreCase = true) ||
                playlistText.contains("playready", ignoreCase = true))
        ) {
            throw IllegalStateException("DRM-protected stream")
        }
    }

    private fun fetchText(url: String, userAgent: String): String {
        val req = Request.Builder().url(url).header("User-Agent", userAgent).build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("Empty playlist")
        }
    }

    private fun pickBestVariantUrl(baseUrl: String, masterText: String): String? {
        val lines = masterText.lines()
        val variants = mutableListOf<Pair<Int, String>>()
        var pendingHeight = 0
        for (raw in lines) {
            val line = raw.trim()
            if (line.startsWith("#EXT-X-STREAM-INF")) {
                val resMatch = Regex("RESOLUTION=\\d+x(\\d+)").find(line)
                pendingHeight = resMatch?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 720
            } else if (line.isNotEmpty() && !line.startsWith("#")) {
                variants.add(pendingHeight to resolveUrl(baseUrl, line))
                pendingHeight = 0
            }
        }
        val upTo1080 = variants.filter { it.first <= 1080 }.maxByOrNull { it.first }
        return (upTo1080 ?: variants.minByOrNull { it.first })?.second
    }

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
            httpClient.newCall(req).execute().use { resp ->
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

    private suspend fun recordStream(
        title: String,
        initialUrl: String?,
        streamId: Int,
        isLive: Boolean,
        durationMs: Long,
        token: String?,
        mediaType: String = if (isLive) "LIVE" else "MOVIE",
        season: Int = 1,
        episode: Int = 1
    ) {
        var targetUrl = initialUrl
        if (targetUrl.isNullOrBlank() && streamId > 0) {
            val apiClient = MediaApiClient.getInstance(applicationContext)
            val linkResult = apiClient.getStreamLinks(
                if (isLive) "LIVE" else mediaType,
                streamId,
                token ?: "",
                season,
                episode
            )
            targetUrl = linkResult?.let {
                it.uhdLink ?: it.hdLink ?: it.sdLink ?: it.url
            }
        }

        if (targetUrl.isNullOrBlank()) return

        val dvrDir = getExternalFilesDir("DVR") ?: File(filesDir, "DVR")
        if (!dvrDir.exists()) dvrDir.mkdirs()

        val sanitizedTitle = title.replace(Regex("[^a-zA-Z0-9.-]"), "_")
        val timestamp = System.currentTimeMillis()
        val extension = if (isLive || targetUrl.contains(".m3u8")) "ts" else "mp4"
        val mediaFile = File(dvrDir, "${sanitizedTitle}_$timestamp.$extension")
        val metaFile = File(dvrDir, "${sanitizedTitle}_$timestamp.json")

        val recordingRecord = DvrRecording(
            id = "dvr_$timestamp",
            title = title,
            filePath = mediaFile.absolutePath,
            timestamp = timestamp,
            durationMs = durationMs,
            isLive = isLive,
            metaFilePath = metaFile.absolutePath,
            source = "RECORDED"
        )

        RetentionWorker.markTransferActive(mediaFile.absolutePath)
        metaFile.writeText(gson.toJson(recordingRecord))

        val deadline = System.currentTimeMillis() + durationMs
        try {
            val request = Request.Builder().url(targetUrl).build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.body ?: return
                body.byteStream().use { input ->
                    FileOutputStream(mediaFile).use { output ->
                        val buffer = ByteArray(8192)
                        while (System.currentTimeMillis() < deadline) {
                            val bytesRead = input.read(buffer)
                            if (bytesRead == -1) break
                            output.write(buffer, 0, bytesRead)
                        }
                        output.flush()
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
            if (!mediaFile.exists() || mediaFile.length() == 0L) {
                mediaFile.delete()
                metaFile.delete()
            }
        } finally {
            RetentionWorker.markTransferInactive(mediaFile.absolutePath)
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
        showCancel: Boolean
    ): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DaoTV")
            .setContentText(content)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setProgress(100, progress, indeterminate)

        if (showCancel) {
            val cancelIntent = Intent(this, DvrRecorderService::class.java).apply {
                action = ACTION_CANCEL_DOWNLOAD
            }
            val cancelPi = PendingIntent.getService(
                this,
                1,
                cancelIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, "Cancel", cancelPi)
        }
        return builder.build()
    }

    private fun updateProgressNotification(content: String, progress: Int, indeterminate: Boolean) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildProgressNotification(content, progress, indeterminate, showCancel = true))
    }

    private fun showResultNotification(title: String, content: String) {
        val manager = getSystemService(NotificationManager::class.java)
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .build()
        manager.notify(RESULT_NOTIFICATION_ID, notif)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
