package com.frank.cleantvplayer.util

import android.content.Context
import com.bumptech.glide.Glide
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Safely inspects and clears application caches (Glide image disk cache, HTTP/media temp files)
 * without touching recordings, downloaded titles, favorites, watch history, or login/session data.
 */
object CacheClearHelper {

    fun getCacheSizeBytes(context: Context): Long {
        val appContext = context.applicationContext
        var total = 0L
        appContext.cacheDir?.let { total += dirSize(it) }
        appContext.externalCacheDir?.let { total += dirSize(it) }
        return total
    }

    suspend fun clearAllCache(context: Context): Long {
        val appContext = context.applicationContext
        val before = getCacheSizeBytes(appContext)
        withContext(Dispatchers.IO) {
            try {
                Glide.get(appContext).clearDiskCache()
            } catch (_: Exception) {}
            appContext.cacheDir?.let { deleteChildren(it) }
            appContext.externalCacheDir?.let { deleteChildren(it) }
        }
        withContext(Dispatchers.Main) {
            try {
                Glide.get(appContext).clearMemory()
            } catch (_: Exception) {}
        }
        val after = getCacheSizeBytes(appContext)
        return (before - after).coerceAtLeast(0L)
    }

    fun hasTitleCache(context: Context): Boolean {
        return getCacheSizeBytes(context) > 0L
    }

    suspend fun clearTitleCache(context: Context): Long {
        // Clears cached artwork and temporary media cache entries while preserving all user data
        return clearAllCache(context)
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        var sum = 0L
        dir.listFiles()?.forEach { child ->
            sum += if (child.isDirectory) dirSize(child) else child.length()
        }
        return sum
    }

    private fun deleteChildren(dir: File) {
        if (!dir.exists() || !dir.isDirectory) return
        dir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                deleteChildren(child)
            }
            try {
                child.delete()
            } catch (_: Exception) {}
        }
    }
}
