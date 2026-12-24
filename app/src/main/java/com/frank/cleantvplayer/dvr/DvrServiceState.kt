package com.frank.cleantvplayer.dvr

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

object DvrServiceState {
    data class ActiveRecordingInfo(
        val recordingKey: String,
        val title: String,
        val channelName: String?,
        val startedAtMs: Long,
        val durationMs: Long,
        val bytesWritten: Long,
        val isDownload: Boolean,
        val statusText: String,
        val streamId: Int = -1,
        val filePath: String? = null
    )

    private val activeMap = ConcurrentHashMap<String, ActiveRecordingInfo>()
    private val _activeRecordings = MutableStateFlow<List<ActiveRecordingInfo>>(emptyList())
    val activeRecordings: StateFlow<List<ActiveRecordingInfo>> = _activeRecordings.asStateFlow()

    fun upsert(info: ActiveRecordingInfo) {
        activeMap[info.recordingKey] = info
        publish()
    }

    fun updateBytes(recordingKey: String, bytesWritten: Long, statusText: String? = null) {
        val current = activeMap[recordingKey] ?: return
        activeMap[recordingKey] = current.copy(
            bytesWritten = bytesWritten,
            statusText = statusText ?: current.statusText
        )
        publish()
    }

    fun setFilePath(recordingKey: String, filePath: String) {
        val current = activeMap[recordingKey] ?: return
        activeMap[recordingKey] = current.copy(filePath = filePath)
        publish()
    }

    fun remove(recordingKey: String) {
        activeMap.remove(recordingKey)
        publish()
    }

    fun clearAll() {
        activeMap.clear()
        publish()
    }

    fun getSnapshot(): List<ActiveRecordingInfo> = _activeRecordings.value

    fun findMatchingActive(title: String?, streamId: Int): ActiveRecordingInfo? {
        val snapshot = activeMap.values
        if (streamId > 0) {
            snapshot.firstOrNull { it.streamId == streamId }?.let { return it }
        }
        val norm = normalizeTitle(title)
        if (norm.isBlank()) return null
        return snapshot.firstOrNull { normalizeTitle(it.title) == norm }
    }

    private fun normalizeTitle(t: String?): String =
        t?.lowercase()?.replace(Regex("[^a-z0-9]"), "")?.trim().orEmpty()

    private fun publish() {
        _activeRecordings.value = activeMap.values.sortedBy { it.startedAtMs }
    }
}
