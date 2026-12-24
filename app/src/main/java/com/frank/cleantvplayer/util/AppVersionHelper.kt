package com.frank.cleantvplayer.util

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import com.frank.cleantvplayer.BuildConfig

/**
 * Dynamic version & build-details helper.
 * Reads BuildConfig with PackageManager fallback (never hard-coded) and zero network calls.
 */
object AppVersionHelper {

    data class VersionInfo(
        val versionName: String,
        val versionCode: Long,
        val buildDate: String,
        val packageName: String
    )

    fun getVersionInfo(context: Context): VersionInfo {
        var name = BuildConfig.VERSION_NAME.takeIf { it.isNotBlank() }
        var code = BuildConfig.VERSION_CODE.toLong().takeIf { it > 0L }
        val pkgName = context.packageName.ifBlank { BuildConfig.APPLICATION_ID }

        if (name == null || code == null) {
            try {
                val pInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.getPackageInfo(
                        pkgName,
                        PackageManager.PackageInfoFlags.of(0)
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.getPackageInfo(pkgName, 0)
                }
                if (name == null) name = pInfo.versionName ?: "unknown"
                if (code == null) {
                    code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        pInfo.longVersionCode
                    } else {
                        @Suppress("DEPRECATION")
                        pInfo.versionCode.toLong()
                    }
                }
            } catch (_: Throwable) {
                if (name == null) name = "unknown"
                if (code == null) code = 0L
            }
        }

        val buildDate = BuildConfig.BUILD_DATE.ifBlank { "unknown" }
        return VersionInfo(
            versionName = name,
            versionCode = code,
            buildDate = buildDate,
            packageName = pkgName
        )
    }

    fun formatVersionLabel(context: Context): String {
        val info = getVersionInfo(context)
        return "DaoTV v${info.versionName} (vc${info.versionCode})"
    }

    fun formatBuildDetails(context: Context): String {
        val info = getVersionInfo(context)
        return buildString {
            appendLine("Version: v${info.versionName}")
            appendLine("Version Code: ${info.versionCode}")
            appendLine("Build Date: ${info.buildDate}")
            append("Package: ${info.packageName}")
        }
    }

    fun copyBuildDetails(context: Context) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val details = formatBuildDetails(context)
        cm.setPrimaryClip(ClipData.newPlainText("DaoTV Build Details", details))
        Toast.makeText(context, "Build details copied", Toast.LENGTH_SHORT).show()
    }

    fun showBuildDetailsDialog(context: Context, isPhone: Boolean = !DeviceModeManager.isTv(context)) {
        val details = formatBuildDetails(context)
        val builder = AlertDialog.Builder(context)
            .setTitle(formatVersionLabel(context))
            .setMessage(details)
            .setPositiveButton("OK", null)
        if (isPhone) {
            builder.setNeutralButton("Copy") { _, _ ->
                copyBuildDetails(context)
            }
        }
        builder.show()
    }

    /**
     * Redacts sensitive fields (provider base URLs, stream URLs, session/auth tokens, and API keys)
     * before copying diagnostics text to the clipboard.
     */
    fun sanitizeDiagnosticsForClipboard(rawText: String): String {
        return rawText
            .replace(Regex("(?im)^(Base URL:\\s*).*$"), "$1[redacted]")
            .replace(Regex("(?im)^(Session Token:\\s*).*$"), "$1[redacted]")
            .replace(Regex("(?i)\\bBearer\\s+[A-Za-z0-9._~+/=-]+"), "Bearer [redacted]")
            .replace(Regex("(?i)https?://[^\\s\"'<>]+"), "[redacted-url]")
            .replace(Regex("(?i)(api[_-]?key|token|auth|authorization|password|secret|username|user)(\\s*[:=]\\s*)([^&\\s\"',;]+)"), "$1$2[redacted]")
            .replace(Regex("(?i)\\b[A-Z0-9._%+-]+@[A-Z0-9.-]+\\.[A-Z]{2,}\\b"), "[redacted-email]")
            .replace(Regex("\\bAIza[0-9A-Za-z_-]{20,}\\b"), "[redacted-key]")
            .replace(Regex("\\bsk-[0-9A-Za-z_-]{20,}\\b"), "[redacted-key]")
            .replace(Regex("\\b[A-Za-z0-9]{32,}\\b"), "[redacted-secret]")
    }
}
