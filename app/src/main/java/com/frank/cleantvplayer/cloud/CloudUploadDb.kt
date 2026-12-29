package com.frank.cleantvplayer.cloud

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.frank.cleantvplayer.data.DvrRecording

enum class UploadStatus {
    QUEUED,
    UPLOADING,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class CloudUploadJob(
    val id: Long,
    val providerId: String,
    val recordingId: String,
    val title: String,
    val localPath: String,
    val sidecarPath: String?,
    val totalBytes: Long,
    val uploadedBytes: Long,
    val sha256: String?,
    val sessionUri: String?,
    val remoteFileId: String?,
    val remoteSidecarId: String?,
    val status: UploadStatus,
    val retryCount: Int,
    val nextRetryMs: Long,
    val failureReason: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long
) {
    override fun toString(): String =
        "CloudUploadJob(id=$id, providerId=$providerId, recordingId=$recordingId, title=$title, " +
            "uploadedBytes=$uploadedBytes/$totalBytes, sessionUri=${if (sessionUri.isNullOrBlank()) "null" else "[REDACTED]"}, " +
            "remoteFileId=$remoteFileId, status=$status, retryCount=$retryCount)"
}

data class CloudRecordingEntry(
    val providerId: String,
    val remoteFileId: String,
    val recordingId: String,
    val title: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val timestampMs: Long,
    val isLive: Boolean,
    val mediaType: String?,
    val channelName: String?,
    val quality: String?,
    val sha256: String?,
    val sidecarFileId: String?
)

/**
 * Lightweight zero-dependency SQLite persistence for the cloud upload queue
 * and cached cloud-only recordings index.
 */
class CloudUploadDb private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "daotv_cloud.db"
        private const val DB_VERSION = 1

        private const val TBL_QUEUE = "upload_queue"
        private const val TBL_CLOUD_RECS = "cloud_recordings"

        @Volatile
        private var instance: CloudUploadDb? = null

        fun getInstance(context: Context): CloudUploadDb =
            instance ?: synchronized(this) {
                instance ?: CloudUploadDb(context).also { instance = it }
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TBL_QUEUE (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                provider_id TEXT NOT NULL,
                recording_id TEXT NOT NULL UNIQUE,
                title TEXT NOT NULL,
                local_path TEXT NOT NULL,
                sidecar_path TEXT,
                total_bytes INTEGER NOT NULL DEFAULT 0,
                uploaded_bytes INTEGER NOT NULL DEFAULT 0,
                sha256 TEXT,
                session_uri TEXT,
                remote_file_id TEXT,
                remote_sidecar_id TEXT,
                status TEXT NOT NULL,
                retry_count INTEGER NOT NULL DEFAULT 0,
                next_retry_ms INTEGER NOT NULL DEFAULT 0,
                failure_reason TEXT,
                created_at_ms INTEGER NOT NULL,
                updated_at_ms INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TBL_CLOUD_RECS (
                remote_file_id TEXT PRIMARY KEY,
                provider_id TEXT NOT NULL,
                recording_id TEXT NOT NULL,
                title TEXT NOT NULL,
                size_bytes INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                timestamp_ms INTEGER NOT NULL DEFAULT 0,
                is_live INTEGER NOT NULL DEFAULT 0,
                media_type TEXT,
                channel_name TEXT,
                quality TEXT,
                sha256 TEXT,
                sidecar_file_id TEXT
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // v1 initial schema
    }

    fun enqueue(
        providerId: String,
        recordingId: String,
        title: String,
        localPath: String,
        sidecarPath: String?,
        totalBytes: Long,
        sha256: String?
    ): Long {
        val now = System.currentTimeMillis()
        val cv = ContentValues().apply {
            put("provider_id", providerId)
            put("recording_id", recordingId)
            put("title", title)
            put("local_path", localPath)
            put("sidecar_path", sidecarPath)
            put("total_bytes", totalBytes)
            put("uploaded_bytes", 0L)
            put("sha256", sha256)
            put("status", UploadStatus.QUEUED.name)
            put("retry_count", 0)
            put("next_retry_ms", 0L)
            putNull("failure_reason")
            put("created_at_ms", now)
            put("updated_at_ms", now)
        }
        return writableDatabase.insertWithOnConflict(TBL_QUEUE, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun getAllJobs(): List<CloudUploadJob> {
        val out = mutableListOf<CloudUploadJob>()
        readableDatabase.query(TBL_QUEUE, null, null, null, null, null, "created_at_ms DESC").use { c ->
            while (c.moveToNext()) out.add(c.toJob())
        }
        return out
    }

    fun getJobByRecordingId(recordingId: String): CloudUploadJob? {
        readableDatabase.query(
            TBL_QUEUE, null, "recording_id = ?", arrayOf(recordingId), null, null, null
        ).use { c ->
            return if (c.moveToFirst()) c.toJob() else null
        }
    }

    fun getJobById(id: Long): CloudUploadJob? {
        readableDatabase.query(
            TBL_QUEUE, null, "id = ?", arrayOf(id.toString()), null, null, null
        ).use { c ->
            return if (c.moveToFirst()) c.toJob() else null
        }
    }

    fun getNextEligibleJob(nowMs: Long = System.currentTimeMillis()): CloudUploadJob? {
        readableDatabase.query(
            TBL_QUEUE,
            null,
            "status IN (?, ?) AND next_retry_ms <= ?",
            arrayOf(UploadStatus.QUEUED.name, UploadStatus.UPLOADING.name, nowMs.toString()),
            null,
            null,
            "created_at_ms ASC",
            "1"
        ).use { c ->
            return if (c.moveToFirst()) c.toJob() else null
        }
    }

    fun hasPendingJobs(): Boolean {
        readableDatabase.rawQuery(
            "SELECT 1 FROM $TBL_QUEUE WHERE status IN (?, ?) LIMIT 1",
            arrayOf(UploadStatus.QUEUED.name, UploadStatus.UPLOADING.name)
        ).use { c ->
            return c.moveToFirst()
        }
    }

    fun hasQueuedOrUploadingJobs(): Boolean = hasPendingJobs()

    /** Reset stale UPLOADING rows left behind by process death / timeout / reboot back to QUEUED. */
    fun resetStaleUploadingToQueued(): Int {
        val cv = ContentValues().apply {
            put("status", UploadStatus.QUEUED.name)
            put("updated_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.update(
            TBL_QUEUE,
            cv,
            "status = ?",
            arrayOf(UploadStatus.UPLOADING.name)
        )
    }

    /** Earliest next_retry_ms among QUEUED jobs, or null if none remain. */
    fun getEarliestNextRetryMs(): Long? {
        readableDatabase.rawQuery(
            "SELECT MIN(next_retry_ms) FROM $TBL_QUEUE WHERE status = ?",
            arrayOf(UploadStatus.QUEUED.name)
        ).use { c ->
            return if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    }

    fun cancelPendingForProvider(providerId: String): Int {
        val cv = ContentValues().apply {
            put("status", UploadStatus.CANCELLED.name)
            putNull("session_uri")
            put("failure_reason", "Signed out")
            put("updated_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.update(
            TBL_QUEUE,
            cv,
            "provider_id = ? AND status IN (?, ?, ?)",
            arrayOf(providerId, UploadStatus.QUEUED.name, UploadStatus.UPLOADING.name, UploadStatus.PAUSED.name)
        )
    }

    /** Complete sign-out wipe: deletes ALL queue rows (including COMPLETED and FAILED) for the provider. */
    fun deleteAllJobsForProvider(providerId: String): Int =
        writableDatabase.delete(TBL_QUEUE, "provider_id = ?", arrayOf(providerId))

    /** CAS transition: updates status only if row is still in expectedStatus. */
    fun markStatusIfCurrent(id: Long, expectedStatus: UploadStatus, nextStatus: UploadStatus, reason: String? = null): Boolean {
        val cv = ContentValues().apply {
            put("status", nextStatus.name)
            if (reason != null) put("failure_reason", reason)
            put("updated_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.update(
            TBL_QUEUE,
            cv,
            "id = ? AND status = ?",
            arrayOf(id.toString(), expectedStatus.name)
        ) > 0
    }

    /** Reset job cleanly for retry after confirmed integrity cleanup (clears remote IDs, session_uri, offset=0). */
    fun resetForIntegrityRetry(id: Long, retryCount: Int, nextRetryMs: Long, reason: String): Boolean {
        val cv = ContentValues().apply {
            putNull("remote_file_id")
            putNull("remote_sidecar_id")
            putNull("session_uri")
            put("uploaded_bytes", 0L)
            put("status", UploadStatus.QUEUED.name)
            put("retry_count", retryCount)
            put("next_retry_ms", nextRetryMs)
            put("failure_reason", reason)
            put("updated_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.update(
            TBL_QUEUE,
            cv,
            "id = ? AND status IN (?, ?)",
            arrayOf(id.toString(), UploadStatus.QUEUED.name, UploadStatus.UPLOADING.name)
        ) > 0
    }

    fun deleteCloudRecordingsForProvider(providerId: String): Int =
        writableDatabase.delete(TBL_CLOUD_RECS, "provider_id = ?", arrayOf(providerId))

    /**
     * Persists upload progress with fail-closed AES-GCM encryption for session_uri.
     * Returns false if encryption fails so the caller aborts instead of storing plaintext.
     */
    fun updateProgress(id: Long, uploadedBytes: Long, sessionUri: String?, sha256: String? = null): Boolean {
        val providerId = getJobById(id)?.providerId ?: GoogleDriveProvider.providerId
        val encryptedUri = if (sessionUri != null) {
            CloudTokenStore.encryptString(providerId, sessionUri) ?: return false
        } else null
        val cv = ContentValues().apply {
            put("uploaded_bytes", uploadedBytes)
            if (encryptedUri != null) put("session_uri", encryptedUri)
            if (sha256 != null) put("sha256", sha256)
            put("status", UploadStatus.UPLOADING.name)
            putNull("failure_reason")
            put("updated_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.update(
            TBL_QUEUE,
            cv,
            "id = ? AND status IN (?, ?)",
            arrayOf(id.toString(), UploadStatus.QUEUED.name, UploadStatus.UPLOADING.name)
        ) > 0
    }

    /** CAS-guarded completion: returns false if Pause/Cancel/Sign-out already changed row state. */
    fun markCompleted(id: Long, totalBytes: Long, remoteFileId: String, remoteSidecarId: String?): Boolean {
        val cv = ContentValues().apply {
            put("uploaded_bytes", totalBytes)
            put("remote_file_id", remoteFileId)
            put("remote_sidecar_id", remoteSidecarId)
            putNull("session_uri")
            put("status", UploadStatus.COMPLETED.name)
            putNull("failure_reason")
            put("next_retry_ms", 0L)
            put("updated_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.update(
            TBL_QUEUE,
            cv,
            "id = ? AND status IN (?, ?)",
            arrayOf(id.toString(), UploadStatus.QUEUED.name, UploadStatus.UPLOADING.name)
        ) > 0
    }

    /** CAS-guarded retry transition: returns false if Pause/Cancel/Sign-out won the race. */
    fun markRetry(id: Long, retryCount: Int, nextRetryMs: Long, reason: String): Boolean {
        val cv = ContentValues().apply {
            put("status", UploadStatus.QUEUED.name)
            put("retry_count", retryCount)
            put("next_retry_ms", nextRetryMs)
            put("failure_reason", reason)
            put("updated_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.update(
            TBL_QUEUE,
            cv,
            "id = ? AND status IN (?, ?)",
            arrayOf(id.toString(), UploadStatus.QUEUED.name, UploadStatus.UPLOADING.name)
        ) > 0
    }

    fun markStatus(id: Long, status: UploadStatus, failureReason: String? = null, resetRetry: Boolean = false): Boolean {
        val cv = ContentValues().apply {
            put("status", status.name)
            if (failureReason != null) put("failure_reason", failureReason) else if (status == UploadStatus.QUEUED) putNull("failure_reason")
            if (resetRetry) {
                put("retry_count", 0)
                put("next_retry_ms", 0L)
            }
            put("updated_at_ms", System.currentTimeMillis())
        }
        // Terminal FAILED transitions from runner are guarded against overriding PAUSED/CANCELLED
        return if (status == UploadStatus.FAILED) {
            writableDatabase.update(
                TBL_QUEUE,
                cv,
                "id = ? AND status IN (?, ?)",
                arrayOf(id.toString(), UploadStatus.QUEUED.name, UploadStatus.UPLOADING.name)
            ) > 0
        } else {
            writableDatabase.update(TBL_QUEUE, cv, "id = ?", arrayOf(id.toString())) > 0
        }
    }

    fun resetSessionUri(id: Long): Boolean {
        val cv = ContentValues().apply {
            putNull("session_uri")
            put("uploaded_bytes", 0L)
            put("updated_at_ms", System.currentTimeMillis())
        }
        return writableDatabase.update(
            TBL_QUEUE,
            cv,
            "id = ? AND status IN (?, ?)",
            arrayOf(id.toString(), UploadStatus.QUEUED.name, UploadStatus.UPLOADING.name)
        ) > 0
    }

    fun deleteJobByRecordingId(recordingId: String) {
        writableDatabase.delete(TBL_QUEUE, "recording_id = ?", arrayOf(recordingId))
    }

    fun upsertCloudRecording(entry: CloudRecordingEntry) {
        val cv = ContentValues().apply {
            put("remote_file_id", entry.remoteFileId)
            put("provider_id", entry.providerId)
            put("recording_id", entry.recordingId)
            put("title", entry.title)
            put("size_bytes", entry.sizeBytes)
            put("duration_ms", entry.durationMs)
            put("timestamp_ms", entry.timestampMs)
            put("is_live", if (entry.isLive) 1 else 0)
            put("media_type", entry.mediaType)
            put("channel_name", entry.channelName)
            put("quality", entry.quality)
            put("sha256", entry.sha256)
            put("sidecar_file_id", entry.sidecarFileId)
        }
        writableDatabase.insertWithOnConflict(TBL_CLOUD_RECS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun replaceCloudRecordings(providerId: String, entries: List<CloudRecordingEntry>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete(TBL_CLOUD_RECS, "provider_id = ?", arrayOf(providerId))
            entries.forEach { entry ->
                val cv = ContentValues().apply {
                    put("remote_file_id", entry.remoteFileId)
                    put("provider_id", entry.providerId)
                    put("recording_id", entry.recordingId)
                    put("title", entry.title)
                    put("size_bytes", entry.sizeBytes)
                    put("duration_ms", entry.durationMs)
                    put("timestamp_ms", entry.timestampMs)
                    put("is_live", if (entry.isLive) 1 else 0)
                    put("media_type", entry.mediaType)
                    put("channel_name", entry.channelName)
                    put("quality", entry.quality)
                    put("sha256", entry.sha256)
                    put("sidecar_file_id", entry.sidecarFileId)
                }
                db.insertWithOnConflict(TBL_CLOUD_RECS, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getCloudRecordings(): List<CloudRecordingEntry> {
        val out = mutableListOf<CloudRecordingEntry>()
        readableDatabase.query(TBL_CLOUD_RECS, null, null, null, null, null, "timestamp_ms DESC").use { c ->
            while (c.moveToNext()) out.add(c.toCloudRec())
        }
        return out
    }

    fun deleteCloudRecording(remoteFileId: String) {
        writableDatabase.delete(TBL_CLOUD_RECS, "remote_file_id = ?", arrayOf(remoteFileId))
    }

    fun CloudRecordingEntry.toDvrRecording(): DvrRecording = DvrRecording(
        id = recordingId,
        title = title,
        filePath = CloudDriveDataSource.buildUri(remoteFileId).toString(),
        timestamp = timestampMs,
        durationMs = durationMs,
        isLive = isLive,
        source = "CLOUD",
        quality = quality,
        mediaType = mediaType,
        sizeBytes = sizeBytes,
        channelName = channelName,
        sha256 = sha256,
        providerFileId = remoteFileId,
        cloudStatus = "CLOUD_ONLY"
    )

    private fun Cursor.toJob(): CloudUploadJob {
        val pid = getString(getColumnIndexOrThrow("provider_id"))
        val rawSession = getStringOrNull("session_uri")
        return CloudUploadJob(
            id = getLong(getColumnIndexOrThrow("id")),
            providerId = pid,
            recordingId = getString(getColumnIndexOrThrow("recording_id")),
            title = getString(getColumnIndexOrThrow("title")),
            localPath = getString(getColumnIndexOrThrow("local_path")),
            sidecarPath = getStringOrNull("sidecar_path"),
            totalBytes = getLong(getColumnIndexOrThrow("total_bytes")),
            uploadedBytes = getLong(getColumnIndexOrThrow("uploaded_bytes")),
            sha256 = getStringOrNull("sha256"),
            sessionUri = CloudTokenStore.decryptString(pid, rawSession),
            remoteFileId = getStringOrNull("remote_file_id"),
            remoteSidecarId = getStringOrNull("remote_sidecar_id"),
            status = runCatching { UploadStatus.valueOf(getString(getColumnIndexOrThrow("status"))) }.getOrDefault(UploadStatus.QUEUED),
            retryCount = getInt(getColumnIndexOrThrow("retry_count")),
            nextRetryMs = getLong(getColumnIndexOrThrow("next_retry_ms")),
            failureReason = getStringOrNull("failure_reason"),
            createdAtMs = getLong(getColumnIndexOrThrow("created_at_ms")),
            updatedAtMs = getLong(getColumnIndexOrThrow("updated_at_ms"))
        )
    }

    private fun Cursor.toCloudRec(): CloudRecordingEntry = CloudRecordingEntry(
        providerId = getString(getColumnIndexOrThrow("provider_id")),
        remoteFileId = getString(getColumnIndexOrThrow("remote_file_id")),
        recordingId = getString(getColumnIndexOrThrow("recording_id")),
        title = getString(getColumnIndexOrThrow("title")),
        sizeBytes = getLong(getColumnIndexOrThrow("size_bytes")),
        durationMs = getLong(getColumnIndexOrThrow("duration_ms")),
        timestampMs = getLong(getColumnIndexOrThrow("timestamp_ms")),
        isLive = getInt(getColumnIndexOrThrow("is_live")) != 0,
        mediaType = getStringOrNull("media_type"),
        channelName = getStringOrNull("channel_name"),
        quality = getStringOrNull("quality"),
        sha256 = getStringOrNull("sha256"),
        sidecarFileId = getStringOrNull("sidecar_file_id")
    )

    private fun Cursor.getStringOrNull(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }
}
