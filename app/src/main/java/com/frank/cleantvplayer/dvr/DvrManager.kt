package com.frank.cleantvplayer.dvr

import android.content.Context
import com.frank.cleantvplayer.data.DvrRecording
import com.google.gson.Gson
import java.io.File

object DvrManager {
    private val gson = Gson()

    fun getRecordings(context: Context): List<DvrRecording> {
        val dvrDir = context.getExternalFilesDir("DVR") ?: File(context.filesDir, "DVR")
        if (!dvrDir.exists()) return emptyList()

        val list = mutableListOf<DvrRecording>()
        val files = dvrDir.listFiles() ?: return emptyList()

        // Read all JSON metadata files
        files.filter { it.extension.equals("json", ignoreCase = true) }.forEach { jsonFile ->
            try {
                val record = gson.fromJson(jsonFile.readText(), DvrRecording::class.java)
                val mediaFile = File(record.filePath)
                if (mediaFile.exists()) {
                    list.add(record)
                } else {
                    // Remove orphan metadata
                    jsonFile.delete()
                }
            } catch (e: Exception) {
                // Skip invalid JSON
            }
        }

        return list.sortedByDescending { it.timestamp }
    }

    fun deleteRecording(recording: DvrRecording): Boolean {
        var success = true
        val mediaFile = File(recording.filePath)
        if (mediaFile.exists()) {
            success = mediaFile.delete() && success
        }
        recording.metaFilePath?.let {
            val metaFile = File(it)
            if (metaFile.exists()) {
                success = metaFile.delete() && success
            }
        }
        return success
    }
}
