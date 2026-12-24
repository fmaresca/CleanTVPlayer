package com.frank.cleantvplayer.util

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.core.content.ContextCompat
import com.frank.cleantvplayer.BuildConfig
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.ui.search.VoiceSearchHelper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Step 4 (vc100): In-app "Report Bugs" dialog delivering redacted plain-text reports
 * to Frank (@fmaresca58) via pinned Telegram deep link (typed or system voice recognizer).
 * Features: StateListDrawable gold TV focus rings, custom single-choice picker, explicit
 * nextFocusUp/Down chain, live redacted payload preview with n/1500 counter, and hijack-proof routing.
 * ZERO new permissions (no RECORD_AUDIO, no SpeechRecognizer), ZERO bot tokens, ZERO phone numbers.
 */
object BugReportHelper {
    const val MENU_LABEL = "Report Bugs"
    const val TELEGRAM_HANDLE = "fmaresca58"
    const val TELEGRAM_BASE_URL = "https://t.me/$TELEGRAM_HANDLE"
    const val MAX_TELEGRAM_TEXT_CHARS = 1500
    const val MAX_BOT_MESSAGE_CHARS = 4096
    const val RATE_LIMIT_MAX = 5
    const val RATE_LIMIT_WINDOW_MS = 60L * 60L * 1000L
    const val CLIPBOARD_LABEL = "DaoTV Bug Report"
    const val TRUNCATION_NOTICE = "…[truncated — use Copy for full report]"
    private const val PREFS_NAME = "daotv_bug_report_prefs"
    private const val KEY_SEND_TIMESTAMPS = "send_timestamps_json"
    private const val KEY_PENDING_QUEUE = "pending_reports_json"
    private const val MAX_QUEUED_REPORTS = 10

    private val botHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    data class BotSendResult(
        val ok: Boolean,
        val statusCode: Int = 0,
        val errorLabel: String = ""
    )

    fun isBotConfigured(): Boolean {
        return BuildConfig.TELEGRAM_BOT_TOKEN.isNotBlank() &&
            BuildConfig.TELEGRAM_CHAT_ID.isNotBlank()
    }

    fun isRateLimited(timestamps: List<Long>, nowMs: Long = System.currentTimeMillis()): Boolean {
        val recentCount = timestamps.count { (nowMs - it) in 0L..RATE_LIMIT_WINDOW_MS }
        return recentCount >= RATE_LIMIT_MAX
    }

    fun pruneTimestamps(timestamps: List<Long>, nowMs: Long = System.currentTimeMillis()): List<Long> {
        return timestamps.filter { (nowMs - it) in 0L..RATE_LIMIT_WINDOW_MS }.takeLast(RATE_LIMIT_MAX)
    }

    private fun loadSendTimestamps(context: Context): List<Long> {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SEND_TIMESTAMPS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getLong(it) }
        }.getOrDefault(emptyList())
    }

    private fun recordSendTimestamp(context: Context, nowMs: Long = System.currentTimeMillis()) {
        val updated = pruneTimestamps(loadSendTimestamps(context) + nowMs, nowMs)
        val arr = JSONArray()
        updated.forEach { arr.put(it) }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SEND_TIMESTAMPS, arr.toString())
            .apply()
    }

    fun getPendingQueueCount(context: Context): Int {
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PENDING_QUEUE, null) ?: return 0
        return runCatching { JSONArray(raw).length() }.getOrDefault(0)
    }

    private fun enqueuePendingReport(context: Context, redactedPayload: String): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cleanPayload = AppVersionHelper.sanitizeDiagnosticsForClipboard(redactedPayload)
        val arr = runCatching {
            JSONArray(prefs.getString(KEY_PENDING_QUEUE, "[]"))
        }.getOrDefault(JSONArray())
        // Step 8.3 (vc102): Prevent duplicate enqueue of the same report payload.
        for (i in 0 until arr.length()) {
            if (arr.optString(i) == cleanPayload) return false
        }
        val cappedOut = arr.length() >= MAX_QUEUED_REPORTS
        val trimmed = JSONArray()
        val startIdx = (arr.length() - (MAX_QUEUED_REPORTS - 1)).coerceAtLeast(0)
        for (i in startIdx until arr.length()) {
            trimmed.put(arr.getString(i))
        }
        trimmed.put(cleanPayload)
        prefs.edit().putString(KEY_PENDING_QUEUE, trimmed.toString()).apply()
        return !cappedOut
    }

    private var networkCallbackRegistered = false

    fun registerAutoFlushOnReconnect(context: Context) {
        if (networkCallbackRegistered) return
        val appCtx = context.applicationContext
        val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return
        runCatching {
            cm.registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) {
                    flushPendingReports(appCtx)
                }
            })
            networkCallbackRegistered = true
        }
    }

    fun sendViaBotApi(
        botToken: String,
        chatId: String,
        redactedPayload: String,
        client: OkHttpClient = botHttpClient
    ): BotSendResult {
        if (botToken.isBlank() || chatId.isBlank()) {
            return BotSendResult(ok = false, statusCode = 0, errorLabel = "not_configured")
        }
        val safeText = redactedPayload.take(MAX_BOT_MESSAGE_CHARS)
        val jsonBody = JSONObject()
            .put("chat_id", chatId.trim())
            .put("text", safeText)
            .put("disable_web_page_preview", true)
            .toString()
        val url = "https://api.telegram.org/bot${botToken.trim()}/sendMessage"
        val req = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        return try {
            client.newCall(req).execute().use { resp ->
                val code = resp.code
                val body = resp.body?.string().orEmpty()
                val jsonOk = runCatching { JSONObject(body).optBoolean("ok", false) }.getOrDefault(false)
                if (code == 200 && jsonOk) {
                    BotSendResult(ok = true, statusCode = code)
                } else {
                    BotSendResult(ok = false, statusCode = code, errorLabel = "http_$code")
                }
            }
        } catch (_: Exception) {
            BotSendResult(ok = false, statusCode = 0, errorLabel = "network_error")
        }
    }

    fun flushPendingReports(context: Context) {
        if (!isBotConfigured()) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_PENDING_QUEUE, null) ?: return
        val arr = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        if (arr.length() == 0) return
        val appCtx = context.applicationContext
        thread(name = "BugReportFlush") {
            val remaining = JSONArray()
            var sentAny = false
            for (i in 0 until arr.length()) {
                val payload = arr.optString(i)
                if (payload.isBlank()) continue
                // Step 8.3 (vc102): Enforce rolling 5/hr rate limit on queue flushes as well.
                if (isRateLimited(loadSendTimestamps(appCtx))) {
                    remaining.put(payload)
                    continue
                }
                val res = sendViaBotApi(BuildConfig.TELEGRAM_BOT_TOKEN, BuildConfig.TELEGRAM_CHAT_ID, payload)
                if (res.ok) {
                    recordSendTimestamp(appCtx)
                    sentAny = true
                } else {
                    remaining.put(payload)
                }
            }
            prefs.edit().putString(KEY_PENDING_QUEUE, remaining.toString()).apply()
            if (sentAny) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(appCtx, "Queued bug report sent", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    fun buildBotApiPayload(
        issueType: String,
        versionName: String,
        versionCode: Long,
        buildDate: String,
        deviceLabel: String,
        androidRelease: String,
        sdkInt: Int,
        formFactor: String,
        screenContext: String,
        userDescription: String,
        includeDiagnostics: Boolean,
        rawDiagnostics: String
    ): String {
        return buildRedactedPayload(
            issueType = issueType,
            versionName = versionName,
            versionCode = versionCode,
            buildDate = buildDate,
            deviceLabel = deviceLabel,
            androidRelease = androidRelease,
            sdkInt = sdkInt,
            formFactor = formFactor,
            screenContext = screenContext,
            userDescription = userDescription,
            includeDiagnostics = includeDiagnostics,
            rawDiagnostics = rawDiagnostics,
            maxCharsForDeepLink = MAX_BOT_MESSAGE_CHARS
        )
    }

    private val TELEGRAM_PACKAGES = listOf("org.telegram.messenger", "org.telegram.messenger.web")

    val ISSUE_TYPES: Array<String> = arrayOf(
        "Playback/buffering",
        "Live TV/EPG",
        "Search",
        "Movies/Series",
        "Subtitles/captions",
        "Favorites",
        "Update/install",
        "Other"
    )

    @Volatile
    private var pendingVoiceTarget: java.lang.ref.WeakReference<EditText>? = null

    fun clearPendingVoiceTarget() {
        pendingVoiceTarget?.clear()
        pendingVoiceTarget = null
    }

    fun hasPendingVoiceTarget(): Boolean = pendingVoiceTarget?.get() != null

    fun handleVoiceResult(result: androidx.activity.result.ActivityResult) {
        val spoken = VoiceSearchHelper.extractQuery(result) ?: return
        val target = pendingVoiceTarget?.get() ?: return
        val existing = target.text?.toString().orEmpty()
        val updated = if (existing.isBlank()) spoken else "${existing.trimEnd()} $spoken"
        target.setText(updated)
        target.setSelection(updated.length)
        target.requestFocus()
    }

    fun buildRedactedPayload(
        issueType: String,
        versionName: String,
        versionCode: Long,
        buildDate: String,
        deviceLabel: String,
        androidRelease: String,
        sdkInt: Int,
        formFactor: String,
        screenContext: String,
        userDescription: String,
        includeDiagnostics: Boolean,
        rawDiagnostics: String,
        maxCharsForDeepLink: Int? = null
    ): String {
        val header = buildString {
            appendLine("DaoTV bug report")
            appendLine("Type: $issueType")
            appendLine("App: DaoTV v$versionName (vc$versionCode), build $buildDate")
            appendLine("Device: $deviceLabel, Android $androidRelease (SDK $sdkInt), $formFactor")
            appendLine("Screen: ${screenContext.ifBlank { "Options & Settings" }}")
            appendLine()
            val cleanDesc = userDescription.trim()
            if (cleanDesc.isNotEmpty()) {
                append(cleanDesc)
            } else {
                append("(no description)")
            }
        }

        val fullRaw = if (includeDiagnostics && rawDiagnostics.isNotBlank()) {
            "$header\n\nDiagnostics (redacted):\n$rawDiagnostics"
        } else {
            header
        }

        val redactedFull = AppVersionHelper.sanitizeDiagnosticsForClipboard(fullRaw)
        if (maxCharsForDeepLink == null || redactedFull.length <= maxCharsForDeepLink) {
            return redactedFull
        }

        val redactedHeader = AppVersionHelper.sanitizeDiagnosticsForClipboard(header)
        if (!includeDiagnostics || redactedHeader.length + 40 >= maxCharsForDeepLink) {
            return redactedHeader.take((maxCharsForDeepLink - TRUNCATION_NOTICE.length).coerceAtLeast(0)) +
                TRUNCATION_NOTICE
        }
        val prefix = "$redactedHeader\n\nDiagnostics (redacted):\n"
        val remaining = (maxCharsForDeepLink - prefix.length - TRUNCATION_NOTICE.length).coerceAtLeast(0)
        val redactedDiag = AppVersionHelper.sanitizeDiagnosticsForClipboard(rawDiagnostics)
        return prefix + redactedDiag.take(remaining) + TRUNCATION_NOTICE
    }

    fun buildTelegramUri(redactedPayload: String): Uri {
        return Uri.parse(TELEGRAM_BASE_URL)
            .buildUpon()
            .appendQueryParameter("text", redactedPayload)
            .build()
    }

    private fun resolveInstalledTelegramPackage(context: Context): String? {
        val pm = context.packageManager
        for (pkg in TELEGRAM_PACKAGES) {
            val probe = Intent(Intent.ACTION_VIEW, Uri.parse("$TELEGRAM_BASE_URL?text=hi")).apply {
                setPackage(pkg)
            }
            if (probe.resolveActivity(pm) != null) return pkg
        }
        return null
    }

    private fun buildFocusDrawable(
        density: Float,
        unfocusedFillHex: String,
        focusedFillHex: String = "#24365E",
        goldHex: String = "#E9BE4F",
        cornerDp: Float = 6f
    ): StateListDrawable {
        fun dp(v: Int) = (v * density).toInt()
        val focused = GradientDrawable().apply {
            setColor(Color.parseColor(focusedFillHex))
            cornerRadius = cornerDp * density
            setStroke(dp(3), Color.parseColor(goldHex))
        }
        val unfocused = GradientDrawable().apply {
            setColor(Color.parseColor(unfocusedFillHex))
            cornerRadius = cornerDp * density
            setStroke(dp(1), Color.parseColor("#44FFFFFF"))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(android.R.attr.state_pressed), focused)
            addState(intArrayOf(), unfocused)
        }
    }

    fun showDialog(
        activity: Activity,
        screenContext: String,
        voiceLauncher: ActivityResultLauncher<Intent>?,
        diagnosticsProvider: () -> String
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()
        val isTv = DeviceModeManager.isTv(activity)
        val versionInfo = AppVersionHelper.getVersionInfo(activity)
        val deviceLabel = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val formFactor = if (isTv) "TV" else "Phone"

        var selectedTypeIdx = ISSUE_TYPES.lastIndex // default "Other"

        val idType = View.generateViewId()
        val idDesc = View.generateViewId()
        val idVoice = View.generateViewId()
        val idDiag = View.generateViewId()
        val idSend = View.generateViewId()
        val idCopy = View.generateViewId()
        val idCancel = View.generateViewId()

        val scroll = ScrollView(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(12))
            setBackgroundColor(Color.parseColor("#0B162C"))
        }
        scroll.addView(root)

        val btnType = Button(activity).apply {
            id = idType
            text = "Issue type: ${ISSUE_TYPES[selectedTypeIdx]}"
            isFocusable = true
            setTextColor(Color.WHITE)
            background = buildFocusDrawable(density, "#1B2B4B")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        root.addView(btnType)

        val etDesc = EditText(activity).apply {
            id = idDesc
            hint = "Describe what happened..."
            setHintTextColor(Color.parseColor("#90A4AE"))
            setTextColor(Color.WHITE)
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI
            isFocusable = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = buildFocusDrawable(density, "#14223B")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }
        root.addView(etDesc)

        val btnVoice = Button(activity).apply {
            id = idVoice
            text = "Voice: Describe the problem…"
            isFocusable = true
            setTextColor(Color.WHITE)
            background = buildFocusDrawable(density, "#1B2B4B")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        root.addView(btnVoice)

        val cbDiagnostics = CheckBox(activity).apply {
            id = idDiag
            text = "Include diagnostics (redacted)"
            isChecked = true
            setTextColor(Color.parseColor("#E0E6F0"))
            isFocusable = true
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = buildFocusDrawable(density, "#00000000")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        root.addView(cbDiagnostics)

        // Live redacted preview + n/1500 counter
        val tvPreviewHeader = TextView(activity).apply {
            setTextColor(ContextCompat.getColor(activity, R.color.accent_gold))
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(4), 0, dp(2))
        }
        root.addView(tvPreviewHeader)

        val tvPreview = TextView(activity).apply {
            setTextColor(Color.parseColor("#CFD8DC"))
            textSize = activity.resources.getDimension(R.dimen.daotv_text_caption) / activity.resources.displayMetrics.scaledDensity
            setPadding(dp(8), dp(6), dp(8), dp(6))
            isVerticalScrollBarEnabled = true
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#0F1D36"))
                cornerRadius = dp(4).toFloat()
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        root.addView(tvPreview)

        val tvStatus = TextView(activity).apply {
            val pending = getPendingQueueCount(activity)
            text = when {
                isBotConfigured() && pending > 0 ->
                    "Direct report active • $pending queued report(s) waiting to send."
                isBotConfigured() ->
                    "Sends directly to Frank in-app (redacted)."
                else ->
                    "Direct bot not configured in this build — Copy or Telegram/email fallback available."
            }
            setTextColor(Color.parseColor("#E9BE4F"))
            textSize = 12f
            setPadding(0, dp(2), 0, dp(8))
        }
        root.addView(tvStatus)

        // Custom in-dialog button row with full TV focus control & keeps dialog open after send/copy
        val btnSend = Button(activity).apply {
            id = idSend
            text = if (isBotConfigured()) "Send Report" else "Send via Telegram"
            isFocusable = true
            setTextColor(Color.parseColor("#051F52"))
            background = buildFocusDrawable(density, "#E9BE4F", focusedFillHex = "#FFD54F", goldHex = "#E9BE4F")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val btnCopy = Button(activity).apply {
            id = idCopy
            text = "Copy report"
            isFocusable = true
            setTextColor(Color.WHITE)
            background = buildFocusDrawable(density, "#1B2B4B")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val idEmail = View.generateViewId()
        val btnEmail = Button(activity).apply {
            id = idEmail
            text = "Email report (fallback)"
            isFocusable = true
            setTextColor(Color.WHITE)
            background = buildFocusDrawable(density, "#1B2B4B")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6) }
        }
        val btnCancel = Button(activity).apply {
            id = idCancel
            text = "Cancel"
            isFocusable = true
            setTextColor(Color.WHITE)
            background = buildFocusDrawable(density, "#1B2B4B")
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(btnSend)
        root.addView(btnCopy)
        root.addView(btnEmail)
        root.addView(btnCancel)

        // Explicit D-pad focus chain: Issue -> Description -> Voice -> Diagnostics -> Send -> Copy -> Email -> Cancel
        btnType.nextFocusDownId = idDesc
        etDesc.nextFocusUpId = idType
        etDesc.nextFocusDownId = idVoice
        btnVoice.nextFocusUpId = idDesc
        btnVoice.nextFocusDownId = idDiag
        cbDiagnostics.nextFocusUpId = idVoice
        cbDiagnostics.nextFocusDownId = idSend
        btnSend.nextFocusUpId = idDiag
        btnSend.nextFocusDownId = idCopy
        btnCopy.nextFocusUpId = idSend
        btnCopy.nextFocusDownId = idEmail
        btnEmail.nextFocusUpId = idCopy
        btnEmail.nextFocusDownId = idCancel
        btnCancel.nextFocusUpId = idEmail
        btnCancel.nextFocusDownId = idType

        fun buildPayload(maxChars: Int?): String {
            return buildRedactedPayload(
                issueType = ISSUE_TYPES[selectedTypeIdx],
                versionName = versionInfo.versionName,
                versionCode = versionInfo.versionCode,
                buildDate = versionInfo.buildDate,
                deviceLabel = deviceLabel,
                androidRelease = Build.VERSION.RELEASE ?: "?",
                sdkInt = Build.VERSION.SDK_INT,
                formFactor = formFactor,
                screenContext = screenContext,
                userDescription = etDesc.text?.toString().orEmpty(),
                includeDiagnostics = cbDiagnostics.isChecked,
                rawDiagnostics = if (cbDiagnostics.isChecked) diagnosticsProvider() else "",
                maxCharsForDeepLink = maxChars
            )
        }

        fun refreshPreview() {
            val preview = buildPayload(maxChars = MAX_BOT_MESSAGE_CHARS)
            val isTruncated = preview.endsWith(TRUNCATION_NOTICE)
            val badge = if (isTruncated) " • truncated" else ""
            tvPreviewHeader.text = "Preview (${preview.length}/$MAX_BOT_MESSAGE_CHARS chars$badge)"
            tvPreview.text = preview
        }

        fun copyFullReport(toastMsg: String = "Bug report copied", statusMsg: String = "Copied to clipboard") {
            val fullPayload = buildPayload(maxChars = null)
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText(CLIPBOARD_LABEL, fullPayload))
            Toast.makeText(activity, toastMsg, Toast.LENGTH_SHORT).show()
            tvStatus.text = statusMsg
        }

        fun sendViaTelegram() {
            val fullPayload = buildPayload(maxChars = null)
            if (isBotConfigured()) {
                val timestamps = loadSendTimestamps(activity)
                if (isRateLimited(timestamps)) {
                    tvStatus.text = "Rate limit reached (max $RATE_LIMIT_MAX reports/hour). Use Copy instead."
                    Toast.makeText(activity, "Please wait before sending another report (max 5/hr)", Toast.LENGTH_SHORT).show()
                    return
                }
                val botPayload = buildBotApiPayload(
                    issueType = ISSUE_TYPES[selectedTypeIdx],
                    versionName = versionInfo.versionName,
                    versionCode = versionInfo.versionCode,
                    buildDate = versionInfo.buildDate,
                    deviceLabel = deviceLabel,
                    androidRelease = Build.VERSION.RELEASE ?: "?",
                    sdkInt = Build.VERSION.SDK_INT,
                    formFactor = formFactor,
                    screenContext = screenContext,
                    userDescription = etDesc.text?.toString().orEmpty(),
                    includeDiagnostics = cbDiagnostics.isChecked,
                    rawDiagnostics = if (cbDiagnostics.isChecked) diagnosticsProvider() else ""
                )
                btnSend.isEnabled = false
                tvStatus.text = "Sending report…"
                thread(name = "BugReportSend") {
                    val res = sendViaBotApi(BuildConfig.TELEGRAM_BOT_TOKEN, BuildConfig.TELEGRAM_CHAT_ID, botPayload)
                    if (res.ok) {
                        recordSendTimestamp(activity)
                        activity.runOnUiThread {
                            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                            btnSend.isEnabled = true
                            tvStatus.text = "Report sent — thank you!"
                            Toast.makeText(activity, "Bug report sent!", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        val enqueuedFresh = enqueuePendingReport(activity, botPayload)
                        activity.runOnUiThread {
                            if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                            btnSend.isEnabled = true
                            val queueNote = if (enqueuedFresh) {
                                "Saved to retry queue."
                            } else {
                                "Queue full/duplicate — tap Copy report below to save manually."
                            }
                            tvStatus.text = "Couldn't send now (${res.errorLabel}) — $queueNote Tap Copy report to share manually."
                            Toast.makeText(activity, "Send failed — tap Copy report or retry later", Toast.LENGTH_LONG).show()
                        }
                    }
                }
                return
            }

            val shortPayload = buildPayload(maxChars = MAX_TELEGRAM_TEXT_CHARS)
            val telegramPkg = resolveInstalledTelegramPackage(activity)
            if (telegramPkg != null) {
                Toast.makeText(activity, "Opening Telegram…", Toast.LENGTH_SHORT).show()
                val tgIntent = Intent(Intent.ACTION_VIEW, buildTelegramUri(shortPayload)).apply {
                    setPackage(telegramPkg)
                }
                try {
                    activity.startActivity(tgIntent)
                    tvStatus.text = "Opened Telegram — tap Send there"
                    return
                } catch (_: ActivityNotFoundException) {
                } catch (_: SecurityException) {
                }
            }

            // Never launch an unpinned https:// ACTION_VIEW that a browser could hijack
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, "DaoTV Bug Report")
                putExtra(Intent.EXTRA_TEXT, fullPayload)
            }
            val shareHandlers = activity.packageManager.queryIntentActivities(sendIntent, 0)
            if (shareHandlers.isNotEmpty()) {
                try {
                    activity.startActivity(Intent.createChooser(sendIntent, "Send bug report to Frank"))
                    tvStatus.text = "Bot not configured — opened share chooser"
                    return
                } catch (_: ActivityNotFoundException) {
                } catch (_: SecurityException) {
                }
            }

            copyFullReport(
                toastMsg = "Report copied — paste it to Frank",
                statusMsg = "Full report copied to clipboard"
            )
        }

        // Custom single-choice picker (distinct focus vs checked)
        btnType.setOnClickListener {
            val pickerRoot = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(16), dp(12), dp(16), dp(12))
                setBackgroundColor(Color.parseColor("#0B162C"))
            }
            val pickerScroll = ScrollView(activity).apply { addView(pickerRoot) }
            val pickerDlg = AlertDialog.Builder(activity)
                .setTitle("Select Issue Type")
                .setView(pickerScroll)
                .setNegativeButton("Cancel", null)
                .create()
            pickerDlg.setOnDismissListener { btnType.post { btnType.requestFocus() } }

            var initialFocusRow: View? = null
            ISSUE_TYPES.forEachIndexed { idx, label ->
                val isChecked = idx == selectedTypeIdx
                val row = TextView(activity).apply {
                    text = if (isChecked) "● ✓ $label" else "○  $label"
                    textSize = 15f
                    setTypeface(null, if (isChecked) Typeface.BOLD else Typeface.NORMAL)
                    setTextColor(if (isChecked) Color.parseColor("#E9BE4F") else Color.WHITE)
                    isFocusable = true
                    isClickable = true
                    setPadding(dp(14), dp(12), dp(14), dp(12))
                    background = buildFocusDrawable(
                        density,
                        if (isChecked) "#1B2E52" else "#12203A"
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(6) }
                    setOnClickListener {
                        selectedTypeIdx = idx
                        btnType.text = "Issue type: ${ISSUE_TYPES[selectedTypeIdx]}"
                        refreshPreview()
                        pickerDlg.dismiss()
                    }
                }
                if (isChecked) initialFocusRow = row
                pickerRoot.addView(row)
            }
            pickerDlg.show()
            initialFocusRow?.post { initialFocusRow?.requestFocus() }
        }

        btnVoice.setOnClickListener {
            if (voiceLauncher == null) {
                Toast.makeText(activity, "Voice search unavailable — type instead", Toast.LENGTH_SHORT).show()
                etDesc.requestFocus()
                return@setOnClickListener
            }
            val intent = VoiceSearchHelper.buildSpeechIntent(activity, "Describe the problem…")
            if (activity.packageManager.resolveActivity(intent, 0) == null) {
                Toast.makeText(activity, "Voice search unavailable — type instead", Toast.LENGTH_SHORT).show()
                etDesc.requestFocus()
                return@setOnClickListener
            }
            pendingVoiceTarget = java.lang.ref.WeakReference(etDesc)
            try {
                voiceLauncher.launch(intent)
            } catch (_: ActivityNotFoundException) {
                clearPendingVoiceTarget()
                Toast.makeText(activity, "Voice search unavailable — type instead", Toast.LENGTH_SHORT).show()
                etDesc.requestFocus()
            }
        }

        etDesc.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { refreshPreview() }
            override fun afterTextChanged(s: Editable?) {}
        })
        cbDiagnostics.setOnCheckedChangeListener { _, _ -> refreshPreview() }
        refreshPreview()

        val dlg = com.frank.cleantvplayer.ui.DialogManager.builder(activity)
            .setTitle(MENU_LABEL)
            .setView(scroll)
            .create()

        dlg.setOnDismissListener {
            clearPendingVoiceTarget()
        }

        btnSend.setOnClickListener {
            val descEmpty = etDesc.text?.toString()?.trim().isNullOrEmpty()
            val isDefaultType = ISSUE_TYPES[selectedTypeIdx] == "Other"
            if (descEmpty && isDefaultType) {
                AlertDialog.Builder(activity)
                    .setTitle("Add a description?")
                    .setMessage("Adding a brief description helps Frank fix this faster.")
                    .setPositiveButton("Send anyway") { _, _ -> sendViaTelegram() }
                    .setNegativeButton("Keep editing") { _, _ -> etDesc.requestFocus() }
                    .show()
            } else {
                sendViaTelegram()
            }
        }
        btnCopy.setOnClickListener { copyFullReport() }
        btnEmail.setOnClickListener {
            val fullPayload = buildPayload(maxChars = null)
            val mailIntent = Intent(Intent.ACTION_SENDTO).apply {
                data = Uri.parse("mailto:")
                putExtra(Intent.EXTRA_SUBJECT, "DaoTV Bug Report (${ISSUE_TYPES[selectedTypeIdx]})")
                putExtra(Intent.EXTRA_TEXT, fullPayload)
            }
            try {
                activity.startActivity(Intent.createChooser(mailIntent, "Email bug report"))
                tvStatus.text = "Opened email composer (redacted report)"
            } catch (_: Exception) {
                copyFullReport(
                    toastMsg = "No email app — report copied instead",
                    statusMsg = "No email app — full report copied to clipboard"
                )
            }
        }
        btnCancel.setOnClickListener { dlg.dismiss() }

        com.frank.cleantvplayer.ui.DialogManager.showSafely(activity, dlg)
        if (isTv) {
            btnType.post { btnType.requestFocus() }
        } else {
            etDesc.post { etDesc.requestFocus() }
        }
    }
}
