package com.frank.cleantvplayer.update

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.frank.cleantvplayer.BuildConfig
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper
import com.frank.cleantvplayer.util.FallbackPreferences
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

@androidx.annotation.Keep
data class UpdateManifest(
    @com.google.gson.annotations.SerializedName("schema") val schema: Int,
    @com.google.gson.annotations.SerializedName("versionCode") val versionCode: Int,
    @com.google.gson.annotations.SerializedName("versionName") val versionName: String,
    @com.google.gson.annotations.SerializedName("apkUrl") val apkUrl: String,
    @com.google.gson.annotations.SerializedName("sha256") val sha256: String,
    @com.google.gson.annotations.SerializedName("sizeBytes") val sizeBytes: Long,
    @com.google.gson.annotations.SerializedName("minSupportedVersionCode") val minSupportedVersionCode: Int,
    @com.google.gson.annotations.SerializedName("mandatory") val mandatory: Boolean,
    @com.google.gson.annotations.SerializedName("publishedAt") val publishedAt: String,
    @com.google.gson.annotations.SerializedName("downloaderCode") val downloaderCode: String,
    @com.google.gson.annotations.SerializedName("whatsNew") val whatsNew: List<String>
)

sealed class UpdateCheckResult {
    data object DisabledPlaceholder : UpdateCheckResult()
    data object Throttled : UpdateCheckResult()
    data object AutoCheckOff : UpdateCheckResult()
    data class UpToDate(val currentVersionName: String, val currentVersionCode: Int) : UpdateCheckResult()
    data class Skipped(val manifest: UpdateManifest) : UpdateCheckResult()
    data class Available(val manifest: UpdateManifest) : UpdateCheckResult()
    data class Failed(val reason: String) : UpdateCheckResult()
}

data class UpdateDiagnosticsSnapshot(
    val lastResult: String,
    val lastCheckMs: Long,
    val lastManifestVersionCode: Int,
    val lastManifestVersionName: String
)

object AppUpdateChecker {
    private const val TAG = "AppUpdateChecker"
    private const val MAX_REDIRECT_HOPS = 5
    private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")

    @Volatile
    private var lastDiagnosticsSnapshot = UpdateDiagnosticsSnapshot(
        lastResult = "not_checked",
        lastCheckMs = 0L,
        lastManifestVersionCode = 0,
        lastManifestVersionName = ""
    )

    @Volatile
    private var activeDownloadJob: Job? = null

    @Volatile
    private var activeDownloadCall: Call? = null

    @Volatile
    private var pendingInstallApk: Pair<File, UpdateManifest>? = null

    private val isCheckInFlight = AtomicBoolean(false)
    private val isUpdateDialogShowing = AtomicBoolean(false)
    private val isPlaybackActive = AtomicBoolean(false)
    private val hasAutoCheckedThisProcess = AtomicBoolean(false)
    private val gson = com.google.gson.Gson()

    private val SAFE_VERSION_REGEX = Regex("^[A-Za-z0-9._-]+$")
    const val LATER_SNOOZE_MS = 24L * 60L * 60L * 1000L // 24 hours
    private const val KEY_DISMISSED_VC = "dismissed_update_version_code"
    private const val KEY_DISMISSED_UNTIL_MS = "dismissed_update_until_ms"

    fun isSnoozedByLater(
        manifest: UpdateManifest,
        currentVersionCode: Int,
        dismissedVersionCode: Int,
        dismissedUntilMs: Long,
        nowMs: Long,
        manual: Boolean
    ): Boolean {
        if (manual) return false
        if (manifest.mandatory || currentVersionCode < manifest.minSupportedVersionCode) return false
        return dismissedVersionCode == manifest.versionCode && nowMs < dismissedUntilMs
    }

    private fun saveLaterSnooze(context: Context, versionCode: Int, nowMs: Long = System.currentTimeMillis()) {
        context.getSharedPreferences("daotv_update_prefs", Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_DISMISSED_VC, versionCode)
            .putLong(KEY_DISMISSED_UNTIL_MS, nowMs + LATER_SNOOZE_MS)
            .apply()
    }

    private fun readLaterSnooze(context: Context): Pair<Int, Long> {
        val prefs = context.getSharedPreferences("daotv_update_prefs", Context.MODE_PRIVATE)
        return prefs.getInt(KEY_DISMISSED_VC, 0) to prefs.getLong(KEY_DISMISSED_UNTIL_MS, 0L)
    }

    fun setPlaybackActive(active: Boolean) {
        isPlaybackActive.set(active)
    }

    fun isPlaybackActiveNow(): Boolean = isPlaybackActive.get()

    fun serializeManifestJson(manifest: UpdateManifest): String {
        val obj = JsonObject()
        obj.addProperty("schema", manifest.schema)
        obj.addProperty("versionCode", manifest.versionCode)
        obj.addProperty("versionName", manifest.versionName)
        obj.addProperty("apkUrl", manifest.apkUrl)
        obj.addProperty("sha256", manifest.sha256)
        obj.addProperty("sizeBytes", manifest.sizeBytes)
        obj.addProperty("minSupportedVersionCode", manifest.minSupportedVersionCode)
        obj.addProperty("mandatory", manifest.mandatory)
        obj.addProperty("publishedAt", manifest.publishedAt)
        obj.addProperty("downloaderCode", manifest.downloaderCode)
        val arr = JsonArray()
        manifest.whatsNew.forEach { arr.add(it) }
        obj.add("whatsNew", arr)
        return obj.toString()
    }

    fun savePendingAvailableManifest(context: Context, manifest: UpdateManifest) {
        runCatching {
            FallbackPreferences.setPendingUpdateManifestJson(context, serializeManifestJson(manifest))
        }
    }

    fun clearPendingAvailableManifest(context: Context) {
        FallbackPreferences.setPendingUpdateManifestJson(context, null)
    }

    fun getPendingAvailableManifest(context: Context): UpdateManifest? {
        val raw = FallbackPreferences.getPendingUpdateManifestJson(context) ?: return null
        return parseManifestJson(raw)
    }

    fun showPendingUpdateIfReady(activity: Activity, scope: CoroutineScope): Boolean {
        if (isPlaybackActive.get() || isUpdateDialogShowing.get()) return false
        val isResumed = (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) ?: true
        if (!isResumed || activity.isFinishing || activity.isDestroyed) return false
        val pending = getPendingAvailableManifest(activity) ?: return false
        val evaluated = evaluateManifest(
            manifest = pending,
            currentVersionCode = BuildConfig.VERSION_CODE,
            currentVersionName = BuildConfig.VERSION_NAME,
            skippedVersionCode = FallbackPreferences.getSkippedUpdateVersionCode(activity),
            manual = false
        )
        return when (evaluated) {
            is UpdateCheckResult.Available -> {
                showUpdateAvailableDialog(activity, scope, evaluated.manifest)
                true
            }
            is UpdateCheckResult.UpToDate, is UpdateCheckResult.Skipped -> {
                clearPendingAvailableManifest(activity)
                false
            }
            else -> false
        }
    }

    private val ssrfSafeDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addrs = Dns.SYSTEM.lookup(hostname)
            if (addrs.isEmpty() || addrs.any { StreamHealthAndAlternateHelper.isBlockedAddress(it) }) {
                throw UnknownHostException("Blocked non-public address for $hostname")
            }
            return addrs
        }
    }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(ssrfSafeDns)
            .connectTimeout(UpdateConfig.HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .readTimeout(UpdateConfig.HTTP_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(ssrfSafeDns)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(180, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
    }

    // --- Pure testable helpers ---

    fun parseManifestJson(rawJson: String): UpdateManifest? {
        return try {
            val clean = rawJson.trimStart('\uFEFF').trim()
            if (clean.isEmpty()) return null
            val root = JsonParser.parseString(clean)
            if (!root.isJsonObject) return null
            val obj = root.asJsonObject
            val schema = obj.get("schema")?.takeIf { !it.isJsonNull }?.asInt ?: return null
            if (schema != 1) return null
            val versionCode = obj.get("versionCode")?.takeIf { !it.isJsonNull }?.asInt ?: return null
            val versionName = obj.get("versionName")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val apkUrl = obj.get("apkUrl")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val sha256 = obj.get("sha256")?.takeIf { !it.isJsonNull }?.asString?.trim()?.lowercase(Locale.US).orEmpty()
            if (versionCode <= 0 || versionName.isEmpty() || apkUrl.isEmpty() || !HEX_64_REGEX.matches(sha256)) {
                return null
            }
            val sizeBytes = obj.get("sizeBytes")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
            val minSupported = obj.get("minSupportedVersionCode")?.takeIf { !it.isJsonNull }?.asInt ?: 0
            val mandatory = obj.get("mandatory")?.takeIf { !it.isJsonNull }?.asBoolean ?: false
            val publishedAt = obj.get("publishedAt")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val downloaderCode = obj.get("downloaderCode")?.takeIf { !it.isJsonNull }?.asString?.trim().orEmpty()
            val whatsNew = mutableListOf<String>()
            val wn = obj.get("whatsNew")
            if (wn != null && wn.isJsonArray) {
                for (el in wn.asJsonArray) {
                    if (el.isJsonPrimitive) {
                        val line = el.asString.trim()
                        if (line.isNotEmpty()) whatsNew.add(line)
                    }
                }
            }
            UpdateManifest(
                schema = schema,
                versionCode = versionCode,
                versionName = versionName,
                apkUrl = apkUrl,
                sha256 = sha256,
                sizeBytes = sizeBytes.coerceAtLeast(0L),
                minSupportedVersionCode = minSupported.coerceAtLeast(0),
                mandatory = mandatory,
                publishedAt = publishedAt,
                downloaderCode = downloaderCode,
                whatsNew = whatsNew
            )
        } catch (_: Exception) {
            null
        }
    }

    fun isAllowedApkUrl(url: String): Boolean {
        val parsed = url.trim().toHttpUrlOrNull() ?: return false
        if (!parsed.scheme.equals("https", ignoreCase = true)) return false
        val host = parsed.host.lowercase(Locale.US)
        return host in UpdateConfig.ALLOWED_APK_HOSTS
    }

    fun isMandatoryUpdate(manifest: UpdateManifest, currentVersionCode: Int): Boolean {
        return manifest.mandatory || currentVersionCode < manifest.minSupportedVersionCode
    }

    fun evaluateManifest(
        manifest: UpdateManifest,
        currentVersionCode: Int,
        currentVersionName: String,
        skippedVersionCode: Int,
        manual: Boolean
    ): UpdateCheckResult {
        if (!isAllowedApkUrl(manifest.apkUrl)) {
            return UpdateCheckResult.Failed("Rejected non-HTTPS or non-allowlisted APK host")
        }
        if (manifest.versionCode <= currentVersionCode) {
            return UpdateCheckResult.UpToDate(currentVersionName, currentVersionCode)
        }
        val mandatory = isMandatoryUpdate(manifest, currentVersionCode)
        if (!manual && !mandatory && skippedVersionCode == manifest.versionCode) {
            return UpdateCheckResult.Skipped(manifest)
        }
        return UpdateCheckResult.Available(manifest)
    }

    fun shouldRunAutoCheck(
        nowMs: Long,
        lastCheckMs: Long,
        autoCheckEnabled: Boolean,
        isPlaceholder: Boolean,
        intervalMs: Long = UpdateConfig.AUTO_CHECK_INTERVAL_MS
    ): UpdateCheckResult? {
        if (isPlaceholder) return UpdateCheckResult.DisabledPlaceholder
        if (!autoCheckEnabled) return UpdateCheckResult.AutoCheckOff
        if (lastCheckMs > 0L && (nowMs - lastCheckMs) < intervalMs) return UpdateCheckResult.Throttled
        return null
    }

    fun computeFileSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun verifySizeAndSha256(file: File, expectedSizeBytes: Long, expectedSha256: String): Pair<Boolean, String?> {
        if (!file.exists() || file.length() <= 0L) {
            return false to "File missing or empty"
        }
        if (expectedSizeBytes > 0L && file.length() != expectedSizeBytes) {
            return false to "Size mismatch (got ${file.length()}, expected $expectedSizeBytes)"
        }
        val actualSha = runCatching { computeFileSha256(file) }.getOrElse {
            return false to "SHA-256 computation failed"
        }
        if (!actualSha.equals(expectedSha256.trim(), ignoreCase = true)) {
            return false to "SHA-256 mismatch"
        }
        return true to null
    }

    fun sanitizeVersionNameForFilename(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.contains("..") || trimmed.contains('/') || trimmed.contains('\\')) {
            return "unknown"
        }
        return if (SAFE_VERSION_REGEX.matches(trimmed)) trimmed else {
            trimmed.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "unknown" }
        }
    }

    fun getDiagnosticsSnapshot(context: Context? = null): UpdateDiagnosticsSnapshot {
        val mem = lastDiagnosticsSnapshot
        if (context != null && mem.lastResult == "not_checked" && mem.lastCheckMs == 0L) {
            return UpdateDiagnosticsSnapshot(
                lastResult = FallbackPreferences.getLastUpdateCheckResult(context),
                lastCheckMs = FallbackPreferences.getLastUpdateCheckMs(context),
                lastManifestVersionCode = FallbackPreferences.getLastKnownUpdateVersionCode(context),
                lastManifestVersionName = FallbackPreferences.getLastKnownUpdateVersionName(context)
            )
        }
        return mem
    }

    private fun recordDiag(context: Context, result: String, manifest: UpdateManifest? = null) {
        val now = System.currentTimeMillis()
        val prev = lastDiagnosticsSnapshot
        val vc = manifest?.versionCode ?: prev.lastManifestVersionCode
        val vn = manifest?.versionName ?: prev.lastManifestVersionName
        lastDiagnosticsSnapshot = UpdateDiagnosticsSnapshot(
            lastResult = result,
            lastCheckMs = now,
            lastManifestVersionCode = vc,
            lastManifestVersionName = vn
        )
        FallbackPreferences.setLastUpdateCheckResult(context, result)
        if (manifest != null) {
            FallbackPreferences.setLastKnownUpdateVersion(context, manifest.versionCode, manifest.versionName)
        }
    }

    // --- Cache cleanup ---

    fun cleanupOldCachedApks(context: Context) {
        try {
            val dir = File(context.cacheDir, UpdateConfig.UPDATES_CACHE_SUBDIR)
            if (!dir.exists() || !dir.isDirectory) return
            val files = dir.listFiles() ?: return
            val currentVc = BuildConfig.VERSION_CODE.toLong()
            val vcRegex = Regex("-vc(\\d+)\\.apk$", RegexOption.IGNORE_CASE)
            val downloadActive = activeDownloadJob?.isActive == true
            for (f in files) {
                if (!f.isFile) continue
                if (f.name.endsWith(".part", ignoreCase = true)) {
                    if (!downloadActive) {
                        runCatching { f.delete() }
                    }
                    continue
                }
                val vc = vcRegex.find(f.name)?.groupValues?.getOrNull(1)?.toLongOrNull()
                if (vc != null && vc <= currentVc) {
                    runCatching { f.delete() }
                }
            }
        } catch (_: Exception) {
        }
    }

    // --- Network fetch ---

    private fun fetchManifestBounded(context: Context): Pair<UpdateManifest?, String?> {
        if (UpdateConfig.isPlaceholder()) return null to "placeholder"
        var currentUrl = UpdateConfig.MANIFEST_URL
        for (hop in 0..MAX_REDIRECT_HOPS) {
            val parsed = currentUrl.toHttpUrlOrNull() ?: return null to "invalid_url"
            if (!parsed.scheme.equals("https", ignoreCase = true)) {
                return null to "non_https_rejected"
            }
            val reqBuilder = Request.Builder()
                .url(parsed)
                .header("Cache-Control", "no-cache")
                .header("Pragma", "no-cache")
                .header("User-Agent", "DaoTV/${BuildConfig.VERSION_NAME}")
            FallbackPreferences.getLastManifestEtag(context)?.let { etag ->
                reqBuilder.header("If-None-Match", etag)
            }
            val req = reqBuilder.build()
            try {
                var redirectNextUrl: String? = null
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.code == 304) {
                        return null to "not_modified_304"
                    }
                    if (resp.code in 300..399) {
                        val loc = resp.header("Location") ?: return null to "redirect_missing_location"
                        redirectNextUrl = parsed.resolve(loc)?.toString() ?: return null to "redirect_invalid"
                        return@use
                    }
                    if (!resp.isSuccessful) {
                        return null to "http_${resp.code}"
                    }
                    resp.header("ETag")?.takeIf { it.isNotBlank() }?.let { etag ->
                        FallbackPreferences.setLastManifestEtag(context, etag)
                    }
                    val body = resp.body ?: return null to "empty_body"
                    val buf = java.io.ByteArrayOutputStream()
                    body.byteStream().use { input ->
                        val chunk = ByteArray(4096)
                        var total = 0L
                        while (true) {
                            val r = input.read(chunk)
                            if (r <= 0) break
                            total += r
                            if (total > UpdateConfig.MAX_MANIFEST_BYTES) {
                                return null to "manifest_too_large"
                            }
                            buf.write(chunk, 0, r)
                        }
                    }
                    val manifest = parseManifestJson(buf.toString(Charsets.UTF_8.name()))
                        ?: return null to "invalid_manifest_schema"
                    return manifest to null
                }
                if (redirectNextUrl != null) {
                    if (!isAllowedApkUrl(redirectNextUrl!!)) {
                        return null to "redirect_host_rejected"
                    }
                    currentUrl = redirectNextUrl!!
                    continue
                }
            } catch (e: Exception) {
                return null to (e.javaClass.simpleName ?: "network_error")
            }
        }
        return null to "too_many_redirects"
    }

    // --- Public entry points ---

    fun resumePendingInstallIfPermitted(activity: Activity, scope: CoroutineScope? = null) {
        val pending = pendingInstallApk ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            return
        }
        pendingInstallApk = null
        val (apkFile, manifest) = pending
        if (!apkFile.exists()) return
        if (scope != null) {
            scope.launch(Dispatchers.IO) {
                val (ok, _) = verifyAllThree(activity.applicationContext, apkFile, manifest)
                withContext(Dispatchers.Main) {
                    if (activity.isFinishing || activity.isDestroyed) return@withContext
                    if (ok) {
                        launchInstallerIntentOnly(activity, apkFile, manifest)
                    } else {
                        runCatching { apkFile.delete() }
                        AlertDialog.Builder(activity)
                            .setTitle("Download corrupted — try again")
                            .setMessage("The cached update failed integrity verification and was deleted.")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            }
        } else {
            launchInstallerIntentOnly(activity, apkFile, manifest)
        }
    }

    fun checkForUpdates(
        activity: Activity,
        scope: CoroutineScope,
        manual: Boolean,
        onFinished: ((UpdateCheckResult) -> Unit)? = null
    ) {
        if (UpdateConfig.isPlaceholder()) {
            recordDiag(activity, "disabled_placeholder")
            if (manual) {
                Toast.makeText(activity, "Updates not configured", Toast.LENGTH_SHORT).show()
            }
            onFinished?.invoke(UpdateCheckResult.DisabledPlaceholder)
            return
        }

        val nowMs = System.currentTimeMillis()
        if (!manual) {
            if (!FallbackPreferences.isAutoUpdateCheckEnabled(activity)) {
                recordDiag(activity, "auto_check_off")
                onFinished?.invoke(UpdateCheckResult.AutoCheckOff)
                return
            }
            val isColdStart = hasAutoCheckedThisProcess.compareAndSet(false, true)
            if (!isColdStart) {
                val gate = shouldRunAutoCheck(
                    nowMs = nowMs,
                    lastCheckMs = FallbackPreferences.getLastUpdateCheckMs(activity),
                    autoCheckEnabled = true,
                    isPlaceholder = false
                )
                if (gate != null) {
                    onFinished?.invoke(gate)
                    return
                }
            }
        } else {
            hasAutoCheckedThisProcess.set(true)
        }

        if (!isCheckInFlight.compareAndSet(false, true)) {
            if (manual) {
                Toast.makeText(activity, "Update check already in progress", Toast.LENGTH_SHORT).show()
            }
            onFinished?.invoke(UpdateCheckResult.Throttled)
            return
        }

        if (manual) {
            Toast.makeText(activity, "Checking for updates…", Toast.LENGTH_SHORT).show()
        }

        scope.launch(Dispatchers.IO) {
            try {
                cleanupOldCachedApks(activity.applicationContext)
                val (manifest, err) = fetchManifestBounded(activity.applicationContext)

                val result = if (manifest == null && err == "not_modified_304") {
                    FallbackPreferences.setLastUpdateCheckMs(activity.applicationContext, nowMs)
                    recordDiag(activity.applicationContext, "up_to_date_304")
                    UpdateCheckResult.UpToDate(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)
                } else if (manifest == null) {
                    // On failed check (auto or manual), back off only RETRY_AFTER_FAILURE_MS (30 min) instead of full 6h
                    // and do not consume the cold-start exemption so the next process open retries cleanly.
                    if (!manual) {
                        hasAutoCheckedThisProcess.set(false)
                    }
                    val adjustedLastCheck = nowMs - (UpdateConfig.AUTO_CHECK_INTERVAL_MS - UpdateConfig.RETRY_AFTER_FAILURE_MS)
                    FallbackPreferences.setLastUpdateCheckMs(activity.applicationContext, adjustedLastCheck)
                    recordDiag(activity.applicationContext, "failed_${err ?: "unknown"}")
                    UpdateCheckResult.Failed(err ?: "unknown")
                } else {
                    // Step 6.1 (vc107): Stamp throttle only after a completed check (never before network fetch).
                    FallbackPreferences.setLastUpdateCheckMs(activity.applicationContext, nowMs)
                    val evaluated = evaluateManifest(
                        manifest = manifest,
                        currentVersionCode = BuildConfig.VERSION_CODE,
                        currentVersionName = BuildConfig.VERSION_NAME,
                        skippedVersionCode = FallbackPreferences.getSkippedUpdateVersionCode(activity.applicationContext),
                        manual = manual
                    )
                    val statusLabel = when (evaluated) {
                        is UpdateCheckResult.Available -> {
                            if (manual && FallbackPreferences.getSkippedUpdateVersionCode(activity.applicationContext) == manifest.versionCode) {
                                FallbackPreferences.setSkippedUpdateVersionCode(activity.applicationContext, 0)
                            }
                            "available_vc${manifest.versionCode}"
                        }
                        is UpdateCheckResult.UpToDate -> {
                            clearPendingAvailableManifest(activity.applicationContext)
                            "up_to_date"
                        }
                        is UpdateCheckResult.Skipped -> {
                            clearPendingAvailableManifest(activity.applicationContext)
                            "skipped_vc${manifest.versionCode}"
                        }
                        is UpdateCheckResult.Failed -> "failed_invalid_apk_url"
                        else -> "ok"
                    }
                    recordDiag(activity.applicationContext, statusLabel, manifest)
                    evaluated
                }

                withContext(Dispatchers.Main) {
                    if (activity.isFinishing || activity.isDestroyed) return@withContext
                    val isResumed = (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.RESUMED) ?: true
                    when (result) {
                        is UpdateCheckResult.Available -> {
                            val (dismissedVc, dismissedUntilMs) = readLaterSnooze(activity.applicationContext)
                            val snoozed = isSnoozedByLater(
                                manifest = result.manifest,
                                currentVersionCode = BuildConfig.VERSION_CODE,
                                dismissedVersionCode = dismissedVc,
                                dismissedUntilMs = dismissedUntilMs,
                                nowMs = System.currentTimeMillis(),
                                manual = manual
                            )
                            if (snoozed) {
                                Log.d(TAG, "Auto-check suppressed by 24h Later snooze for vc${result.manifest.versionCode}")
                            } else if ((isResumed && !isPlaybackActive.get()) || manual) {
                                showUpdateAvailableDialog(activity, scope, result.manifest)
                            } else {
                                savePendingAvailableManifest(activity.applicationContext, result.manifest)
                                Log.d(TAG, "Deferred update dialog (resumed=$isResumed playback=${isPlaybackActive.get()})")
                            }
                        }
                        is UpdateCheckResult.UpToDate -> if (manual) {
                            Toast.makeText(
                                activity,
                                "DaoTV is up to date (v${result.currentVersionName})",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        is UpdateCheckResult.Failed -> if (manual) {
                            val msg = if (result.reason == "http_404") {
                                "Update manifest not published yet"
                            } else {
                                "Update check failed — check connection and try again"
                            }
                            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                        } else {
                            Log.d(TAG, "Auto update check failed: ${result.reason}")
                        }
                        else -> Unit
                    }
                    onFinished?.invoke(result)
                }
            } finally {
                isCheckInFlight.set(false)
            }
        }
    }

    // --- Step 2: TV + Phone Update Available Dialog ---

    private fun showUpdateAvailableDialog(
        activity: Activity,
        scope: CoroutineScope,
        manifest: UpdateManifest
    ) {
        if (!isUpdateDialogShowing.compareAndSet(false, true)) return
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val prevFocus = activity.currentFocus

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(12))
            setBackgroundColor(Color.parseColor("#0B162C"))
        }

        val metaParts = mutableListOf<String>()
        if (manifest.sizeBytes > 0L) {
            val mb = manifest.sizeBytes.toDouble() / (1024.0 * 1024.0)
            metaParts.add(String.format(Locale.US, "Size: %.1f MB", mb))
        }
        if (manifest.publishedAt.isNotBlank()) {
            metaParts.add(manifest.publishedAt)
        }
        if (manifest.downloaderCode.isNotBlank()) {
            metaParts.add("Downloader Code: ${manifest.downloaderCode}")
        }
        if (metaParts.isNotEmpty()) {
            root.addView(TextView(activity).apply {
                text = metaParts.joinToString(" • ")
                setTextColor(ContextCompat.getColor(activity, R.color.accent_gold))
                textSize = 13f
                setPadding(0, 0, 0, dp(10))
            })
        }

        if (manifest.whatsNew.isNotEmpty()) {
            root.addView(TextView(activity).apply {
                text = "What's New"
                setTextColor(Color.WHITE)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setPadding(0, 0, 0, dp(6))
            })
            val scroll = ScrollView(activity).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(160)
                )
            }
            val listCol = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
            }
            for (line in manifest.whatsNew) {
                listCol.addView(TextView(activity).apply {
                    text = "• $line"
                    setTextColor(Color.parseColor("#E0E6F0"))
                    textSize = 14f
                    setPadding(0, dp(2), 0, dp(4))
                })
            }
            scroll.addView(listCol)
            root.addView(scroll)
        }

        val mandatory = isMandatoryUpdate(manifest, BuildConfig.VERSION_CODE)
        val isNarrowPhone = activity.resources.configuration.screenWidthDp < 420
        val btnRow = LinearLayout(activity).apply {
            orientation = if (isNarrowPhone) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = if (isNarrowPhone) Gravity.END else Gravity.END
            setPadding(0, dp(16), 0, 0)
        }

        fun styleDialogButton(btn: Button, primary: Boolean) {
            btn.isFocusable = true
            btn.setTextColor(if (primary) Color.parseColor("#051F52") else Color.WHITE)
            fun applyBg(focused: Boolean) {
                btn.background = GradientDrawable().apply {
                    cornerRadius = dp(6).toFloat()
                    setColor(
                        when {
                            focused && primary -> ContextCompat.getColor(activity, R.color.accent_gold)
                            focused -> Color.parseColor("#1368A8")
                            primary -> ContextCompat.getColor(activity, R.color.accent_gold)
                            else -> Color.parseColor("#1B2B4B")
                        }
                    )
                    setStroke(
                        dp(if (focused) 3 else 1),
                        if (focused) Color.WHITE else Color.parseColor("#33FFFFFF")
                    )
                }
            }
            applyBg(false)
            btn.setOnFocusChangeListener { _, hasFocus -> applyBg(hasFocus) }
            val lp = if (isNarrowPhone) {
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            } else {
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = dp(8) }
            }
            btn.layoutParams = lp
            btn.setPadding(dp(14), dp(8), dp(14), dp(8))
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle("Update available — DaoTV v${manifest.versionName}")
            .setView(root)
            .create()
        dialog.setOnDismissListener { isUpdateDialogShowing.set(false) }

        if (!mandatory) {
            val btnSkip = Button(activity).apply {
                text = "Skip this version"
                setOnClickListener {
                    FallbackPreferences.setSkippedUpdateVersionCode(activity, manifest.versionCode)
                    clearPendingAvailableManifest(activity)
                    dialog.dismiss()
                }
            }
            styleDialogButton(btnSkip, primary = false)
            btnRow.addView(btnSkip)
        }

        val btnLater = Button(activity).apply {
            text = "Later"
            setOnClickListener {
                // Step 5 (vc104): 24h snooze for non-mandatory updates; mandatory updates never snooze.
                val isMandatory = manifest.mandatory || BuildConfig.VERSION_CODE < manifest.minSupportedVersionCode
                if (!isMandatory) {
                    saveLaterSnooze(activity, manifest.versionCode)
                }
                clearPendingAvailableManifest(activity)
                dialog.dismiss()
            }
        }
        styleDialogButton(btnLater, primary = false)
        btnRow.addView(btnLater)

        val btnInstall = Button(activity).apply {
            text = "Download & Install"
            setOnClickListener {
                clearPendingAvailableManifest(activity)
                dialog.dismiss()
                startVerifiedDownloadAndInstall(activity, scope, manifest)
            }
        }
        styleDialogButton(btnInstall, primary = true)
        btnRow.addView(btnInstall)

        root.addView(btnRow)
        dialog.setOnDismissListener { prevFocus?.requestFocus() }
        dialog.show()
        btnInstall.post { btnInstall.requestFocus() }
    }

    // --- Step 3: Verified Download & Triple Integrity Check ---

    fun requiredDownloadBytes(expectedSizeBytes: Long): Long =
        maxOf(expectedSizeBytes * 2L, 25L * 1024L * 1024L)

    fun hasEnoughDownloadSpace(availableBytes: Long, expectedSizeBytes: Long): Boolean =
        availableBytes >= requiredDownloadBytes(expectedSizeBytes)

    private fun startVerifiedDownloadAndInstall(
        activity: Activity,
        scope: CoroutineScope,
        manifest: UpdateManifest
    ) {
        if (!isAllowedApkUrl(manifest.apkUrl)) {
            Toast.makeText(activity, "Download blocked: invalid host", Toast.LENGTH_SHORT).show()
            return
        }

        val safeVersion = sanitizeVersionNameForFilename(manifest.versionName)
        val updatesDir = File(activity.cacheDir, UpdateConfig.UPDATES_CACHE_SUBDIR).apply { mkdirs() }
        val targetFile = File(updatesDir, "DaoTV-v${safeVersion}-vc${manifest.versionCode}.apk")

        val availableBytes = runCatching { android.os.StatFs(updatesDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
        val requiredBytes = requiredDownloadBytes(manifest.sizeBytes)
        if (!hasEnoughDownloadSpace(availableBytes, manifest.sizeBytes)) {
            val availMb = availableBytes / (1024L * 1024L)
            val reqMb = (requiredBytes + (1024L * 1024L) - 1L) / (1024L * 1024L)
            Toast.makeText(
                activity,
                "Not enough storage to download update (${availMb} MB available, ${reqMb} MB required)",
                Toast.LENGTH_LONG
            ).show()
            return
        }

        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val progressLayout = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(16))
        }
        val tvPct = TextView(activity).apply {
            text = "Preparing update..."
            textSize = 15f
        }
        val progressBar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        progressLayout.addView(tvPct)
        progressLayout.addView(progressBar)

        val progressDialog = AlertDialog.Builder(activity)
            .setTitle("Downloading DaoTV v${manifest.versionName}")
            .setView(progressLayout)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ ->
                activeDownloadCall?.cancel()
                activeDownloadJob?.cancel()
            }
            .create()
        progressDialog.show()

        activeDownloadCall?.cancel()
        activeDownloadJob?.cancel()
        activeDownloadJob = scope.launch(Dispatchers.IO) {
            // Off-Main-thread reuse check for already-verified cached APK
            if (targetFile.exists() && verifyAllThree(activity.applicationContext, targetFile, manifest).first) {
                withContext(Dispatchers.Main) {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        launchInstallerWithPermissionFlow(activity, targetFile, manifest)
                    }
                }
                return@launch
            }

            withContext(Dispatchers.Main) {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    tvPct.text = "Downloading... 0%"
                }
            }

            val partFile = File(updatesDir, "${targetFile.name}.part")
            runCatching { partFile.delete() }
            val maxAllowedBytes = if (manifest.sizeBytes > 0L) {
                manifest.sizeBytes + UpdateConfig.SIZE_TOLERANCE_BYTES
            } else {
                50L * 1024L * 1024L
            }

            try {
                var currentUrl = manifest.apkUrl
                var downloaded = false
                for (hop in 0..MAX_REDIRECT_HOPS) {
                    coroutineContext.ensureActive()
                    if (!isAllowedApkUrl(currentUrl)) {
                        throw IOException("Rejected redirect host")
                    }
                    val parsed = currentUrl.toHttpUrlOrNull() ?: throw IOException("Invalid download URL")
                    val req = Request.Builder()
                        .url(parsed)
                        .header("User-Agent", "DaoTV/${BuildConfig.VERSION_NAME}")
                        .build()
                    val call = downloadClient.newCall(req)
                    activeDownloadCall = call
                    call.execute().use { resp ->
                        if (resp.code in 300..399) {
                            val loc = resp.header("Location") ?: throw IOException("Redirect missing Location")
                            currentUrl = parsed.resolve(loc)?.toString() ?: throw IOException("Invalid redirect")
                            return@use
                        }
                        if (!resp.isSuccessful) {
                            throw IOException("HTTP ${resp.code}")
                        }
                        val body = resp.body ?: throw IOException("Empty response body")
                        val totalBytes = if (manifest.sizeBytes > 0L) manifest.sizeBytes else body.contentLength()
                        FileOutputStream(partFile).use { out ->
                            body.byteStream().use { input ->
                                val buf = ByteArray(16 * 1024)
                                var written = 0L
                                var lastPct = -1
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val r = input.read(buf)
                                    if (r <= 0) break
                                    written += r
                                    if (written > maxAllowedBytes) {
                                        throw IOException("Exceeded size limit")
                                    }
                                    out.write(buf, 0, r)
                                    if (totalBytes > 0L) {
                                        val pct = ((written * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                        if (pct != lastPct) {
                                            lastPct = pct
                                            withContext(Dispatchers.Main) {
                                                if (!activity.isFinishing && !activity.isDestroyed) {
                                                    progressBar.progress = pct
                                                    tvPct.text = "Downloading... $pct%"
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        downloaded = true
                    }
                    if (downloaded) break
                }
                if (!downloaded) throw IOException("Too many redirects")

                if (targetFile.exists()) targetFile.delete()
                if (!partFile.renameTo(targetFile)) {
                    throw IOException("Failed to finalize downloaded file")
                }

                val (ok, failReason) = verifyAllThree(activity.applicationContext, targetFile, manifest)
                withContext(Dispatchers.Main) {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    if (activity.isFinishing || activity.isDestroyed) return@withContext
                    if (!ok) {
                        runCatching { targetFile.delete() }
                        Log.w(TAG, "Update verification failed: $failReason")
                        AlertDialog.Builder(activity)
                            .setTitle("Download corrupted — try again")
                            .setMessage("The downloaded update failed integrity verification and was deleted.")
                            .setPositiveButton("OK", null)
                            .show()
                    } else {
                        launchInstallerWithPermissionFlow(activity, targetFile, manifest)
                    }
                }
            } catch (_: CancellationException) {
                runCatching { partFile.delete() }
                withContext(Dispatchers.Main) {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                }
            } catch (e: Exception) {
                runCatching { partFile.delete() }
                runCatching { targetFile.delete() }
                withContext(Dispatchers.Main) {
                    if (progressDialog.isShowing) progressDialog.dismiss()
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        AlertDialog.Builder(activity)
                            .setTitle("Download corrupted — try again")
                            .setMessage("Unable to download the update (${e.message ?: "network error"}). Please try again.")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
            } finally {
                activeDownloadCall = null
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun verifyAllThree(
        context: Context,
        file: File,
        manifest: UpdateManifest
    ): Pair<Boolean, String?> {
        val (sizeAndShaOk, reason) = verifySizeAndSha256(file, manifest.sizeBytes, manifest.sha256)
        if (!sizeAndShaOk) return false to reason

        val pkgInfo = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageArchiveInfo(
                    file.absolutePath,
                    PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
            }
        } catch (_: Exception) {
            null
        } ?: return false to "Unreadable APK archive"

        val archivePkg = pkgInfo.packageName
        val archiveVc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo.longVersionCode
        } else {
            pkgInfo.versionCode.toLong()
        }
        if (archivePkg != UpdateConfig.EXPECTED_PACKAGE_NAME || archiveVc != manifest.versionCode.toLong()) {
            return false to "Package/version mismatch ($archivePkg vc=$archiveVc)"
        }
        if (!verifyArchiveSignerMatchesInstalled(context, file)) {
            return false to "Signing certificate mismatch"
        }
        return true to null
    }

    private fun extractCertSha256Set(pkgInfo: android.content.pm.PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pkgInfo.signingInfo ?: return emptySet()
            if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures
        } ?: return emptySet()
        val md = java.security.MessageDigest.getInstance("SHA-256")
        return sigs.map { sig ->
            md.digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    private fun verifyArchiveSignerMatchesInstalled(context: Context, file: File): Boolean {
        return runCatching {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val installed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, flags)
            }
            val archive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(file.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(file.absolutePath, flags)
            } ?: return false
            val installedCerts = extractCertSha256Set(installed)
            val archiveCerts = extractCertSha256Set(archive)
            installedCerts.isNotEmpty() && archiveCerts.isNotEmpty() && installedCerts == archiveCerts
        }.getOrDefault(false)
    }

    // --- Step 4: Native Install Handoff ---

    private fun launchInstallerWithPermissionFlow(
        activity: Activity,
        apkFile: File,
        manifest: UpdateManifest
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            val downloaderLine = if (manifest.downloaderCode.isNotBlank()) {
                "\n\nDownloader Code fallback: ${manifest.downloaderCode}"
            } else ""
            AlertDialog.Builder(activity)
                .setTitle("Allow DaoTV to install updates")
                .setMessage(
                    "One-time Android setting: enable \"Install unknown apps\" for DaoTV so updates can be installed.$downloaderLine"
                )
                .setPositiveButton("Open Settings") { _, _ ->
                    pendingInstallApk = apkFile to manifest
                    try {
                        val settingsIntent = Intent(
                            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:${activity.packageName}")
                        )
                        activity.startActivity(settingsIntent)
                    } catch (_: ActivityNotFoundException) {
                        pendingInstallApk = null
                        AlertDialog.Builder(activity)
                            .setTitle("Setting unavailable on this TV")
                            .setMessage(
                                "This device does not expose the Install Unknown Apps screen directly. " +
                                    "Please enable unknown app installs for DaoTV in System Settings → Security & Restrictions.$downloaderLine"
                            )
                            .setPositiveButton("OK", null)
                            .show()
                    }
                }
                .setNegativeButton("Later") { _, _ -> pendingInstallApk = null }
                .show()
            return
        }

        launchInstallerIntentOnly(activity, apkFile, manifest)
    }

    private fun launchInstallerIntentOnly(
        activity: Activity,
        apkFile: File,
        manifest: UpdateManifest
    ) {
        try {
            val authority = "${activity.packageName}.fileprovider"
            val contentUri = FileProvider.getUriForFile(activity, authority, apkFile)
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            activity.startActivity(installIntent)
        } catch (e: Exception) {
            AlertDialog.Builder(activity)
                .setTitle("Unable to open installer")
                .setMessage("The verified APK is saved in app cache, but the installer could not launch (${e.message ?: "error"}).")
                .setPositiveButton("OK", null)
                .show()
        }
    }
}
