package com.frank.cleantvplayer.dvr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.MediaApiClient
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
import java.io.InputStream
import java.util.concurrent.TimeUnit

class DvrRecorderService : Service() {
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    private val gson = Gson()

    companion object {
        const val ACTION_START_RECORDING = "com.frank.cleantvplayer.action.START_RECORDING"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_STREAM_URL = "extra_stream_url"
        const val EXTRA_STREAM_ID = "extra_stream_id"
        const val EXTRA_IS_LIVE = "extra_is_live"
        const val EXTRA_DURATION_MS = "extra_duration_ms"
        const val EXTRA_TOKEN = "extra_token"

        private const val CHANNEL_ID = "dvr_recording_channel"
        private const val NOTIFICATION_ID = 2001
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val title = intent?.getStringExtra(EXTRA_TITLE) ?: "Untitled Recording"
        startForeground(NOTIFICATION_ID, buildNotification("Recording: $title"))

        val streamUrl = intent?.getStringExtra(EXTRA_STREAM_URL)
        val streamId = intent?.getIntExtra(EXTRA_STREAM_ID, -1) ?: -1
        val isLive = intent?.getBooleanExtra(EXTRA_IS_LIVE, false) ?: false
        val durationMs = intent?.getLongExtra(EXTRA_DURATION_MS, 3600000L) ?: 3600000L
        val token = intent?.getStringExtra(EXTRA_TOKEN)

        serviceScope.launch {
            try {
                recordStream(title, streamUrl, streamId, isLive, durationMs, token)
            } finally {
                RetentionWorker.purgeExpiredFiles(applicationContext)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
        }

        return START_NOT_STICKY
    }

    private suspend fun recordStream(
        title: String,
        initialUrl: String?,
        streamId: Int,
        isLive: Boolean,
        durationMs: Long,
        token: String?
    ) {
        var targetUrl = initialUrl
        if (targetUrl.isNullOrBlank() && streamId > 0) {
            val apiClient = MediaApiClient.getInstance(applicationContext)
            val linkResult = apiClient.getStreamLinks(if (isLive) "LIVE" else "MOVIE", streamId, token ?: "")
            targetUrl = linkResult?.let {
                it.uhdLink ?: it.hdLink ?: it.sdLink ?: it.url
            }
        }

        if (targetUrl.isNullOrBlank()) {
            return
        }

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
            metaFilePath = metaFile.absolutePath
        )

        // Write companion metadata file
        metaFile.writeText(gson.toJson(recordingRecord))

        val deadline = System.currentTimeMillis() + durationMs
        try {
            val request = Request.Builder().url(targetUrl).build()
            httpClient.newCall(request).execute().use { response ->
                val body = response.body ?: return
                body.byteStream().use { input ->
                    FileOutputStream(mediaFile).use { output ->
                        val buffer = ByteArray(8192)
                        var bytesRead = 0
                        while (System.currentTimeMillis() < deadline && input.read(buffer).also { bytesRead = it } != -1) {
                            output.write(buffer, 0, bytesRead)
                        }
                        output.flush()
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "DVR Recording Service",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows notification while background recording is active"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("CleanTVPlayer DVR")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
