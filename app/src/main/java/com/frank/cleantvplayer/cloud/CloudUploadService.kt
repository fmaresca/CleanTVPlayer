package com.frank.cleantvplayer.cloud

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.dvr.DvrScheduler
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground Service (dataSync) that processes ONE cloud upload at a time.
 * Uses resumable 8 MiB chunks, persists session URI & byte offset in CloudUploadDb,
 * respects Wi-Fi-only & bandwidth cap settings, and survives Fire OS background kills.
 */
class CloudUploadService : Service() {
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val gson = Gson()
    private val isLoopRunning = AtomicBoolean(false)
    private val pauseRequested = AtomicBoolean(false)
    private var workerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var currentJobId: Long = -1L

    companion object {
        const val ACTION_PROCESS_QUEUE = "com.frank.cleantvplayer.cloud.PROCESS_QUEUE"
        const val ACTION_PAUSE_ALL = "com.frank.cleantvplayer.cloud.PAUSE_ALL"
        const val ACTION_PAUSE_JOB = "com.frank.cleantvplayer.cloud.PAUSE_JOB"
        const val ACTION_RESUME_JOB = "com.frank.cleantvplayer.cloud.RESUME_JOB"
        const val ACTION_CANCEL_JOB = "com.frank.cleantvplayer.cloud.CANCEL_JOB"
        const val EXTRA_JOB_ID = "extra_job_id"

        private const val CHANNEL_ID = "cloud_upload_channel"
        private const val NOTIF_ID = 3001
        private const val MAX_RETRIES = 6

        private val listeners = CopyOnWriteArraySet<() -> Unit>()

        fun addListener(listener: () -> Unit) {
            listeners.add(listener)
        }

        fun removeListener(listener: () -> Unit) {
            listeners.remove(listener)
        }

        fun notifyChanged() {
            listeners.forEach { runCatching { it.invoke() } }
        }

        fun kick(context: Context) {
            val appCtx = context.applicationContext
            if (!CloudTokenStore.isSignedIn(appCtx, GoogleDriveProvider.providerId)) return
            val db = CloudUploadDb.getInstance(appCtx)
            if (!db.hasPendingJobs()) return
            val intent = Intent(appCtx, CloudUploadService::class.java).apply {
                action = ACTION_PROCESS_QUEUE
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            }
        }

        fun enqueueRecording(context: Context, recording: DvrRecording, metaFile: File?) {
            val appCtx = context.applicationContext
            if (!CloudPreferences.isAutoUploadEnabled(appCtx)) return
            if (!CloudTokenStore.isSignedIn(appCtx, GoogleDriveProvider.providerId)) return
            val mediaFile = File(recording.filePath)
            if (!mediaFile.exists() || mediaFile.length() <= 0L) return
            val db = CloudUploadDb.getInstance(appCtx)
            if (db.getJobByRecordingId(recording.id) != null) return
            db.enqueue(
                providerId = GoogleDriveProvider.providerId,
                recordingId = recording.id,
                title = recording.title,
                localPath = mediaFile.absolutePath,
                sidecarPath = metaFile?.absolutePath ?: recording.metaFilePath,
                totalBytes = mediaFile.length(),
                sha256 = recording.sha256
            )
            notifyChanged()
            kick(appCtx)
        }

        fun pauseJob(context: Context, jobId: Long) {
            val db = CloudUploadDb.getInstance(context)
            db.markStatus(jobId, UploadStatus.PAUSED, "Paused by user")
            notifyChanged()
            val intent = Intent(context, CloudUploadService::class.java).apply {
                action = ACTION_PAUSE_JOB
                putExtra(EXTRA_JOB_ID, jobId)
            }
            runCatching { context.startService(intent) }
        }

        fun resumeJob(context: Context, jobId: Long) {
            val db = CloudUploadDb.getInstance(context)
            db.markStatus(jobId, UploadStatus.QUEUED, resetRetry = true)
            notifyChanged()
            kick(context)
        }

        fun cancelJob(context: Context, jobId: Long) {
            val db = CloudUploadDb.getInstance(context)
            db.markStatus(jobId, UploadStatus.CANCELLED, "Cancelled by user")
            notifyChanged()
            val intent = Intent(context, CloudUploadService::class.java).apply {
                action = ACTION_CANCEL_JOB
                putExtra(EXTRA_JOB_ID, jobId)
            }
            runCatching { context.startService(intent) }
        }

        fun computeSha256(file: File, isCancelled: () -> Boolean = { false }): String? {
            return try {
                val md = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(64 * 1024)
                FileInputStream(file).use { input ->
                    while (true) {
                        if (isCancelled()) return null
                        val n = input.read(buf)
                        if (n <= 0) break
                        md.update(buf, 0, n)
                    }
                }
                md.digest().joinToString("") { "%02x".format(it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotif("Cloud upload queue active", 0, true), fgsType)

        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                pauseRequested.set(true)
                workerJob?.cancel()
                stopSelfClean()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_JOB, ACTION_CANCEL_JOB -> {
                val targetId = intent.getLongExtra(EXTRA_JOB_ID, -1L)
                if (targetId == currentJobId) {
                    pauseRequested.set(true)
                }
                return START_NOT_STICKY
            }
        }

        pauseRequested.set(false)
        if (isLoopRunning.compareAndSet(false, true)) {
            acquireWakeLock()
            workerJob = serviceScope.launch {
                try {
                    processQueueLoop()
                } finally {
                    isLoopRunning.set(false)
                    releaseWakeLock()
                    notifyChanged()
                    stopSelfClean()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun processQueueLoop() {
        val db = CloudUploadDb.getInstance(applicationContext)
        val provider = GoogleDriveProvider

        while (!pauseRequested.get()) {
            val job = db.getNextEligibleJob() ?: break
            currentJobId = job.id

            if (CloudPreferences.isWifiOnly(applicationContext) && !isOnWifi()) {
                val msg = "Waiting for Wi-Fi (Wi-Fi-only upload is enabled)"
                db.markStatus(job.id, UploadStatus.PAUSED, msg)
                CloudPreferences.setLastError(applicationContext, msg)
                updateNotif(msg, 0, false)
                notifyChanged()
                break
            }

            val localFile = File(job.localPath)
            if (!localFile.exists() || localFile.length() <= 0L) {
                val msg = "Local file missing or empty"
                db.markStatus(job.id, UploadStatus.FAILED, msg)
                CloudPreferences.setLastError(applicationContext, msg)
                notifyChanged()
                continue
            }

            val tokenRes = CloudTokenStore.getValidAccessToken(applicationContext, provider)
            val accessToken = when (tokenRes) {
                is CloudResult.Ok -> tokenRes.value
                is CloudResult.Err -> {
                    handleJobError(db, job, tokenRes)
                    break
                }
            }

            // Quota pre-check
            when (val q = provider.quota(accessToken)) {
                is CloudResult.Ok -> {
                    CloudPreferences.saveQuota(applicationContext, q.value)
                    if (q.value.limitBytes > 0L && q.value.remainingBytes < localFile.length()) {
                        val msg = "Google Drive storage full (need ${formatMb(localFile.length())}, have ${formatMb(q.value.remainingBytes)})"
                        db.markStatus(job.id, UploadStatus.FAILED, msg)
                        CloudPreferences.setLastError(applicationContext, msg)
                        showDoneNotif("Cloud upload failed", "${job.title}: $msg")
                        notifyChanged()
                        continue
                    }
                }
                is CloudResult.Err -> {
                    if (q.isUnauthorized) {
                        handleJobError(db, job, q)
                        break
                    }
                }
            }

            // Ensure DVR folder exists
            val folderId = CloudPreferences.getDvrFolderId(applicationContext) ?: when (
                val f = provider.ensureFolder(accessToken, GoogleDriveProvider.FOLDER_DVR)
            ) {
                is CloudResult.Ok -> {
                    CloudPreferences.setDvrFolderId(applicationContext, f.value)
                    f.value
                }
                is CloudResult.Err -> {
                    handleJobError(db, job, f)
                    continue
                }
            }

            // Compute SHA-256 once if missing
            val sha256 = job.sha256 ?: computeSha256(localFile) { isJobStopped(db, job.id) }
            if (isJobStopped(db, job.id)) continue

            // Reuse persisted resumable session URI or create a new one
            var sessionUri = job.sessionUri
            var startOffset = job.uploadedBytes
            if (sessionUri.isNullOrBlank()) {
                val mime = if (localFile.extension.equals("mp4", true)) "video/mp4" else "video/mp2t"
                when (val s = provider.createResumableSession(accessToken, folderId, localFile.name, mime, localFile.length())) {
                    is CloudResult.Ok -> {
                        sessionUri = s.value
                        startOffset = 0L
                        db.updateProgress(job.id, 0L, sessionUri, sha256)
                    }
                    is CloudResult.Err -> {
                        handleJobError(db, job, s)
                        continue
                    }
                }
            }

            val capBytesPerSec = CloudPreferences.getBandwidthCapKbps(applicationContext).toLong() * 1024L
            updateNotif("Uploading: ${job.title}", pct(startOffset, localFile.length()), false)
            notifyChanged()

            val uploadRes = provider.uploadResumable(
                accessToken = accessToken,
                sessionUri = sessionUri,
                file = localFile,
                startOffset = startOffset,
                chunkSizeBytes = GoogleDriveProvider.CHUNK_SIZE_8_MIB,
                maxBytesPerSec = capBytesPerSec,
                isCancelled = { pauseRequested.get() || isJobStopped(db, job.id) },
                onProgress = { uploaded, uri ->
                    db.updateProgress(job.id, uploaded, uri, sha256)
                    updateNotif("Uploading (${pct(uploaded, localFile.length())}%): ${job.title}", pct(uploaded, localFile.length()), false)
                    notifyChanged()
                }
            )

            when (uploadRes) {
                is CloudResult.Ok -> {
                    val remote = uploadRes.value
                    val sidecarResult = updateAndUploadSidecar(accessToken, folderId, job, remote, sha256)
                    val verified = remote.sizeBytes == localFile.length() &&
                        (remote.sha256Checksum.isNullOrBlank() || sha256.isNullOrBlank() || remote.sha256Checksum.equals(sha256, true))

                    db.markCompleted(job.id, localFile.length(), remote.id, sidecarResult)
                    CloudPreferences.setLastError(applicationContext, null)

                    // Update cached cloud recordings index
                    val recObj = readSidecar(job.sidecarPath)
                    db.upsertCloudRecording(
                        CloudRecordingEntry(
                            providerId = provider.providerId,
                            remoteFileId = remote.id,
                            recordingId = job.recordingId,
                            title = job.title,
                            sizeBytes = localFile.length(),
                            durationMs = recObj?.durationMs ?: 0L,
                            timestampMs = recObj?.timestamp ?: job.createdAtMs,
                            isLive = recObj?.isLive ?: false,
                            mediaType = recObj?.mediaType,
                            channelName = recObj?.channelName,
                            quality = recObj?.quality,
                            sha256 = sha256,
                            sidecarFileId = sidecarResult
                        )
                    )

                    if (verified && CloudPreferences.isDeleteLocalAfterVerifiedUpload(applicationContext)) {
                        runCatching { localFile.delete() }
                    }
                    DvrScheduler.notifyDataChanged()
                    showDoneNotif("Cloud upload complete", job.title)
                    notifyChanged()
                }
                is CloudResult.Err -> {
                    if (uploadRes.code == 404 || uploadRes.code == 410) {
                        // Session expired: reset URI and retry cleanly
                        db.resetSessionUri(job.id)
                    }
                    if (!pauseRequested.get() && !isJobStopped(db, job.id)) {
                        handleJobError(db, job, uploadRes)
                    }
                }
            }
            currentJobId = -1L
        }
    }

    private fun updateAndUploadSidecar(
        accessToken: String,
        folderId: String,
        job: CloudUploadJob,
        remote: CloudFile,
        sha256: String?
    ): String? {
        val sidecarFile = job.sidecarPath?.let { File(it) } ?: return null
        return try {
            val existing = readSidecar(job.sidecarPath)
            val updated = existing?.copy(
                sizeBytes = remote.sizeBytes.takeIf { it > 0L } ?: File(job.localPath).length(),
                sha256 = sha256 ?: remote.sha256Checksum ?: existing.sha256,
                providerFileId = remote.id,
                cloudStatus = "UPLOADED"
            )
            val json = if (updated != null) {
                val j = gson.toJson(updated)
                AtomicFileHelper.writeTextAtomic(sidecarFile, j)
                j
            } else if (sidecarFile.exists()) {
                sidecarFile.readText()
            } else {
                return null
            }
            val uploadName = sidecarFile.name
            when (val r = GoogleDriveProvider.uploadJsonSmall(accessToken, folderId, uploadName, json)) {
                is CloudResult.Ok -> r.value.id
                is CloudResult.Err -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readSidecar(path: String?): DvrRecording? {
        if (path.isNullOrBlank()) return null
        val f = File(path)
        if (!f.exists()) return null
        return runCatching { gson.fromJson(f.readText(), DvrRecording::class.java) }.getOrNull()
    }

    private fun handleJobError(db: CloudUploadDb, job: CloudUploadJob, err: CloudResult.Err) {
        CloudPreferences.setLastError(applicationContext, err.message)
        if (err.isQuotaExceeded || err.isUnauthorized || !err.retryable || job.retryCount >= MAX_RETRIES) {
            db.markStatus(job.id, UploadStatus.FAILED, err.message)
            showDoneNotif("Cloud upload failed", "${job.title}: ${err.message}")
        } else {
            val nextRetryCount = job.retryCount + 1
            val backoffSec = (1L shl nextRetryCount.coerceAtMost(6)) * 15L // 30s..960s
            db.markRetry(job.id, nextRetryCount, System.currentTimeMillis() + backoffSec * 1000L, err.message)
        }
        notifyChanged()
    }

    private fun isJobStopped(db: CloudUploadDb, jobId: Long): Boolean {
        val st = db.getJobById(jobId)?.status ?: return true
        return st == UploadStatus.PAUSED || st == UploadStatus.CANCELLED || st == UploadStatus.FAILED
    }

    private fun isOnWifi(): Boolean {
        val cm = getSystemService(CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } else {
            @Suppress("DEPRECATION")
            val info = cm.activeNetworkInfo ?: return false
            @Suppress("DEPRECATION")
            info.isConnected && (info.type == ConnectivityManager.TYPE_WIFI || info.type == ConnectivityManager.TYPE_ETHERNET)
        }
    }

    private fun pct(done: Long, total: Long): Int =
        if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0

    private fun formatMb(bytes: Long): String = "${bytes / (1024L * 1024L)} MB"

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Cloud Uploads", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows progress for Google Drive DVR uploads"
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotif(text: String, progress: Int, indeterminate: Boolean): Notification {
        val pausePi = PendingIntent.getService(
            this,
            3002,
            Intent(this, CloudUploadService::class.java).setAction(ACTION_PAUSE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("DaoTV Cloud")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_upload)
            .setOngoing(true)
            .setProgress(100, progress, indeterminate)
            .addAction(android.R.drawable.ic_media_pause, "Pause", pausePi)
            .build()
    }

    private fun updateNotif(text: String, progress: Int, indeterminate: Boolean) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotif(text, progress, indeterminate))
    }

    private fun showDoneNotif(title: String, content: String) {
        if (!com.frank.cleantvplayer.util.ReminderNotificationManager.areNotificationsEnabled(this)) return
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(title)
            .setContentText(content)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID + 10, notif)
    }

    private fun acquireWakeLock() {
        runCatching {
            val pm = getSystemService(POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DaoTV:CloudUploadWakeLock")?.apply {
                setReferenceCounted(false)
                acquire(2L * 60L * 60L * 1000L)
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun stopSelfClean() {
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        pauseRequested.set(true)
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
