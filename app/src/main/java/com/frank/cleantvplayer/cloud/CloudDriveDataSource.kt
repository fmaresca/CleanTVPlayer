package com.frank.cleantvplayer.cloud

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

/**
 * Custom Media3 DataSource for authenticated Google Drive streaming via:
 *   GET https://www.googleapis.com/drive/v3/files/{id}?alt=media
 * Injects Authorization: Bearer and HTTP Range headers directly.
 * Handles 401 with a SINGLE automatic token refresh + retry.
 * Zero public links, zero download-first.
 */
@OptIn(UnstableApi::class)
class CloudDriveDataSource(
    private val context: Context,
    private val provider: CloudProvider = GoogleDriveProvider
) : BaseDataSource(/* isNetwork = */ true) {

    class Factory(
        private val context: Context,
        private val provider: CloudProvider = GoogleDriveProvider
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource = CloudDriveDataSource(context.applicationContext, provider)
    }

    private var activeUri: Uri? = null
    private var rangeResp: RangeResponse? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened: Boolean = false

    companion object {
        const val SCHEME = "daotv-gdrive"
        const val SCHEME_R2 = "daotv-r2"
        const val HOST_FILE = "file"

        /**
         * Case-safe URI encoding for Drive file IDs: URI hosts may be lowercased or mangled,
         * so store the ID as a percent-encoded path segment.
         */
        fun buildUri(fileId: String): Uri =
            Uri.Builder()
                .scheme(SCHEME)
                .authority(HOST_FILE)
                .appendPath(fileId)
                .build()

        fun buildR2Uri(objectKey: String): Uri =
            Uri.Builder()
                .scheme(SCHEME_R2)
                .authority(HOST_FILE)
                .appendPath(objectKey)
                .build()

        fun parseFileId(uri: Uri): String? {
            if (uri.scheme != SCHEME && uri.scheme != SCHEME_R2) return null
            if (uri.authority.equals(HOST_FILE, ignoreCase = true)) {
                return uri.pathSegments.firstOrNull()?.takeIf { it.isNotBlank() }
            }
            // Query parameter fallback
            uri.getQueryParameter("id")?.takeIf { it.isNotBlank() }?.let { return it }
            // Backwards-compatible fallback for legacy daotv-gdrive://<fileId> URIs
            return uri.host?.takeIf { it.isNotBlank() }
                ?: uri.path?.trimStart('/')?.takeIf { it.isNotBlank() }
        }
    }

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val uri = dataSpec.uri
        activeUri = uri
        val fileId = parseFileId(uri)
            ?: throw IOException("Invalid cloud playback URI: $uri")

        val startPos = dataSpec.position
        val endInclusive = if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            startPos + dataSpec.length - 1L
        } else null

        val result = if (provider.providerId == CloudflareR2DvrProvider.providerId || uri.scheme == SCHEME_R2) {
            CloudflareR2DvrProvider.bindContext(context)
            CloudflareR2DvrProvider.openRange("r2-relay", fileId, startPos, endInclusive)
        } else {
            var token = when (val t = CloudTokenStore.getValidAccessToken(context, provider, forceRefresh = false)) {
                is CloudResult.Ok -> t.value
                is CloudResult.Err -> throw IOException(t.message)
            }
            var r = provider.openRange(token, fileId, startPos, endInclusive)
            if (r is CloudResult.Err && r.isUnauthorized) {
                // Single automatic token refresh + retry on 401
                token = when (val t = CloudTokenStore.getValidAccessToken(context, provider, forceRefresh = true)) {
                    is CloudResult.Ok -> t.value
                    is CloudResult.Err -> throw IOException(t.message)
                }
                r = provider.openRange(token, fileId, startPos, endInclusive)
            }
            r
        }

        val ok = when (result) {
            is CloudResult.Ok -> result.value
            is CloudResult.Err -> throw IOException("${provider.displayName} playback failed: ${result.message}")
        }

        rangeResp = ok
        bytesRemaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            ok.contentLength >= 0L -> ok.contentLength
            ok.totalSize > startPos -> ok.totalSize - startPos
            else -> C.LENGTH_UNSET.toLong()
        }
        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val stream = rangeResp?.stream ?: return C.RESULT_END_OF_INPUT
        val toRead = if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            minOf(length.toLong(), bytesRemaining).toInt()
        } else length
        val read = stream.read(buffer, offset, toRead)
        if (read == -1) return C.RESULT_END_OF_INPUT
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= read.toLong()
        }
        bytesTransferred(read)
        return read
    }

    override fun getUri(): Uri? = activeUri

    override fun close() {
        val resp = rangeResp
        rangeResp = null
        activeUri = null
        try {
            resp?.close()
        } finally {
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}
