package com.frank.cleantvplayer.cloud

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.frank.cleantvplayer.data.DvrRecording
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Foreground Service (dataSync) for user-initiated / active cloud uploads and notifications.
 * Delegates queue draining to the shared process-wide CloudUploadQueueRunner so it never
 * races with CloudUploadResumeWorker.
 */
class CloudUploadService : Service() {
    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var workerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var lastStartId: Int = 0

    companion object {
        const val ACTION_PROCESS_QUEUE = "com.frank.cleantvplayer.cloud.PROCESS_QUEUE"
        const val ACTION_PAUSE_ALL = "com.frank.cleantvplayer.cloud.PAUSE_ALL"
        const val ACTION_PAUSE_JOB = "com.frank.cleantvplayer.cloud.PAUSE_JOB"
        const val ACTION_RESUME_JOB = "com.frank.cleantvplayer.cloud.RESUME_JOB"
        const val ACTION_CANCEL_JOB = "com.frank.cleantvplayer.cloud.CANCEL_JOB"
        const val EXTRA_JOB_ID = "extra_job_id"

        private const val CHANNEL_ID = "cloud_upload_channel"
        private const val NOTIF_ID = 3001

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
            // Cloud DVR disabled in v1.55.0: ensure lingering WorkManager jobs are cancelled
            runCatching {
                val wm = androidx.work.WorkManager.getInstance(context.applicationContext)
                wm.cancelUniqueWork(CloudUploadResumeWorker.UNIQUE_WORK_NAME)
                wm.cancelUniqueWork("daotv_cloud_auto_backup")
            }
        }

        fun enqueueRecording(context: Context, recording: DvrRecording, metaFile: File?) {
            // Cloud DVR disabled in v1.55.0: no-op (local DVR remains intact)
        }

        fun pauseJob(context: Context, jobId: Long) {
            val db = CloudUploadDb.getInstance(context)
            db.markStatus(jobId, UploadStatus.PAUSED, "Paused by user")
            CloudUploadQueueRunner.requestStopCurrent(jobId)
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
            CloudUploadQueueRunner.requestStopCurrent(jobId)
            notifyChanged()
            val intent = Intent(context, CloudUploadService::class.java).apply {
                action = ACTION_CANCEL_JOB
                putExtra(EXTRA_JOB_ID, jobId)
            }
            runCatching { context.startService(intent) }
        }

        fun computeSha256(file: File, isCancelled: () -> Boolean = { false }): String? =
            CloudUploadQueueRunner.computeSha256(file, isCancelled)
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else 0
        ServiceCompat.startForeground(this, NOTIF_ID, buildNotif("Cloud upload queue active", 0, true), fgsType)

        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                CloudUploadQueueRunner.requestStopCurrent(null)
                workerJob?.cancel()
                stopSelfClean()
                return START_NOT_STICKY
            }
            ACTION_PAUSE_JOB, ACTION_CANCEL_JOB -> {
                val targetId = intent.getLongExtra(EXTRA_JOB_ID, -1L)
                CloudUploadQueueRunner.requestStopCurrent(targetId)
                return START_NOT_STICKY
            }
        }

        CloudUploadQueueRunner.clearPauseSignal()
        if (!CloudUploadQueueRunner.isBusy()) {
            acquireWakeLock()
            workerJob = serviceScope.launch {
                try {
                    CloudUploadQueueRunner.runQueue(
                        context = applicationContext,
                        onProgressNotif = { text, prog, ind -> updateNotif(text, prog, ind) },
                        onDoneNotif = { title, content -> showDoneNotif(title, content) }
                    )
                } finally {
                    scheduleRemainingQueueIfNeeded()
                    stopSelfClean()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        val interruptedId = CloudUploadQueueRunner.currentJobId
        CloudUploadQueueRunner.requestStopCurrent(null)
        workerJob?.cancel()
        val db = CloudUploadDb.getInstance(applicationContext)
        // CAS guard: only transition UPLOADING -> QUEUED so PAUSED/CANCELLED jobs are never resurrected
        if (interruptedId > 0L) {
            db.markStatusIfCurrent(interruptedId, UploadStatus.UPLOADING, UploadStatus.QUEUED)
        }
        db.resetStaleUploadingToQueued()
        releaseWakeLock()
        CloudUploadResumeWorker.scheduleAfterExit(applicationContext, 30_000L)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(if (startId > 0) startId else lastStartId)
    }

    private fun scheduleRemainingQueueIfNeeded() {
        val db = CloudUploadDb.getInstance(applicationContext)
        if (!CloudTokenStore.isSignedIn(applicationContext, GoogleDriveProvider.providerId)) return
        val earliest = db.getEarliestNextRetryMs() ?: return
        val delayMs = (earliest - System.currentTimeMillis()).coerceAtLeast(0L)
        CloudUploadResumeWorker.scheduleAfterExit(applicationContext, delayMs)
    }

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
        CloudUploadQueueRunner.requestStopCurrent(null)
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
