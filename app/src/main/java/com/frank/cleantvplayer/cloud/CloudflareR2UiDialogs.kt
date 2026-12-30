package com.frank.cleantvplayer.cloud

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.dvr.DvrManager
import com.frank.cleantvplayer.dvr.DvrUiDialogs
import com.frank.cleantvplayer.ui.PlaybackActivity
import com.frank.cleantvplayer.util.LanQrSetupDialog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * UI dialogs for Cloudflare R2 Worker Relay (`daotv-dvr-relay`) DVR storage:
 * - Enable / disable R2 DVR
 * - Relay base URL (prefilled, editable) + Bearer DVR_API_TOKEN (Keystore encrypted)
 * - Test Connection (`GET /health`) with plain-language status
 * - 10 GB Free Tier quota usage & warning (never auto-deletes cloud recordings)
 * - Pre-upload hardware AVC compression toggle (default ON) + Balanced/High/Small quality picker
 * - Smart upload (<= 90 MiB single PUT, > 90 MiB multipart 16 MiB x 4 concurrent with resume)
 * - Browse / Stream Play (Range GET) / Delete R2 recordings
 */
object CloudflareR2UiDialogs {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun showR2ManagerDialog(activity: Activity, onChanged: () -> Unit = {}) {
        CloudflareR2DvrProvider.bindContext(activity)
        val enabled = CloudflareR2RelayConfig.isEnabled(activity)
        val hasTok = CloudflareR2RelayConfig.hasToken(activity)
        val used = CloudflareR2RelayConfig.getTrackedUsedBytes(activity)
        val quota = CloudQuota(CloudflareR2RelayConfig.FREE_TIER_LIMIT_BYTES, used, used)
        val compressOn = CloudflareR2RelayConfig.isCompressionEnabled(activity)
        val quality = CloudflareR2RelayConfig.getCompressionQuality(activity)
        val lastErr = CloudflareR2RelayConfig.getLastError(activity)

        val items = mutableListOf<String>()
        val actions = mutableListOf<() -> Unit>()

        items.add("Enable R2 DVR: ${if (enabled) "ON" else "OFF"}")
        actions.add {
            CloudflareR2RelayConfig.setEnabled(activity, !enabled)
            showR2ManagerDialog(activity, onChanged)
            onChanged()
        }

        items.add("Relay URL, User ID & DVR Token (${if (hasTok) "Token set" else "Needs Token"})")
        actions.add { showConfigDialog(activity) { showR2ManagerDialog(activity, onChanged); onChanged() } }

        items.add("Test Connection (/health + Auth probe)")
        actions.add { testHealthAsync(activity) { showR2ManagerDialog(activity, onChanged) } }

        items.add("Compress Before Upload: ${if (compressOn) "ON" else "OFF"}")
        actions.add {
            CloudflareR2RelayConfig.setCompressionEnabled(activity, !compressOn)
            showR2ManagerDialog(activity, onChanged)
        }

        items.add("Compression Quality: ${quality.label}")
        actions.add {
            val all = CompressionQuality.entries.toTypedArray()
            val labels = all.map { it.label }.toTypedArray()
            val cur = all.indexOf(quality).coerceAtLeast(0)
            AlertDialog.Builder(activity)
                .setTitle("Compression Quality")
                .setSingleChoiceItems(labels, cur) { dlg, which ->
                    CloudflareR2RelayConfig.setCompressionQuality(activity, all[which])
                    dlg.dismiss()
                    showR2ManagerDialog(activity, onChanged)
                }
                .setNegativeButton("Cancel", null)
                .show()
        }

        val delLocal = CloudflareR2RelayConfig.isDeleteLocalAfterUpload(activity)
        items.add("Delete Local After Verified Upload: ${if (delLocal) "ON" else "OFF"}")
        actions.add {
            CloudflareR2RelayConfig.setDeleteLocalAfterUpload(activity, !delLocal)
            showR2ManagerDialog(activity, onChanged)
        }

        if (hasTok) {
            items.add("Browse / Play R2 Cloud Recordings")
            actions.add { showCloudRecordingsDialog(activity) }

            items.add("Refresh 10 GB Quota Usage from R2")
            actions.add { refreshQuotaAsync(activity) { showR2ManagerDialog(activity, onChanged); onChanged() } }
        }

        val verified = CloudflareR2RelayConfig.isQuotaVerified(activity)
        val header = buildString {
            append("Relay: ").append(CloudflareR2RelayConfig.getRelayBaseUrl(activity)).append('\n')
            append("User ID: ").append(CloudflareR2RelayConfig.getUserId(activity)).append('\n')
            append(if (verified) "Verified R2 " else "Offline est. ")
            append(CloudUiDialogs.formatQuotaSummary(quota))
            if (used >= CloudflareR2RelayConfig.QUOTA_WARN_BYTES) {
                append("\n⚠ Approaching 10 GB free tier limit (never auto-deletes).")
            }
            if (!lastErr.isNullOrBlank()) {
                append("\nLast error: ").append(lastErr)
            }
        }

        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 16, 32, 8)
            addView(TextView(activity).apply {
                text = header
                textSize = 12.5f
                setTextColor(Color.parseColor("#D4AF37"))
                setPadding(0, 0, 0, 10)
            })
            val pct = ((used * 100L) / CloudflareR2RelayConfig.FREE_TIER_LIMIT_BYTES).toInt().coerceIn(0, 100)
            addView(ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = pct
            })
        }

        AlertDialog.Builder(activity)
            .setCustomTitle(TextView(activity).apply {
                text = "Cloudflare R2 DVR (10 GB Free)"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setPadding(36, 26, 36, 10)
            })
            .setView(body)
            .setItems(items.toTypedArray()) { _, which -> actions.getOrNull(which)?.invoke() }
            .setNegativeButton("Close", null)
            .show()
    }

    fun showConfigDialog(activity: Activity, onSaved: () -> Unit = {}) {
        CloudflareR2DvrProvider.bindContext(activity)
        val scroll = ScrollView(activity)
        val layout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 16, 36, 16)
        }
        scroll.addView(layout)

        val tokenSourceNote = if (CloudflareR2RelayConfig.hasToken(activity)) {
            "Token saved securely in Android Keystore (never baked into APK)."
        } else {
            "Needs Token — paste your rotated DVR_API_TOKEN below or via Phone QR."
        }

        layout.addView(TextView(activity).apply {
            text = tokenSourceNote
            textSize = 12f
            setTextColor(Color.parseColor("#B0B7C3"))
            setPadding(0, 0, 0, 12)
        })

        layout.addView(TextView(activity).apply {
            text = "Relay Base URL (HTTPS only)"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
        })
        val etUrl = EditText(activity).apply {
            setText(CloudflareR2RelayConfig.getRelayBaseUrl(activity))
            isSingleLine = true
        }
        layout.addView(etUrl)

        layout.addView(TextView(activity).apply {
            text = "User ID (x-user-id prefix shared across devices)"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 12, 0, 0)
        })
        val etUserId = EditText(activity).apply {
            setText(CloudflareR2RelayConfig.getUserId(activity))
            hint = CloudflareR2RelayConfig.DEFAULT_USER_ID
            isSingleLine = true
        }
        layout.addView(etUserId)

        layout.addView(TextView(activity).apply {
            text = "DVR API Token (leave blank to keep current)"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 12, 0, 0)
        })
        val etToken = EditText(activity).apply {
            hint = "Bearer DVR_API_TOKEN"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        layout.addView(etToken)

        layout.addView(Button(activity).apply {
            text = "Paste Token via Phone QR"
            isAllCaps = false
            textSize = 12f
            setOnClickListener {
                LanQrSetupDialog.show(activity, "Paste DVR_API_TOKEN", "DVR API Token") { pasted ->
                    etToken.setText(pasted.trim())
                }
            }
        })

        fun commitAndTest(url: String, userId: String, tok: String) {
            CloudflareR2RelayConfig.setRelayBaseUrl(activity, url)
            CloudflareR2RelayConfig.setUserId(activity, userId)
            if (tok.isNotEmpty()) {
                CloudflareR2RelayConfig.saveApiToken(activity, tok)
            }
            CloudflareR2RelayConfig.setEnabled(activity, true)
            CloudflareR2RelayConfig.setLastError(activity, null)
            testHealthAsync(activity, onSaved)
        }

        AlertDialog.Builder(activity)
            .setTitle("R2 Relay Connection")
            .setView(scroll)
            .setPositiveButton("Save & Test") { _, _ ->
                val url = etUrl.text.toString().trim().trimEnd('/')
                if (!url.startsWith("https://", ignoreCase = true)) {
                    Toast.makeText(activity, "Relay URL must start with https:// (TLS required).", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                val userId = etUserId.text.toString().trim().ifEmpty { CloudflareR2RelayConfig.DEFAULT_USER_ID }
                val tok = etToken.text.toString().trim()
                val host = runCatching { java.net.URI.create(url).host.orEmpty() }.getOrDefault("")
                if (!host.equals(CloudflareR2RelayConfig.DEFAULT_RELAY_HOST, ignoreCase = true)) {
                    AlertDialog.Builder(activity)
                        .setTitle("Custom Relay Host Warning")
                        .setMessage("Your Bearer DVR API token will be sent to:\n$host\n\nOnly continue if you trust this host.")
                        .setPositiveButton("Trust & Save") { _, _ -> commitAndTest(url, userId, tok) }
                        .setNegativeButton("Cancel", null)
                        .show()
                } else {
                    commitAndTest(url, userId, tok)
                }
            }
            .setNeutralButton("Clear Stored Token") { _, _ ->
                CloudflareR2RelayConfig.clearApiToken(activity)
                Toast.makeText(activity, "Stored Keystore token cleared (Needs Token)", Toast.LENGTH_SHORT).show()
                onSaved()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun testHealthAsync(activity: Activity, onDone: () -> Unit) {
        Toast.makeText(activity, "Testing /health and auth probe...", Toast.LENGTH_SHORT).show()
        io.execute {
            val dual = CloudflareR2DvrProvider.testConnectionDual()
            main.post {
                if (activity.isFinishing) return@post
                val msg = buildString {
                    when (val h = dual.health) {
                        is CloudResult.Ok -> append(h.value.toPlainLanguageSummary())
                        is CloudResult.Err -> append("Relay /health: FAILED — ").append(h.message)
                    }
                    append("\n\nAuth probe (GET /dvr/list):\n• ")
                    append("User ID: ").append(CloudflareR2RelayConfig.getUserId(activity)).append("\n• ")
                    append("Result: ").append(dual.authProbeStatus)
                    if (dual.authPassed) {
                        append("\n• Verified R2 usage: ").append(DvrUiDialogs.formatBytes(dual.totalUsedBytes))
                    }
                }
                if (dual.authPassed || (dual.health is CloudResult.Ok && !CloudflareR2RelayConfig.hasToken(activity))) {
                    CloudflareR2RelayConfig.setLastError(activity, null)
                } else {
                    CloudflareR2RelayConfig.setLastError(activity, dual.authProbeStatus)
                }
                AlertDialog.Builder(activity)
                    .setTitle("Cloudflare R2 Connection Test")
                    .setMessage(msg)
                    .setPositiveButton("OK") { _, _ -> onDone() }
                    .show()
            }
        }
    }

    private fun refreshQuotaAsync(activity: Activity, onDone: () -> Unit) {
        Toast.makeText(activity, "Refreshing R2 usage...", Toast.LENGTH_SHORT).show()
        io.execute {
            val res = CloudflareR2DvrProvider.quota("r2-relay")
            main.post {
                if (activity.isFinishing) return@post
                when (res) {
                    is CloudResult.Ok -> {
                        CloudflareR2RelayConfig.setLastError(activity, null)
                        Toast.makeText(activity, CloudUiDialogs.formatQuotaSummary(res.value), Toast.LENGTH_LONG).show()
                        onDone()
                    }
                    is CloudResult.Err -> {
                        CloudflareR2RelayConfig.setLastError(activity, res.message)
                        Toast.makeText(activity, res.message, Toast.LENGTH_LONG).show()
                        onDone()
                    }
                }
            }
        }
    }

    fun showUploadRecordingDialog(activity: Activity, rec: DvrRecording, onDone: () -> Unit = {}) {
        CloudflareR2DvrProvider.bindContext(activity)
        if (!CloudflareR2RelayConfig.hasToken(activity)) {
            showConfigDialog(activity) { showUploadRecordingDialog(activity, rec, onDone) }
            return
        }
        val origFile = File(rec.filePath)
        if (!origFile.exists() || origFile.length() <= 0L) {
            Toast.makeText(activity, "Local recording file not found.", Toast.LENGTH_LONG).show()
            return
        }

        val compressOn = CloudflareR2RelayConfig.isCompressionEnabled(activity)
        val quality = CloudflareR2RelayConfig.getCompressionQuality(activity)
        val origSize = origFile.length()
        val estBytes = if (compressOn && rec.durationMs > 0L) quality.estimateBytes(rec.durationMs) else origSize
        val trackedUsed = CloudflareR2RelayConfig.getTrackedUsedBytes(activity)
        val projectedUsed = trackedUsed + estBytes

        // Hard 9.5 GiB auto-pause gate to protect the 10 GB free tier
        if (trackedUsed >= CloudflareR2RelayConfig.QUOTA_AUTO_PAUSE_BYTES ||
            projectedUsed >= CloudflareR2RelayConfig.QUOTA_AUTO_PAUSE_BYTES
        ) {
            val statusMsg = "R2 upload auto-paused: usage is ${DvrUiDialogs.formatBytes(trackedUsed)} " +
                "(projected ${DvrUiDialogs.formatBytes(projectedUsed)}) >= 9.5 GiB safety cap. " +
                "Free space in Cloudflare R2 or disable auto-upload before retrying."
            CloudflareR2RelayConfig.setLastError(activity, statusMsg)
            AlertDialog.Builder(activity)
                .setTitle("R2 Upload Auto-Paused (9.5 GiB Cap)")
                .setMessage(statusMsg)
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val msg = buildString {
            append("Recording: ").append(rec.title).append('\n')
            append("Original size: ").append(DvrUiDialogs.formatBytes(origSize)).append('\n')
            if (compressOn) {
                append("Hardware compression: ").append(quality.label).append('\n')
                if (rec.durationMs > 0L) {
                    append("Estimated upload size: ~").append(DvrUiDialogs.formatBytes(estBytes)).append('\n')
                }
            }
            append("Projected R2 usage: ~").append(DvrUiDialogs.formatBytes(projectedUsed))
                .append(" / 10.0 GB")
            if (projectedUsed >= CloudflareR2RelayConfig.QUOTA_WARN_BYTES) {
                append("\n\n⚠ Warning: projected usage is near or above the 10 GB free tier.")
            }
        }

        AlertDialog.Builder(activity)
            .setTitle("Upload to Cloudflare R2")
            .setMessage(msg)
            .setPositiveButton("Start Upload") { _, _ ->
                runCompressAndUpload(activity, rec, origFile, compressOn, quality, onDone)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runCompressAndUpload(
        activity: Activity,
        rec: DvrRecording,
        origFile: File,
        compressOn: Boolean,
        quality: CompressionQuality,
        onDone: () -> Unit
    ) {
        val cancelled = AtomicBoolean(false)
        val statusTv = TextView(activity).apply {
            text = if (compressOn) "Preparing hardware compression..." else "Preparing upload..."
            textSize = 13.5f
            setPadding(28, 16, 28, 12)
        }
        val pb = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            setPadding(28, 0, 28, 16)
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("R2 Cloud Upload")
            .setView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                addView(statusTv)
                addView(pb)
            })
            .setNegativeButton("Pause / Cancel") { _, _ ->
                cancelled.set(true)
                CloudflareR2DvrProvider.abortAllCalls()
            }
            .setOnDismissListener { cancelled.set(true) }
            .show()

        io.execute {
            var fileToUpload = origFile
            var tempCompressedFile: File? = null
            var compNote: String? = null

            if (compressOn) {
                when (val comp = DvrHardwareCompressor.compressIfBeneficial(
                    context = activity,
                    sourceFile = origFile,
                    cacheDir = activity.cacheDir,
                    quality = quality,
                    isCancelled = { cancelled.get() },
                    onProgress = { pct ->
                        main.post {
                            if (!activity.isFinishing && dialog.isShowing) {
                                pb.progress = pct
                                statusTv.text = "Compressing (HW AVC): $pct%"
                            }
                        }
                    }
                )) {
                    is CompressionOutcome.Compressed -> {
                        fileToUpload = comp.file
                        tempCompressedFile = comp.file
                        val summary = "Compressed ${DvrUiDialogs.formatBytes(comp.originalBytes)} -> ${DvrUiDialogs.formatBytes(comp.compressedBytes)}"
                        compNote = summary
                        CloudflareR2RelayConfig.setCompressedSummary(activity, rec.id, summary)
                    }
                    is CompressionOutcome.FallbackOriginal -> {
                        main.post {
                            if (!activity.isFinishing && dialog.isShowing) {
                                Toast.makeText(activity, comp.reason, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    is CompressionOutcome.Deferred -> {
                        main.post {
                            if (!activity.isFinishing) {
                                dialog.dismiss()
                                Toast.makeText(activity, comp.reason, Toast.LENGTH_LONG).show()
                            }
                        }
                        return@execute
                    }
                }
            }

            if (fileToUpload.length() > CloudflareR2RelayConfig.MAX_OBJECT_BYTES) {
                tempCompressedFile?.delete()
                main.post {
                    if (!activity.isFinishing) {
                        dialog.dismiss()
                        AlertDialog.Builder(activity)
                            .setTitle("File Too Large for R2 Relay")
                            .setMessage("File is ${DvrUiDialogs.formatBytes(fileToUpload.length())} (max 2 GiB per object). Try Small (540p) compression.")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
                return@execute
            }

            val ext = if (fileToUpload.extension.equals("mp4", true)) "mp4" else origFile.extension.ifBlank { "ts" }
            val objectKey = sanitizeObjectKey(rec.title, rec.timestamp, ext)
            val mime = if (ext == "mp4") "video/mp4" else "video/mp2t"

            val res = CloudflareR2DvrProvider.uploadRecording(
                recordingId = rec.id,
                objectKey = objectKey,
                file = fileToUpload,
                mimeType = mime,
                isCancelled = { cancelled.get() },
                onProgress = { uploaded, total ->
                    val pct = if (total > 0L) ((uploaded * 100L) / total).toInt().coerceIn(0, 100) else 0
                    main.post {
                        if (!activity.isFinishing && dialog.isShowing) {
                            pb.progress = pct
                            val mode = if (total > CloudflareR2DvrProvider.SINGLE_PUT_MAX_BYTES) "Multipart" else "PUT"
                            statusTv.text = "Uploading ($mode): $pct% (${DvrUiDialogs.formatBytes(uploaded)} / ${DvrUiDialogs.formatBytes(total)})"
                        }
                    }
                }
            )

            tempCompressedFile?.delete()

            main.post {
                if (activity.isFinishing) return@post
                dialog.dismiss()
                when (res) {
                    is CloudResult.Ok -> {
                        CloudflareR2RelayConfig.addTrackedUsedBytes(activity, res.value.sizeBytes)
                        CloudflareR2RelayConfig.setLastError(activity, null)
                        if (CloudflareR2RelayConfig.isDeleteLocalAfterUpload(activity)) {
                            DvrManager.deleteRecording(rec, activity)
                        }
                        val doneMsg = if (compNote != null) "Uploaded to R2 ($compNote)" else "Uploaded to Cloudflare R2!"
                        Toast.makeText(activity, doneMsg, Toast.LENGTH_LONG).show()
                        onDone()
                    }
                    is CloudResult.Err -> {
                        CloudflareR2RelayConfig.setLastError(activity, res.message)
                        Toast.makeText(activity, res.message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    fun showCloudRecordingsDialog(activity: Activity) {
        CloudflareR2DvrProvider.bindContext(activity)
        Toast.makeText(activity, "Loading Cloudflare R2 recordings...", Toast.LENGTH_SHORT).show()
        io.execute {
            val res = CloudflareR2DvrProvider.list("r2-relay", "", 200)
            main.post {
                if (activity.isFinishing) return@post
                when (res) {
                    is CloudResult.Err -> AlertDialog.Builder(activity)
                        .setTitle("R2 List Failed")
                        .setMessage(res.message)
                        .setPositiveButton("OK", null)
                        .show()
                    is CloudResult.Ok -> {
                        val files = res.value
                        val total = files.sumOf { it.sizeBytes }
                        CloudflareR2RelayConfig.setVerifiedUsedBytes(activity, total)
                        if (files.isEmpty()) {
                            AlertDialog.Builder(activity)
                                .setTitle("Cloudflare R2 Recordings")
                                .setMessage("No recordings stored in R2 yet.")
                                .setPositiveButton("OK", null)
                                .show()
                            return@post
                        }
                        val fmt = SimpleDateFormat("MMM d, yyyy HH:mm", Locale.getDefault())
                        val labels = files.map { f ->
                            val date = if (f.modifiedTimeMs > 0L) fmt.format(Date(f.modifiedTimeMs)) else ""
                            "[R2] ${f.name}\n${DvrUiDialogs.formatBytes(f.sizeBytes)} • $date"
                        }.toTypedArray()
                        AlertDialog.Builder(activity)
                            .setTitle("Cloudflare R2 (${files.size})")
                            .setItems(labels) { _, idx ->
                                val picked = files[idx]
                                AlertDialog.Builder(activity)
                                    .setTitle("[R2] ${picked.name}")
                                    .setMessage("Size: ${DvrUiDialogs.formatBytes(picked.sizeBytes)}\nKey: ${picked.id}")
                                    .setPositiveButton("Stream Play") { _, _ ->
                                        val r2Uri = CloudDriveDataSource.buildR2Uri(picked.id).toString()
                                        activity.startActivity(Intent(activity, PlaybackActivity::class.java).apply {
                                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, r2Uri)
                                            putExtra(PlaybackActivity.EXTRA_TITLE, picked.name)
                                            putExtra(PlaybackActivity.EXTRA_MEDIA_ID, "r2:${picked.id}")
                                            putExtra(PlaybackActivity.EXTRA_IS_LIVE, false)
                                            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "RECORDING")
                                        })
                                    }
                                    .setNeutralButton("Delete from R2") { _, _ ->
                                        AlertDialog.Builder(activity)
                                            .setTitle("Delete R2 Recording?")
                                            .setMessage("Permanently remove ${picked.name} from Cloudflare R2?")
                                            .setPositiveButton("Delete") { _, _ ->
                                                io.execute {
                                                    val del = CloudflareR2DvrProvider.delete("r2-relay", picked.id)
                                                    main.post {
                                                        if (!activity.isFinishing) {
                                                            when (del) {
                                                                is CloudResult.Ok -> {
                                                                    Toast.makeText(activity, "Deleted from R2", Toast.LENGTH_SHORT).show()
                                                                    showCloudRecordingsDialog(activity)
                                                                }
                                                                is CloudResult.Err -> Toast.makeText(activity, del.message, Toast.LENGTH_LONG).show()
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            .setNegativeButton("Cancel", null)
                                            .show()
                                    }
                                    .setNegativeButton("Cancel", null)
                                    .show()
                            }
                            .setNegativeButton("Close", null)
                            .show()
                    }
                }
            }
        }
    }

    private fun sanitizeObjectKey(title: String, tsMs: Long, ext: String): String {
        val clean = title.replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifEmpty { "recording" }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(if (tsMs > 0L) tsMs else System.currentTimeMillis()))
        return "${clean}_${stamp}.$ext"
    }
}
