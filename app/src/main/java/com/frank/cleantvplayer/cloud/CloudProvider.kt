package com.frank.cleantvplayer.cloud

import androidx.annotation.Keep
import java.io.File
import java.io.InputStream

/**
 * Modular cloud storage provider abstraction (Phase 1: Google Drive).
 * Uses raw OkHttp only — zero vendor SDK dependencies.
 */
interface CloudProvider {
    val providerId: String
    val displayName: String

    fun isConfigured(): Boolean
    fun authStart(): CloudResult<DeviceAuthSession>
    fun authPoll(deviceCode: String): CloudResult<AuthPollResult>
    fun refresh(refreshToken: String): CloudResult<TokenPair>
    fun revoke(token: String): CloudResult<Unit> = CloudResult.Ok(Unit)
    fun quota(accessToken: String): CloudResult<CloudQuota>
    fun ensureFolder(accessToken: String, name: String, parentId: String? = null): CloudResult<String>
    fun createResumableSession(
        accessToken: String,
        parentFolderId: String,
        fileName: String,
        mimeType: String,
        totalBytes: Long
    ): CloudResult<String>
    fun queryResumableOffset(
        accessToken: String,
        sessionUri: String,
        totalBytes: Long
    ): CloudResult<ResumeOffsetResult> = CloudResult.Ok(ResumeOffsetResult.Incomplete(0L))
    fun uploadResumable(
        accessToken: String,
        sessionUri: String,
        file: File,
        startOffset: Long,
        chunkSizeBytes: Int,
        maxBytesPerSec: Long,
        isCancelled: () -> Boolean,
        onProgress: (uploadedBytes: Long, sessionUri: String) -> Unit
    ): CloudResult<CloudFile>
    fun openRange(
        accessToken: String,
        fileId: String,
        rangeStart: Long,
        rangeEndInclusive: Long?
    ): CloudResult<RangeResponse>
    fun list(
        accessToken: String,
        folderId: String,
        pageSize: Int = 100
    ): CloudResult<List<CloudFile>>
    fun delete(accessToken: String, fileId: String): CloudResult<Unit>
}

sealed class CloudResult<out T> {
    data class Ok<out T>(val value: T) : CloudResult<T>()
    data class Err(
        val code: Int,
        val message: String,
        val retryable: Boolean = false,
        val isUnauthorized: Boolean = false,
        val isQuotaExceeded: Boolean = false
    ) : CloudResult<Nothing>()
}

sealed class ResumeOffsetResult {
    data class Incomplete(val nextOffset: Long) : ResumeOffsetResult()
    data class Completed(val file: CloudFile) : ResumeOffsetResult()
    data object Expired : ResumeOffsetResult()
}

@Keep
data class DeviceAuthSession(
    val deviceCode: String,
    val userCode: String,
    val verificationUrl: String,
    val expiresInSec: Int,
    val intervalSec: Int
) {
    override fun toString(): String =
        "DeviceAuthSession(deviceCode=[REDACTED], userCode=$userCode, verificationUrl=$verificationUrl, expiresInSec=$expiresInSec, intervalSec=$intervalSec)"
}

sealed class AuthPollResult {
    data class Authorized(val tokens: TokenPair) : AuthPollResult()
    data object Pending : AuthPollResult()
    data object SlowDown : AuthPollResult()
    data class Denied(val reason: String) : AuthPollResult()
}

@Keep
data class TokenPair(
    val accessToken: String,
    val refreshToken: String?,
    val expiresAtMs: Long,
    val scope: String? = null
) {
    override fun toString(): String =
        "TokenPair(accessToken=[REDACTED], refreshToken=[REDACTED], expiresAtMs=$expiresAtMs, scope=$scope)"
}

@Keep
data class CloudQuota(
    val limitBytes: Long,
    val usageBytes: Long,
    val usageInDriveBytes: Long
) {
    val remainingBytes: Long
        get() = if (limitBytes > 0L) (limitBytes - usageBytes).coerceAtLeast(0L) else -1L

    /** Conservative HD estimate (~4.5 GB/hr) to generous (~2.3 GB/hr). */
    fun estimatedHdHoursRange(): Pair<Double, Double>? {
        if (limitBytes <= 0L) return null
        val remGb = remainingBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        return (remGb / 4.5) to (remGb / 2.3)
    }
}

@Keep
data class CloudFile(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val mimeType: String? = null,
    val modifiedTimeMs: Long = 0L,
    val sha256Checksum: String? = null
)

class RangeResponse(
    val code: Int,
    val contentLength: Long,
    val totalSize: Long,
    val stream: InputStream,
    val closeAction: () -> Unit
) : AutoCloseable {
    override fun close() {
        runCatching { stream.close() }
        runCatching { closeAction() }
    }
}

/**
 * Shared universal HTTP 401 single force-refresh-retry wrapper for all CloudProvider API calls.
 */
object CloudAuthRetry {
    fun <T> execute(
        context: android.content.Context,
        provider: CloudProvider,
        block: (accessToken: String) -> CloudResult<T>
    ): CloudResult<T> {
        val initial = when (val t = CloudTokenStore.getValidAccessToken(context, provider, forceRefresh = false)) {
            is CloudResult.Ok -> t.value
            is CloudResult.Err -> return t
        }
        val first = block(initial)
        if (first !is CloudResult.Err || !first.isUnauthorized) return first
        val refreshed = when (val t = CloudTokenStore.getValidAccessToken(context, provider, forceRefresh = true)) {
            is CloudResult.Ok -> t.value
            is CloudResult.Err -> return t
        }
        val second = block(refreshed)
        return if (second is CloudResult.Err && second.isUnauthorized) {
            second.copy(retryable = true)
        } else {
            second
        }
    }
}
