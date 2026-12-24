package com.frank.cleantvplayer.util

import android.content.Context
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Local-only crash capture (zero backend, zero API key, zero extra permissions).
 * Captures uncaught exceptions into app-private storage with all provider URLs, tokens,
 * and credentials scrubbed before write. Attached only when user taps Send in Report Bugs.
 */
object LocalCrashCapture {
    private const val CRASH_FILE_NAME = "last_crash_report.txt"
    private const val MAX_CRASH_BYTES = 8 * 1024
    private const val MAX_CRASH_FILES = 1
    private val isoFormatThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
    }

    @Volatile
    private var installed = false

    fun install(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val appCtx = context.applicationContext
            val previous = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                runCatching { saveCrash(appCtx, thread.name, throwable) }
                previous?.uncaughtException(thread, throwable)
            }
            installed = true
        }
    }

    fun formatAndScrubCrash(threadName: String, throwable: Throwable): String {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val ts = isoFormatThreadLocal.get()?.format(Date()).orEmpty()
        val raw = "CrashTime: $ts\nThread: $threadName\n${sw.toString().take(MAX_CRASH_BYTES)}"
        return AppVersionHelper.sanitizeDiagnosticsForClipboard(raw).take(MAX_CRASH_BYTES)
    }

    fun enforceRetention(filesDir: File) {
        runCatching {
            val crashFiles = filesDir.listFiles { f ->
                f.isFile && f.name.startsWith("last_crash_report") && f.name.endsWith(".txt")
            }?.sortedByDescending { it.lastModified() }.orEmpty()
            crashFiles.drop(MAX_CRASH_FILES).forEach { it.delete() }
        }
    }

    fun saveCrash(context: Context, threadName: String, throwable: Throwable) {
        val filesDir = context.applicationContext.filesDir
        enforceRetention(filesDir)
        val scrubbed = formatAndScrubCrash(threadName, throwable)
        val file = File(filesDir, CRASH_FILE_NAME)
        AtomicFileHelper.writeTextAtomic(file, scrubbed)
    }

    fun readLastCrash(context: Context): String? {
        val file = File(context.applicationContext.filesDir, CRASH_FILE_NAME)
        if (!file.exists()) return null
        return runCatching {
            file.readText(Charsets.UTF_8).take(MAX_CRASH_BYTES).takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun clearLastCrash(context: Context) {
        runCatching {
            File(context.applicationContext.filesDir, CRASH_FILE_NAME).delete()
        }
    }

    /**
     * Prompts user ONCE if a scrubbed local crash report exists (never auto-sends).
     * Offers consented export via the existing BugReport flow or clean dismissal.
     */
    fun maybePromptCrashReport(activity: android.app.Activity) {
        val crash = readLastCrash(activity) ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val preview = crash.take(1200)
        val scroll = android.widget.ScrollView(activity).apply {
            val tv = android.widget.TextView(activity).apply {
                text = preview
                textSize = 11f
                setTextColor(android.graphics.Color.WHITE)
                setPadding(32, 24, 32, 24)
            }
            addView(tv)
        }
        android.app.AlertDialog.Builder(activity)
            .setTitle("Previous Crash Report Found")
            .setView(scroll)
            .setPositiveButton("Report via Bug Tool") { _, _ ->
                clearLastCrash(activity)
                BugReportHelper.showDialog(
                    activity = activity,
                    screenContext = "CrashReport",
                    voiceLauncher = null,
                    diagnosticsProvider = { preview }
                )
            }
            .setNegativeButton("Dismiss") { _, _ ->
                clearLastCrash(activity)
            }
            .show()
    }
}
