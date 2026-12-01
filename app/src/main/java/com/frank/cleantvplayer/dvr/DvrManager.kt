package com.frank.cleantvplayer.dvr

import android.content.Context
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.PlaybackPositionRepository
import com.google.gson.Gson
import java.io.File

object DvrManager {
    private val gson = Gson()

    fun getRecordings(context: Context): List<DvrRecording> {
        val dvrDir = context.getExternalFilesDir("DVR") ?: File(context.filesDir, "DVR")
        if (!dvrDir.exists()) return emptyList()

        val list = mutableListOf<DvrRecording>()
        val files = dvrDir.listFiles() ?: return emptyList()

        files.filter { it.extension.equals("json", ignoreCase = true) }.forEach { jsonFile ->
            try {
                val record = gson.fromJson(jsonFile.readText(), DvrRecording::class.java)
                val mediaFile = File(record.filePath)
                if (mediaFile.exists() && mediaFile.length() > 0) {
                    list.add(record)
                } else {
                    jsonFile.delete()
                }
            } catch (_: Exception) {
                // Skip invalid JSON
            }
        }

        return list.sortedByDescending { it.timestamp }
    }

    fun deleteRecording(recording: DvrRecording, context: Context? = null): Boolean {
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
        recording.subtitlePath?.let {
            val subFile = File(it)
            if (subFile.exists()) {
                subFile.delete()
            }
        }
        context?.let {
            PlaybackPositionRepository.getInstance(it).clearPosition(recording.id)
        }
        return success
    }
}
