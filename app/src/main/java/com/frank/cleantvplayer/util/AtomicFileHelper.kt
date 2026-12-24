package com.frank.cleantvplayer.util

import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

object AtomicFileHelper {
    private const val TAG = "DaoTV_AtomicFile"

    data class JsonListLoadResult<T>(
        val items: List<T>,
        val quarantined: Boolean = false,
        val quarantinedFile: File? = null
    )

    @RequiresApi(Build.VERSION_CODES.O)
    internal object Api26NioHelper {
        fun tryMoveAtomic(src: File, dst: File): Boolean {
            return try {
                Files.move(
                    src.toPath(),
                    dst.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
                true
            } catch (e: Exception) {
                runCatching { Log.w(TAG, "ATOMIC_MOVE failed for ${dst.name}; falling back", e) }
                false
            }
        }

        fun moveReplace(src: File, dst: File) {
            Files.move(
                src.toPath(),
                dst.toPath(),
                StandardCopyOption.REPLACE_EXISTING
            )
        }
    }

    fun writeTextAtomic(file: File, content: String, sdkInt: Int = Build.VERSION.SDK_INT) {
        writeTextAtomicInternal(
            file = file,
            content = content,
            sdkInt = sdkInt,
            api26MoveFn = { src, dst -> Api26NioHelper.tryMoveAtomic(src, dst) },
            renameFn = { src, dst -> src.renameTo(dst) },
            copyFn = { src, dst -> copyAndSync(src, dst) }
        )
    }

    internal fun writeTextAtomicInternal(
        file: File,
        content: String,
        sdkInt: Int = Build.VERSION.SDK_INT,
        api26MoveFn: (File, File) -> Boolean = { src, dst -> Api26NioHelper.tryMoveAtomic(src, dst) },
        renameFn: (File, File) -> Boolean = { src, dst -> src.renameTo(dst) },
        copyFn: (File, File) -> Unit = { src, dst -> copyAndSync(src, dst) }
    ) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
        val tmp = File(parent, "${file.name}.tmp")
        val stage = File(parent, "${file.name}.stage")
        var succeeded = false
        try {
            FileOutputStream(tmp).use { fos ->
                fos.write(content.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }

            if (sdkInt >= Build.VERSION_CODES.O && api26MoveFn(tmp, file)) {
                succeeded = true
                return
            }

            // API 24-25 (and API >=26 fallback): POSIX renameTo on same filesystem
            if (renameFn(tmp, file)) {
                succeeded = true
                return
            }

            // Never truncate dst directly: copy tmp -> stage, sync, then renameTo(dst)
            copyFn(tmp, stage)
            if (!renameFn(stage, file)) {
                throw IOException("Failed to rename staging file ${stage.name} to ${file.name}")
            }
            succeeded = true
        } finally {
            if (stage.exists()) {
                runCatching { stage.delete() }
            }
            if (tmp.exists() && (succeeded || file.exists() || !tmp.exists())) {
                runCatching { tmp.delete() }
            }
        }
    }

    private fun copyAndSync(src: File, dst: File) {
        FileInputStream(src).use { input ->
            FileOutputStream(dst).use { output ->
                input.copyTo(output)
                output.flush()
                runCatching { output.fd.sync() }
            }
        }
    }

    fun <T> readJsonListWithRecovery(
        file: File,
        gson: Gson,
        clazz: Class<T>,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): JsonListLoadResult<T> = readJsonListWithRecoveryInternal(
        file = file,
        gson = gson,
        clazz = clazz,
        sdkInt = sdkInt,
        readTextFn = { it.readText(Charsets.UTF_8) }
    )

    internal fun <T> readJsonListWithRecoveryInternal(
        file: File,
        gson: Gson,
        clazz: Class<T>,
        sdkInt: Int = Build.VERSION.SDK_INT,
        readTextFn: (File) -> String = { it.readText(Charsets.UTF_8) }
    ): JsonListLoadResult<T> {
        if (!file.exists()) {
            return JsonListLoadResult(items = emptyList(), quarantined = false)
        }
        val raw = try {
            readTextFn(file)
        } catch (e: Exception) {
            // Transient IOException: do NOT quarantine file; suppress overwrite
            runCatching { Log.w(TAG, "Failed reading ${file.name}", e) }
            return JsonListLoadResult(items = emptyList(), quarantined = true, quarantinedFile = null)
        }
        if (raw.isBlank()) {
            return JsonListLoadResult(items = emptyList(), quarantined = false)
        }

        return try {
            val parsed = JsonParser.parseString(raw)
            if (!parsed.isJsonArray) {
                val bak = quarantineFile(file, sdkInt)
                return JsonListLoadResult(items = emptyList(), quarantined = true, quarantinedFile = bak)
            }
            val arr = parsed.asJsonArray
            val items = ArrayList<T>(arr.size())
            for (el in arr) {
                if (clazz != String::class.java && !el.isJsonObject) {
                    runCatching { Log.w(TAG, "Skipping non-object element in ${file.name}") }
                    continue
                }
                try {
                    val item = gson.fromJson(el, clazz)
                    if (item != null) {
                        items.add(item)
                    }
                } catch (e: Exception) {
                    runCatching { Log.w(TAG, "Skipping malformed element in ${file.name}", e) }
                }
            }
            JsonListLoadResult(items = items, quarantined = false)
        } catch (e: JsonParseException) {
            runCatching { Log.w(TAG, "Wholly unparseable JSON in ${file.name}; quarantining", e) }
            val bak = quarantineFile(file, sdkInt)
            JsonListLoadResult(items = emptyList(), quarantined = true, quarantinedFile = bak)
        } catch (e: IllegalStateException) {
            runCatching { Log.w(TAG, "Malformed JSON structure in ${file.name}; quarantining", e) }
            val bak = quarantineFile(file, sdkInt)
            JsonListLoadResult(items = emptyList(), quarantined = true, quarantinedFile = bak)
        } catch (e: ClassCastException) {
            runCatching { Log.w(TAG, "Structural JSON type mismatch in ${file.name}; quarantining", e) }
            val bak = quarantineFile(file, sdkInt)
            JsonListLoadResult(items = emptyList(), quarantined = true, quarantinedFile = bak)
        } catch (e: NumberFormatException) {
            runCatching { Log.w(TAG, "Malformed numeric field in ${file.name}; quarantining", e) }
            val bak = quarantineFile(file, sdkInt)
            JsonListLoadResult(items = emptyList(), quarantined = true, quarantinedFile = bak)
        } catch (e: UnsupportedOperationException) {
            runCatching { Log.w(TAG, "Unsupported JSON structure in ${file.name}; quarantining", e) }
            val bak = quarantineFile(file, sdkInt)
            JsonListLoadResult(items = emptyList(), quarantined = true, quarantinedFile = bak)
        } catch (e: IllegalArgumentException) {
            runCatching { Log.w(TAG, "Invalid JSON argument in ${file.name}; quarantining", e) }
            val bak = quarantineFile(file, sdkInt)
            JsonListLoadResult(items = emptyList(), quarantined = true, quarantinedFile = bak)
        } catch (e: Exception) {
            // Non-parse exception: do NOT quarantine file
            runCatching { Log.w(TAG, "Unexpected error loading ${file.name}", e) }
            JsonListLoadResult(items = emptyList(), quarantined = true, quarantinedFile = null)
        }
    }

    fun quarantineFile(file: File, sdkInt: Int = Build.VERSION.SDK_INT): File? {
        if (!file.exists()) return null
        val bak = File(file.parentFile, "${file.name}.bak-${System.currentTimeMillis()}")
        return try {
            if (sdkInt >= Build.VERSION_CODES.O) {
                try {
                    Api26NioHelper.moveReplace(file, bak)
                    return bak
                } catch (e: Exception) {
                    runCatching { Log.w(TAG, "API 26 quarantine move failed for ${file.name}; falling back", e) }
                }
            }
            if (file.renameTo(bak)) {
                bak
            } else {
                val stage = File(file.parentFile, "${bak.name}.stage")
                try {
                    copyAndSync(file, stage)
                    if (stage.renameTo(bak)) {
                        file.delete()
                        bak
                    } else {
                        null
                    }
                } finally {
                    if (stage.exists()) {
                        runCatching { stage.delete() }
                    }
                }
            }
        } catch (e: Exception) {
            runCatching { Log.w(TAG, "Failed to quarantine ${file.name}", e) }
            null
        }
    }
}
