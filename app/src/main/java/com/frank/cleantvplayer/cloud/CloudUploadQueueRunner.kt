package com.frank.cleantvplayer.cloud

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.dvr.DvrScheduler
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import okhttp3.Call
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared process-wide single-runner upload queue processor.
 * Used directly by BOTH CloudUploadService (foreground/user-initiated) and
 * CloudUploadResumeWorker (background WorkManager on Android 12–15+) so the
 * queue is never drained concurrently and background workers never loop into
 * ForegroundServiceStartNotAllowedException.
 */
object CloudUploadQueueRunner {
    private const val MAX_RETRIES = 6
    private val gson = Gson()
    private val isRunning = AtomicBoolean(false)
    private val pauseRequested = AtomicBoolean(false)

    @Volatile var currentJobId: Long = -1L
        private set
    @Volatile var activeCall: Call? = null
        private set

    fun requestStopCurrent(jobId: Long? = null) {
        if (jobId == null) {
            pauseRequested.set(true)
            GoogleDriveProvider.abortAllCalls()
            abortActiveCall()
        } else if (jobId == currentJobId) {
            pauseRequested.set(true)
            GoogleDriveProvider.abortCallsForScope("job:$jobId")
            abortActiveCall()
        } else {
            GoogleDriveProvider.abortCallsForScope("job:$jobId")
        }
    }

    fun clearPauseSignal() {
        pauseRequested.set(false)
    }

    fun abortActiveCall() {
        val c = activeCall
        activeCall = null
        if (c != null) {
            runCatching { c.cancel() }
        }
    }

    fun isBusy(): Boolean = isRunning.get()

    /**
     * Drains all eligible QUEUED/UPLOADING jobs one at a time.
     * Returns true if this caller acquired the runner lock and executed; false if already running.
     */
    fun runQueue(
        context: Context,
        onProgressNotif: (text: String, progress: Int, indeterminate: Boolean) -> Unit = { _, _, _ -> },
        onDoneNotif: (title: String, content: String) -> Unit = { _, _ -> }
    ): Boolean {
        val appCtx = context.applicationContext
        if (!isRunning.compareAndSet(false, true)) return false
        pauseRequested.set(false)
        try {
            // Reset stale UPLOADING rows ONLY after acquiring the single-runner lock
            CloudUploadDb.getInstance(appCtx).resetStaleUploadingToQueued()
            processLoop(appCtx, onProgressNotif, onDoneNotif)
        } finally {
            currentJobId = -1L
            abortActiveCall()
            isRunning.set(false)
            CloudUploadService.notifyChanged()
        }
        return true
    }

    private fun processLoop(
        appCtx: Context,
        onProgressNotif: (String, Int, Boolean) -> Unit,
        onDoneNotif: (String, String) -> Unit
    ) {
        val db = CloudUploadDb.getInstance(appCtx)
        val provider = GoogleDriveProvider

        while (!pauseRequested.get()) {
            val job = db.getNextEligibleJob() ?: break
            val startEpoch = CloudPreferences.getAccountEpoch(appCtx)
            currentJobId = job.id
            GoogleDriveProvider.withCallScope("job:${job.id}") {
                processSingleJob(appCtx, db, provider, job, startEpoch, onProgressNotif, onDoneNotif)
            }
            currentJobId = -1L
        }
    }

    private fun epochChanged(appCtx: Context, startEpoch: Long): Boolean =
        CloudPreferences.getAccountEpoch(appCtx) != startEpoch

    private fun processSingleJob(
        appCtx: Context,
        db: CloudUploadDb,
        provider: GoogleDriveProvider,
        job: CloudUploadJob,
        startEpoch: Long,
        onProgressNotif: (String, Int, Boolean) -> Unit,
        onDoneNotif: (String, String) -> Unit
    ) {
            if (epochChanged(appCtx, startEpoch)) return

            if (CloudPreferences.isWifiOnly(appCtx) && !isOnWifi(appCtx)) {
                val msg = "Waiting for Wi-Fi (Wi-Fi-only upload is enabled)"
                db.markStatusIfCurrent(job.id, UploadStatus.UPLOADING, UploadStatus.QUEUED, msg)
                CloudPreferences.setLastError(appCtx, msg)
                onProgressNotif(msg, 0, false)
                CloudUploadService.notifyChanged()
                pauseRequested.set(true)
                return
            }

            val localFile = File(job.localPath)
            if (!localFile.exists() || localFile.length() <= 0L) {
                val msg = "Local file missing or empty"
                db.markStatus(job.id, UploadStatus.FAILED, msg)
                CloudPreferences.setLastError(appCtx, msg)
                CloudUploadService.notifyChanged()
                return
            }

            // Compute SHA-256 BEFORE fetching access token so long hashes on large .ts files
            // never cause token expiry before the first upload request.
            val sha256 = job.sha256 ?: computeSha256(localFile) {
                pauseRequested.get() || epochChanged(appCtx, startEpoch) || isJobStopped(db, job.id)
            }
            if (pauseRequested.get() || epochChanged(appCtx, startEpoch) || isJobStopped(db, job.id)) return
            if (sha256.isNullOrBlank()) {
                handleRetryableError(appCtx, db, job, startEpoch, "Local SHA-256 unavailable", onDoneNotif)
                return
            }

            // Quota pre-check (fail-closed on unknown/unparseable quota, universal 401 refresh-retry)
            val quotaRes = CloudAuthRetry.execute(appCtx, provider) { token -> provider.quota(token) }
            if (epochChanged(appCtx, startEpoch) || isJobStopped(db, job.id)) return
            when (quotaRes) {
                is CloudResult.Ok -> {
                    CloudPreferences.saveQuota(appCtx, quotaRes.value)
                    if (quotaRes.value.limitBytes > 0L && quotaRes.value.remainingBytes < localFile.length()) {
                        val msg = "Google Drive storage full (need ${formatMb(localFile.length())}, have ${formatMb(quotaRes.value.remainingBytes)})"
                        db.markStatus(job.id, UploadStatus.FAILED, msg)
                        CloudPreferences.setLastError(appCtx, msg)
                        onDoneNotif("Cloud upload failed", "${job.title}: $msg")
                        CloudUploadService.notifyChanged()
                        return
                    }
                }
                is CloudResult.Err -> {
                    handleJobError(appCtx, db, job, startEpoch, quotaRes, onDoneNotif)
                    if (quotaRes.isUnauthorized && !quotaRes.retryable) pauseRequested.set(true)
                    return
                }
            }

            // Ensure DVR folder exists (universal 401 retry)
            var folderId = CloudPreferences.getDvrFolderId(appCtx) ?: when (
                val f = CloudAuthRetry.execute(appCtx, provider) { token ->
                    provider.ensureFolder(token, GoogleDriveProvider.FOLDER_DVR)
                }
            ) {
                is CloudResult.Ok -> {
                    if (epochChanged(appCtx, startEpoch)) return
                    CloudPreferences.setDvrFolderId(appCtx, f.value)
                    f.value
                }
                is CloudResult.Err -> {
                    handleJobError(appCtx, db, job, startEpoch, f, onDoneNotif)
                    return
                }
            }

            // Reuse persisted resumable session URI (server-verified offset) or create a new one
            var sessionUri = job.sessionUri
            var startOffset = job.uploadedBytes
            var alreadyCompletedFile: CloudFile? = null

            if (!sessionUri.isNullOrBlank()) {
                val offsetRes = CloudAuthRetry.execute(appCtx, provider) { token ->
                    provider.queryResumableOffsetCancellable(token, sessionUri!!, localFile.length()) { call ->
                        activeCall = call
                    }
                }
                if (epochChanged(appCtx, startEpoch) || isJobStopped(db, job.id)) return
                when (offsetRes) {
                    is CloudResult.Ok -> when (val state = offsetRes.value) {
                        is ResumeOffsetResult.Completed -> alreadyCompletedFile = state.file
                        is ResumeOffsetResult.Incomplete -> {
                            startOffset = state.nextOffset.coerceIn(0L, localFile.length())
                            if (!db.updateProgress(job.id, startOffset, sessionUri, sha256)) {
                                if (!isJobStopped(db, job.id)) {
                                    db.markStatus(job.id, UploadStatus.FAILED, "Secure session encryption unavailable")
                                }
                                CloudUploadService.notifyChanged()
                                return
                            }
                        }
                        ResumeOffsetResult.Expired -> {
                            if (!db.resetSessionUri(job.id)) return
                            sessionUri = null
                            startOffset = 0L
                        }
                    }
                    is CloudResult.Err -> {
                        if (!pauseRequested.get() && !isJobStopped(db, job.id)) {
                            handleJobError(appCtx, db, job, startEpoch, offsetRes, onDoneNotif)
                        }
                        return
                    }
                }
            }

            // Create new resumable session (with single stale folder 404 self-heal)
            if (alreadyCompletedFile == null && sessionUri.isNullOrBlank()) {
                val mime = if (localFile.extension.equals("mp4", true)) "video/mp4" else "video/mp2t"
                var sessRes = CloudAuthRetry.execute(appCtx, provider) { token ->
                    provider.createResumableSession(token, folderId, localFile.name, mime, localFile.length())
                }
                if (epochChanged(appCtx, startEpoch) || isJobStopped(db, job.id)) return
                if (sessRes is CloudResult.Err && sessRes.code == 404) {
                    CloudPreferences.setDvrFolderId(appCtx, null)
                    val freshFolder = CloudAuthRetry.execute(appCtx, provider) { token ->
                        provider.ensureFolder(token, GoogleDriveProvider.FOLDER_DVR)
                    }
                    if (epochChanged(appCtx, startEpoch) || isJobStopped(db, job.id)) return
                    if (freshFolder is CloudResult.Ok) {
                        folderId = freshFolder.value
                        CloudPreferences.setDvrFolderId(appCtx, folderId)
                        sessRes = CloudAuthRetry.execute(appCtx, provider) { token ->
                            provider.createResumableSession(token, folderId, localFile.name, mime, localFile.length())
                        }
                    } else if (freshFolder is CloudResult.Err) {
                        handleJobError(appCtx, db, job, startEpoch, freshFolder, onDoneNotif)
                        return
                    }
                }
                when (sessRes) {
                    is CloudResult.Ok -> {
                        sessionUri = sessRes.value
                        startOffset = 0L
                        if (!db.updateProgress(job.id, 0L, sessionUri, sha256)) {
                            if (!isJobStopped(db, job.id)) {
                                db.markStatus(job.id, UploadStatus.FAILED, "Secure session encryption unavailable")
                            }
                            CloudUploadService.notifyChanged()
                            return
                        }
                    }
                    is CloudResult.Err -> {
                        handleJobError(appCtx, db, job, startEpoch, sessRes, onDoneNotif)
                        return
                    }
                }
            }

            val uploadRes: CloudResult<CloudFile> = if (alreadyCompletedFile != null) {
                CloudResult.Ok(alreadyCompletedFile)
            } else {
                val activeUri = sessionUri ?: return
                val capBytesPerSec = CloudPreferences.getBandwidthCapKbps(appCtx).toLong() * 1024L
                onProgressNotif("Uploading: ${job.title}", pct(startOffset, localFile.length()), false)
                CloudUploadService.notifyChanged()

                CloudAuthRetry.execute(appCtx, provider) { token ->
                    provider.uploadResumableCancellable(
                        accessToken = token,
                        sessionUri = activeUri,
                        file = localFile,
                        startOffset = startOffset,
                        chunkSizeBytes = GoogleDriveProvider.CHUNK_SIZE_8_MIB,
                        maxBytesPerSec = capBytesPerSec,
                        isCancelled = { pauseRequested.get() || epochChanged(appCtx, startEpoch) || isJobStopped(db, job.id) },
                        onCallCreated = { call -> activeCall = call },
                        onProgress = { uploaded, uri ->
                            startOffset = uploaded
                            if (!pauseRequested.get() && !epochChanged(appCtx, startEpoch) && !isJobStopped(db, job.id)) {
                                if (!db.updateProgress(job.id, uploaded, uri, sha256)) {
                                    pauseRequested.set(true)
                                    abortActiveCall()
                                } else {
                                    onProgressNotif(
                                        "Uploading (${pct(uploaded, localFile.length())}%): ${job.title}",
                                        pct(uploaded, localFile.length()),
                                        false
                                    )
                                    CloudUploadService.notifyChanged()
                                }
                            }
                        }
                    )
                }
            }

            if (pauseRequested.get() || epochChanged(appCtx, startEpoch) || isJobStopped(db, job.id)) return

            when (uploadRes) {
                is CloudResult.Ok -> {
                    val remote = uploadRes.value
                    val localSize = localFile.length()
                    val remoteSha = remote.sha256Checksum?.trim().orEmpty()
                    val sizeMatches = remote.sizeBytes == localSize
                    val shaMatches = remoteSha.isNotEmpty() && remoteSha.equals(sha256, ignoreCase = true)

                    if (!sizeMatches || !shaMatches) {
                        val reason = when {
                            !sizeMatches -> "Integrity mismatch: remote size ${remote.sizeBytes} != local $localSize"
                            remoteSha.isEmpty() -> "Integrity check failed: Drive did not return sha256Checksum"
                            else -> "Integrity mismatch: Drive sha256Checksum differs from local file"
                        }
                        // Await DELETE of corrupt remote recording before clearing session_uri & retrying
                        val delRes = CloudAuthRetry.execute(appCtx, provider) { token -> provider.delete(token, remote.id) }
                        if (epochChanged(appCtx, startEpoch)) return
                        if (delRes is CloudResult.Ok) {
                            handleIntegrityRetry(appCtx, db, job, startEpoch, reason, onDoneNotif)
                        } else {
                            handleJobError(appCtx, db, job, startEpoch, CloudResult.Err(0, "$reason (cleanup pending)", retryable = true), onDoneNotif)
                        }
                        return
                    }

                    // Sidecar upload: universal 401 retry; treat failure as retryable
                    val sidecarFile = job.sidecarPath?.let { File(it) }
                    val sidecarRequired = sidecarFile != null && sidecarFile.exists()
                    val sidecarUpload = if (sidecarRequired) {
                        updateAndUploadSidecar(appCtx, provider, folderId, job, remote, sha256)
                    } else null

                    if (epochChanged(appCtx, startEpoch) || isJobStopped(db, job.id)) return

                    if (sidecarRequired && sidecarUpload is CloudResult.Err) {
                        handleJobError(appCtx, db, job, startEpoch, sidecarUpload, onDoneNotif)
                        return
                    }
                    val sidecarId = (sidecarUpload as? CloudResult.Ok)?.value

                    // CAS guard: abort ALL downstream side effects if Pause/Cancel/Sign-out won the race
                    if (epochChanged(appCtx, startEpoch)) return
                    if (!db.markCompleted(job.id, localSize, remote.id, sidecarId)) return
                    CloudPreferences.setLastError(appCtx, null)

                    val recObj = readSidecar(job.sidecarPath)
                    if (epochChanged(appCtx, startEpoch)) return
                    db.upsertCloudRecording(
                        CloudRecordingEntry(
                            providerId = provider.providerId,
                            remoteFileId = remote.id,
                            recordingId = job.recordingId,
                            title = job.title,
                            sizeBytes = localSize,
                            durationMs = recObj?.durationMs ?: 0L,
                            timestampMs = recObj?.timestamp ?: job.createdAtMs,
                            isLive = recObj?.isLive ?: false,
                            mediaType = recObj?.mediaType,
                            channelName = recObj?.channelName,
                            quality = recObj?.quality,
                            sha256 = sha256,
                            sidecarFileId = sidecarId
                        )
                    )

                    if (!epochChanged(appCtx, startEpoch) && CloudPreferences.isDeleteLocalAfterVerifiedUpload(appCtx)) {
                        runCatching { localFile.delete() }
                    }
                    DvrScheduler.notifyDataChanged()
                    onDoneNotif("Cloud upload complete", job.title)
                    CloudUploadService.notifyChanged()
                }
                is CloudResult.Err -> {
                    if (uploadRes.code == 404 || uploadRes.code == 410) {
                        if (!db.resetSessionUri(job.id)) return
                    }
                    if (!pauseRequested.get() && !epochChanged(appCtx, startEpoch) && !isJobStopped(db, job.id)) {
                        handleJobError(appCtx, db, job, startEpoch, uploadRes, onDoneNotif)
                    }
                }
            }
    }

    private fun updateAndUploadSidecar(
        appCtx: Context,
        provider: CloudProvider,
        folderId: String,
        job: CloudUploadJob,
        remote: CloudFile,
        sha256: String
    ): CloudResult<String> {
        val sidecarFile = job.sidecarPath?.let { File(it) }
            ?: return CloudResult.Err(400, "Sidecar path missing", retryable = false)
        return try {
            val existing = readSidecar(job.sidecarPath)
            val updated = existing?.copy(
                sizeBytes = remote.sizeBytes.takeIf { it > 0L } ?: File(job.localPath).length(),
                sha256 = sha256,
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
                return CloudResult.Err(404, "Sidecar file missing", retryable = false)
            }
            when (val r = CloudAuthRetry.execute(appCtx, provider) { token ->
                GoogleDriveProvider.uploadJsonSmall(token, folderId, sidecarFile.name, json)
            }) {
                is CloudResult.Ok -> CloudResult.Ok(r.value.id)
                is CloudResult.Err -> r.copy(retryable = !r.isQuotaExceeded)
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Sidecar upload failed", retryable = true)
        }
    }

    private fun handleIntegrityRetry(
        appCtx: Context,
        db: CloudUploadDb,
        job: CloudUploadJob,
        startEpoch: Long,
        reason: String,
        onDoneNotif: (String, String) -> Unit
    ) {
        if (epochChanged(appCtx, startEpoch)) return
        CloudPreferences.setLastError(appCtx, reason)
        if (job.retryCount >= MAX_RETRIES) {
            if (db.markStatus(job.id, UploadStatus.FAILED, reason)) {
                onDoneNotif("Cloud upload verification failed", "${job.title}: $reason")
            }
        } else {
            val nextRetryCount = job.retryCount + 1
            val backoffSec = (1L shl nextRetryCount.coerceAtMost(6)) * 15L
            db.resetForIntegrityRetry(job.id, nextRetryCount, System.currentTimeMillis() + backoffSec * 1000L, reason)
        }
        CloudUploadService.notifyChanged()
    }

    private fun handleRetryableError(
        appCtx: Context,
        db: CloudUploadDb,
        job: CloudUploadJob,
        startEpoch: Long,
        reason: String,
        onDoneNotif: (String, String) -> Unit
    ) {
        handleJobError(appCtx, db, job, startEpoch, CloudResult.Err(0, reason, retryable = true), onDoneNotif)
    }

    private fun handleJobError(
        appCtx: Context,
        db: CloudUploadDb,
        job: CloudUploadJob,
        startEpoch: Long,
        err: CloudResult.Err,
        onDoneNotif: (String, String) -> Unit
    ) {
        if (epochChanged(appCtx, startEpoch)) return
        CloudPreferences.setLastError(appCtx, err.message)
        // Treat second 401 (retryable=true) as QUEUED with bounded backoff rather than terminal FAILED
        if (err.isQuotaExceeded || (err.isUnauthorized && !err.retryable) || !err.retryable || job.retryCount >= MAX_RETRIES) {
            if (db.markStatus(job.id, UploadStatus.FAILED, err.message)) {
                onDoneNotif("Cloud upload failed", "${job.title}: ${err.message}")
            }
        } else {
            val nextRetryCount = job.retryCount + 1
            val backoffSec = (1L shl nextRetryCount.coerceAtMost(6)) * 15L
            db.markRetry(job.id, nextRetryCount, System.currentTimeMillis() + backoffSec * 1000L, err.message)
        }
        CloudUploadService.notifyChanged()
    }

    private fun readSidecar(path: String?): DvrRecording? {
        if (path.isNullOrBlank()) return null
        val f = File(path)
        if (!f.exists()) return null
        return runCatching { gson.fromJson(f.readText(), DvrRecording::class.java) }.getOrNull()
    }

    private fun isJobStopped(db: CloudUploadDb, jobId: Long): Boolean {
        val st = db.getJobById(jobId)?.status ?: return true
        return st == UploadStatus.PAUSED || st == UploadStatus.CANCELLED || st == UploadStatus.FAILED
    }

    fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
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

    private fun pct(done: Long, total: Long): Int =
        if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0

    private fun formatMb(bytes: Long): String = "${bytes / (1024L * 1024L)} MB"
}
