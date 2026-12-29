package com.frank.cleantvplayer.cloud

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.frank.cleantvplayer.dvr.DvrUiDialogs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object CloudUiDialogs {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun formatQuotaSummary(quota: CloudQuota?): String {
        if (quota == null) return "Quota: Not checked yet"
        if (quota.limitBytes <= 0L) return "Used: ${DvrUiDialogs.formatBytes(quota.usageBytes)} (Unlimited)"
        val rem = DvrUiDialogs.formatBytes(quota.remainingBytes)
        val total = DvrUiDialogs.formatBytes(quota.limitBytes)
        val hd = quota.estimatedHdHoursRange()
        val hdText = if (hd != null) {
            String.format(Locale.US, " • ~%.1f–%.1f HD hrs left", hd.first, hd.second)
        } else ""
        return "Free: $rem / $total$hdText"
    }

    fun showGoogleDriveSignInDialog(activity: Activity, onChanged: () -> Unit) {
        if (!GoogleDriveProvider.isConfigured()) {
            AlertDialog.Builder(activity)
                .setTitle("Google Drive Not Configured")
                .setMessage(
                    "Add GOOGLE_DRIVE_CLIENT_ID and GOOGLE_DRIVE_CLIENT_SECRET to CleanTVPlayer/local.properties and rebuild the APK."
                )
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val cancelled = AtomicBoolean(false)
        val statusTv = TextView(activity).apply {
            text = "Requesting sign-in code from Google..."
            textSize = 14f
            setPadding(24, 16, 24, 16)
        }
        val codeTv = TextView(activity).apply {
            text = "----"
            textSize = 28f
            gravity = Gravity.CENTER
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#D4AF37"))
            setPadding(24, 12, 24, 12)
        }
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            addView(statusTv)
            addView(codeTv)
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Sign in to Google Drive")
            .setView(body)
            .setNegativeButton("Cancel") { _, _ -> cancelled.set(true) }
            .setOnDismissListener { cancelled.set(true) }
            .show()

        io.execute {
            val start = GoogleDriveProvider.authStart()
            if (start is CloudResult.Err) {
                main.post {
                    if (!cancelled.get() && !activity.isFinishing) {
                        statusTv.text = "Error: ${start.message}"
                        codeTv.text = "—"
                    }
                }
                return@execute
            }
            val session = (start as CloudResult.Ok).value
            main.post {
                if (!cancelled.get() && !activity.isFinishing) {
                    statusTv.text = "On your phone or PC, open:\n${session.verificationUrl}\n\nEnter this code (scope: drive.file only):"
                    codeTv.text = session.userCode
                }
            }

            var intervalMs = session.intervalSec * 1000L
            val deadlineMs = System.currentTimeMillis() + session.expiresInSec * 1000L
            while (!cancelled.get() && System.currentTimeMillis() < deadlineMs) {
                try {
                    Thread.sleep(intervalMs)
                } catch (_: InterruptedException) {
                    break
                }
                if (cancelled.get()) break
                when (val poll = GoogleDriveProvider.authPoll(session.deviceCode)) {
                    is CloudResult.Ok -> when (val res = poll.value) {
                        is AuthPollResult.Authorized -> {
                            CloudTokenStore.saveTokens(activity, GoogleDriveProvider.providerId, res.tokens, "Google Drive connected")
                            CloudPreferences.setLastError(activity, null)
                            when (val q = GoogleDriveProvider.quota(res.tokens.accessToken)) {
                                is CloudResult.Ok -> CloudPreferences.saveQuota(activity, q.value)
                                is CloudResult.Err -> Unit
                            }
                            CloudBackupWorker.schedule(activity)
                            main.post {
                                if (!activity.isFinishing) {
                                    dialog.dismiss()
                                    if (!CloudPreferences.isAutoUploadEnabled(activity)) {
                                        AlertDialog.Builder(activity)
                                            .setTitle("Google Drive Connected")
                                            .setMessage("Enable automatic upload of new DVR recordings to Google Drive?\n\nYou can change this anytime in Cloud DVR Settings.")
                                            .setPositiveButton("Enable Auto-Upload") { _, _ ->
                                                CloudPreferences.setAutoUploadEnabled(activity, true)
                                                onChanged()
                                            }
                                            .setNegativeButton("Keep OFF") { _, _ ->
                                                onChanged()
                                            }
                                            .show()
                                    } else {
                                        Toast.makeText(activity, "Google Drive connected", Toast.LENGTH_SHORT).show()
                                        onChanged()
                                    }
                                }
                            }
                            return@execute
                        }
                        AuthPollResult.Pending -> Unit
                        AuthPollResult.SlowDown -> intervalMs += 5000L
                        is AuthPollResult.Denied -> {
                            main.post {
                                if (!cancelled.get() && !activity.isFinishing) {
                                    statusTv.text = res.reason
                                    codeTv.text = "—"
                                }
                            }
                            return@execute
                        }
                    }
                    is CloudResult.Err -> {
                        if (!poll.retryable) {
                            main.post {
                                if (!cancelled.get() && !activity.isFinishing) {
                                    statusTv.text = "Error: ${poll.message}"
                                    codeTv.text = "—"
                                }
                            }
                            return@execute
                        }
                    }
                }
            }
        }
    }

    fun showRestoreFromDriveDialog(activity: Activity, onRestored: () -> Unit) {
        Toast.makeText(activity, "Loading Drive backups...", Toast.LENGTH_SHORT).show()
        io.execute {
            val res = CloudBackupWorker.listBackups(activity)
            main.post {
                if (activity.isFinishing) return@post
                when (res) {
                    is CloudResult.Err -> AlertDialog.Builder(activity)
                        .setTitle("Restore Failed")
                        .setMessage(res.message)
                        .setPositiveButton("OK", null)
                        .show()
                    is CloudResult.Ok -> {
                        val files = res.value
                        if (files.isEmpty()) {
                            AlertDialog.Builder(activity)
                                .setTitle("No Cloud Backups")
                                .setMessage("No DaoTV backup files found in Google Drive / DaoTV Backups.")
                                .setPositiveButton("OK", null)
                                .show()
                            return@post
                        }
                        val fmt = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault())
                        val labels = files.map { f ->
                            val ts = if (f.modifiedTimeMs > 0L) fmt.format(Date(f.modifiedTimeMs)) else f.name
                            "$ts (${DvrUiDialogs.formatBytes(f.sizeBytes)})"
                        }.toTypedArray()
                        AlertDialog.Builder(activity)
                            .setTitle("Choose Backup to Preview")
                            .setItems(labels) { _, idx ->
                                loadAndConfirmRestore(activity, files[idx], onRestored)
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
        }
    }

    private fun loadAndConfirmRestore(activity: Activity, file: CloudFile, onRestored: () -> Unit) {
        io.execute {
            val previewRes = CloudBackupWorker.loadBackupPreview(activity, file)
            main.post {
                if (activity.isFinishing) return@post
                when (previewRes) {
                    is CloudResult.Err -> AlertDialog.Builder(activity)
                        .setTitle("Backup Preview Failed")
                        .setMessage(previewRes.message)
                        .setPositiveButton("OK", null)
                        .show()
                    is CloudResult.Ok -> {
                        val p = previewRes.value
                        val fmt = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault())
                        val ts = if (p.exportTimestampMs > 0L) fmt.format(Date(p.exportTimestampMs)) else file.name
                        val msg = buildString {
                            append("Backup: ").append(ts).append("\n\n")
                            append("• Favorites: ").append(p.favoritesCount).append("\n")
                            append("• Continue Watching: ").append(p.continueWatchingCount).append("\n")
                            append("• Watch Later: ").append(p.watchLaterCount).append("\n")
                            append("• Reminders: ").append(p.remindersCount).append("\n")
                            append("• DVR Series Rules: ").append(p.dvrRulesCount).append("\n\n")
                            append("Apply this backup now?")
                        }
                        AlertDialog.Builder(activity)
                            .setTitle("Restore Preview")
                            .setMessage(msg)
                            .setPositiveButton("Restore") { _, _ ->
                                val ok = CloudBackupWorker.applyBackup(activity, p)
                                Toast.makeText(
                                    activity,
                                    if (ok) "Backup restored from Google Drive" else "Backup restore failed (rolled back)",
                                    Toast.LENGTH_LONG
                                ).show()
                                if (ok) onRestored()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                }
            }
        }
    }

    /**
     * Deletes a Drive file (and optional sidecar file) with a SINGLE 401 forced refresh-retry.
     * Returns CloudResult.Ok(Unit) only after Drive confirms deletion or 404 (already gone).
     */
    fun deleteFromDrive(
        context: android.content.Context,
        remoteFileId: String,
        sidecarFileId: String?
    ): CloudResult<Unit> {
        val provider = GoogleDriveProvider
        var token = when (val t = CloudTokenStore.getValidAccessToken(context, provider, forceRefresh = false)) {
            is CloudResult.Ok -> t.value
            is CloudResult.Err -> return t
        }
        var mainRes = provider.delete(token, remoteFileId)
        if (mainRes is CloudResult.Err && mainRes.isUnauthorized) {
            token = when (val t = CloudTokenStore.getValidAccessToken(context, provider, forceRefresh = true)) {
                is CloudResult.Ok -> t.value
                is CloudResult.Err -> return t
            }
            mainRes = provider.delete(token, remoteFileId)
        }
        if (mainRes is CloudResult.Err) return mainRes

        if (!sidecarFileId.isNullOrBlank()) {
            var sideRes = provider.delete(token, sidecarFileId)
            if (sideRes is CloudResult.Err && sideRes.isUnauthorized) {
                when (val t = CloudTokenStore.getValidAccessToken(context, provider, forceRefresh = true)) {
                    is CloudResult.Ok -> sideRes = provider.delete(t.value, sidecarFileId)
                    is CloudResult.Err -> Unit
                }
            }
            // Sidecar delete failure is non-fatal once main recording is confirmed deleted/404
        }
        return CloudResult.Ok(Unit)
    }

    /** Best-effort complete Google Drive sign-out: bump epoch, abort all calls, cancel queue, wipe tokens/prefs/records. */
    fun signOutGoogleDriveAsync(activity: Activity, onDone: () -> Unit) {
        val appCtx = activity.applicationContext
        val pid = GoogleDriveProvider.providerId
        // Bump account/sign-out generation epoch FIRST so any in-flight worker aborts all writes immediately
        CloudPreferences.incrementAccountEpoch(appCtx)
        CloudUploadQueueRunner.requestStopCurrent(null)
        GoogleDriveProvider.abortAllCalls()

        val stopIntent = android.content.Intent(appCtx, CloudUploadService::class.java).apply {
            action = CloudUploadService.ACTION_PAUSE_ALL
        }
        runCatching { appCtx.stopService(stopIntent) }
        CloudUploadResumeWorker.cancel(appCtx)

        val db = CloudUploadDb.getInstance(appCtx)
        db.cancelPendingForProvider(pid)
        db.deleteAllJobsForProvider(pid)
        db.deleteCloudRecordingsForProvider(pid)

        val existingTokens = CloudTokenStore.loadTokens(appCtx, pid)
        CloudTokenStore.clear(appCtx, pid)
        CloudPreferences.setAutoUploadEnabled(appCtx, false)
        CloudPreferences.setAutoBackupEnabled(appCtx, false)
        CloudPreferences.clearAccountState(appCtx)
        CloudBackupWorker.schedule(appCtx)

        io.execute {
            existingTokens?.refreshToken?.let { GoogleDriveProvider.revoke(it) }
            existingTokens?.accessToken?.let { GoogleDriveProvider.revoke(it) }
            main.post {
                if (!activity.isFinishing) onDone()
            }
        }
    }

    fun refreshQuotaAsync(activity: Activity, onDone: (CloudQuota?) -> Unit) {
        io.execute {
            val q = when (val r = CloudAuthRetry.execute(activity, GoogleDriveProvider) { token ->
                GoogleDriveProvider.quota(token)
            }) {
                is CloudResult.Ok -> {
                    CloudPreferences.saveQuota(activity, r.value)
                    r.value
                }
                is CloudResult.Err -> {
                    CloudPreferences.setLastError(activity, r.message)
                    null
                }
            }
            main.post {
                if (!activity.isFinishing) onDone(q)
            }
        }
    }
}
