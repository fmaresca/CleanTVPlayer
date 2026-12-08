package com.frank.cleantvplayer.subtitles

import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit

object ThaiSubtitleManager {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    interface SubtitleCallback {
        fun onSubtitleReady(uri: Uri, label: String, language: String, config: MediaItem.SubtitleConfiguration)
    }

    fun showImportDialog(
        context: Context,
        scope: CoroutineScope,
        videoTitle: String,
        callback: SubtitleCallback,
        onPickDocument: (() -> Unit)? = null
    ) {
        val options = arrayOf(
            "Scan Local Downloads (/sdcard/Download)",
            "Scan App Subtitles Directory",
            "Search Open-Source Thai Subtitles Online",
            "Cancel"
        )

        AlertDialog.Builder(context)
            .setTitle("Import Thai Subtitles")
            .setItems(options) { dialog, which ->
                when (which) {
                    0 -> scanLocalFolder(context, Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), callback, onPickDocument)
                    1 -> scanLocalFolder(context, context.getExternalFilesDir("Subtitles"), callback)
                    2 -> searchOnlineSubtitles(context, scope, videoTitle, callback)
                    else -> dialog.dismiss()
                }
            }
            .show()
    }

    private fun scanLocalFolder(
        context: Context,
        dir: File?,
        callback: SubtitleCallback,
        onPickDocument: (() -> Unit)? = null
    ) {
        if (dir == null || !dir.exists()) {
            if (onPickDocument != null) {
                onPickDocument()
            } else {
                Toast.makeText(context, "Directory not found", Toast.LENGTH_SHORT).show()
            }
            return
        }

        val listed = dir.listFiles { file ->
            val ext = file.extension.lowercase()
            ext == "srt" || ext == "vtt"
        }
        if (listed == null) {
            Toast.makeText(context, "Unable to read ${dir.name} (storage permission required)", Toast.LENGTH_SHORT).show()
            onPickDocument?.invoke()
            return
        }
        val subtitleFiles = listed

        if (subtitleFiles.isEmpty()) {
            Toast.makeText(context, "No .srt or .vtt subtitles found in ${dir.name}", Toast.LENGTH_SHORT).show()
            return
        }

        // Prioritize Thai subtitles first (e.g. .th.srt, _th., thai, tis-620)
        val sortedFiles = subtitleFiles.sortedWith(
            compareByDescending<File> { file ->
                val lower = file.name.lowercase()
                lower.contains(".th.") || lower.contains("_th.") || lower.contains("thai") || lower.contains("th-")
            }.thenBy { it.name.lowercase() }
        )

        val names = sortedFiles.map { file ->
            val lower = file.name.lowercase()
            if (lower.contains(".th.") || lower.contains("_th.") || lower.contains("thai")) {
                "★ [Thai] ${file.name}"
            } else {
                file.name
            }
        }.toTypedArray()

        AlertDialog.Builder(context)
            .setTitle("Select Subtitle File (Thai First)")
            .setItems(names) { _, index ->
                val selectedFile = sortedFiles[index]
                val utf8File = ensureThaiUtf8Encoding(context, selectedFile)
                val config = buildSubtitleConfiguration(utf8File, selectedFile.name, "th")
                callback.onSubtitleReady(Uri.fromFile(utf8File), selectedFile.name, "th", config)
            }
            .show()
    }

    private fun searchOnlineSubtitles(
        context: Context,
        scope: CoroutineScope,
        videoTitle: String,
        callback: SubtitleCallback
    ) {
        Toast.makeText(context, "Searching open-source subtitles for: $videoTitle", Toast.LENGTH_SHORT).show()
        scope.launch(Dispatchers.IO) {
            try {
                // Query public open-source subtitle indexer endpoint (SubDL/OpenSubtitles compatible)
                val encodedTitle = java.net.URLEncoder.encode(videoTitle, "UTF-8")
                val searchUrl = "https://api.subdl.com/api/v1/subtitles?film_name=$encodedTitle&type=movie&languages=th"

                val request = Request.Builder()
                    .url(searchUrl)
                    .header("User-Agent", "CleanTVPlayer/1.0 (Android TV)")
                    .build()

                val subtitleOptions = mutableListOf<Pair<String, String>>()
                httpClient.newCall(request).execute().use { response ->
                    if (response.isSuccessful) {
                        val body = response.body?.string() ?: ""
                        // Parse subtitle entries
                        val regex = Regex(""""url":"([^"]+)","lang":"th","release_name":"([^"]+)"""")
                        for (match in regex.findAll(body)) {
                            val downloadUrl = match.groupValues[1]
                            val releaseName = match.groupValues[2]
                            subtitleOptions.add(Pair(releaseName, downloadUrl))
                        }
                    }
                }

                withContext(Dispatchers.Main) {
                    if (subtitleOptions.isEmpty()) {
                        Toast.makeText(context, "No online Thai subtitles found for '$videoTitle'", Toast.LENGTH_LONG).show()
                    } else {
                        // Prioritize subtitles explicitly indicating Thai
                        val sortedOptions = subtitleOptions.sortedWith(
                            compareByDescending<Pair<String, String>> {
                                it.first.lowercase().contains("thai") || it.first.lowercase().contains("th")
                            }.thenBy { it.first.lowercase() }
                        )

                        val displayNames = sortedOptions.map { "★ [Thai] ${it.first}" }.toTypedArray()
                        AlertDialog.Builder(context)
                            .setTitle("Select Thai Subtitle Result")
                            .setItems(displayNames) { _, index ->
                                val selected = sortedOptions[index]
                                downloadSubtitle(context, scope, selected.second, selected.first, callback)
                            }
                            .show()
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Online search error: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun downloadSubtitle(
        context: Context,
        scope: CoroutineScope,
        downloadUrl: String,
        label: String,
        callback: SubtitleCallback
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                val subDir = context.getExternalFilesDir("Subtitles") ?: context.filesDir
                if (!subDir.exists()) subDir.mkdirs()

                val targetFile = File(subDir, "${label.replace(Regex("[^a-zA-Z0-9.-]"), "_")}.srt")
                val request = Request.Builder().url(downloadUrl).build()

                httpClient.newCall(request).execute().use { resp ->
                    resp.body?.byteStream()?.use { input ->
                        targetFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                }

                val utf8File = ensureThaiUtf8Encoding(context, targetFile)
                withContext(Dispatchers.Main) {
                    val config = buildSubtitleConfiguration(utf8File, label, "th")
                    callback.onSubtitleReady(Uri.fromFile(utf8File), label, "th", config)
                    Toast.makeText(context, "Loaded Thai Subtitle: $label", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Download failed: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * Inspects byte stream for legacy Thai encoding (Windows-874 / TIS-620)
     * and re-encodes to UTF-8 so Thai glyphs render without mojibake.
     */
    fun ensureThaiUtf8Encoding(context: Context, file: File): File {
        return try {
            val bytes = file.readBytes()
            if (isLikelyTis620(bytes)) {
                val decodedText = String(bytes, Charset.forName("TIS-620"))
                val targetFile = File(file.parentFile, "utf8_${file.name}")
                targetFile.writeText(decodedText, Charsets.UTF_8)
                targetFile
            } else {
                file
            }
        } catch (e: Exception) {
            file
        }
    }

    private fun isLikelyTis620(bytes: ByteArray): Boolean {
        var thaiBytes = 0
        var utf8MultiBytes = 0
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (b in 0xA1..0xFB) {
                thaiBytes++
            }
            if ((b and 0xE0) == 0xC0 || (b and 0xF0) == 0xE0) {
                utf8MultiBytes++
            }
            i++
        }
        return thaiBytes > 10 && utf8MultiBytes < (thaiBytes / 3)
    }

    fun buildSubtitleConfiguration(file: File, label: String, language: String): MediaItem.SubtitleConfiguration {
        val mimeType = if (file.extension.equals("vtt", ignoreCase = true)) {
            MimeTypes.TEXT_VTT
        } else {
            MimeTypes.APPLICATION_SUBRIP
        }

        return MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
            .setMimeType(mimeType)
            .setLanguage(language)
            .setLabel(label)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
    }
}
