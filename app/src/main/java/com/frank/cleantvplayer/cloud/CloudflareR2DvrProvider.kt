package com.frank.cleantvplayer.cloud

import android.content.Context
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Cloudflare R2 Worker Relay DVR provider (`daotv-dvr-relay`).
 * - TLS-only (`https://` enforced; no cleartext fallback).
 * - Bearer auth on all protected routes; 401 surfaces clear message with zero retry loop.
 * - Single PUT for objects <= 90 MiB; multipart (16 MiB parts, up to 4 concurrent,
 *   3 retries with backoff, persisted resume state) for larger objects up to 2 GiB.
 * - Verifies final size returned by `/multipart/complete` before marking uploaded.
 */
object CloudflareR2DvrProvider : CloudProvider {
    override val providerId: String = "cloudflare_r2"
    override val displayName: String = "Cloudflare R2"

    const val SINGLE_PUT_MAX_BYTES: Long = 90L * 1024L * 1024L
    const val MULTIPART_PART_SIZE_BYTES: Int = 16 * 1024 * 1024
    const val MAX_CONCURRENT_PARTS: Int = 4
    private const val PART_MAX_RETRIES = 3

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val OCTET_MEDIA_TYPE = "application/octet-stream".toMediaType()
    private val MP4_MEDIA_TYPE = "video/mp4".toMediaType()

    private val activeCalls = CopyOnWriteArraySet<Call>()

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(180, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    @Volatile
    private var appContext: Context? = null

    fun bindContext(context: Context) {
        appContext = context.applicationContext
    }

    fun abortAllCalls() {
        for (call in activeCalls) {
            runCatching { call.cancel() }
        }
        activeCalls.clear()
    }

    private fun requireBaseUrl(overrideUrl: String? = null): CloudResult<String> {
        val ctx = appContext ?: return CloudResult.Err(400, "R2 relay not initialized")
        val raw = (overrideUrl?.takeIf { it.isNotBlank() } ?: CloudflareR2RelayConfig.getRelayBaseUrl(ctx))
            .trim()
            .trimEnd('/')
        if (!raw.startsWith("https://", ignoreCase = true)) {
            return CloudResult.Err(400, "Relay URL must use HTTPS (TLS only; cleartext blocked).")
        }
        return CloudResult.Ok(raw)
    }

    private fun requireToken(overrideToken: String? = null): CloudResult<String> {
        val ctx = appContext ?: return CloudResult.Err(400, "R2 relay not initialized")
        val tok = overrideToken?.takeIf { it.isNotBlank() && it != "r2-relay" }
            ?: CloudflareR2RelayConfig.getApiToken(ctx)
        if (tok.isBlank()) {
            return CloudResult.Err(401, "Needs Token — add your rotated DVR API token in R2 Settings.", isUnauthorized = true)
        }
        return CloudResult.Ok(tok)
    }

    private fun requireUserId(): String {
        val ctx = appContext ?: return CloudflareR2RelayConfig.DEFAULT_USER_ID
        return CloudflareR2RelayConfig.getUserId(ctx)
    }

    /** Result of upgraded dual Test Connection: unauthenticated /health + authenticated /dvr/list probe. */
    data class DualConnectionTest(
        val health: CloudResult<R2RelayHealth>,
        val authProbeStatus: String,
        val authPassed: Boolean,
        val objectCount: Int = 0,
        val totalUsedBytes: Long = 0L
    )

    fun testConnectionDual(overrideBaseUrl: String? = null): DualConnectionTest {
        val healthRes = healthCheck(overrideBaseUrl)
        val ctx = appContext
        if (ctx == null || !CloudflareR2RelayConfig.hasToken(ctx)) {
            return DualConnectionTest(
                health = healthRes,
                authProbeStatus = "Skipped (Needs Token)",
                authPassed = false
            )
        }
        return when (val listRes = list("r2-relay", "", 1000)) {
            is CloudResult.Ok -> {
                val sum = listRes.value.sumOf { it.sizeBytes }
                CloudflareR2RelayConfig.setVerifiedUsedBytes(ctx, sum)
                DualConnectionTest(
                    health = healthRes,
                    authProbeStatus = "PASS (${listRes.value.size} object(s) listed)",
                    authPassed = true,
                    objectCount = listRes.value.size,
                    totalUsedBytes = sum
                )
            }
            is CloudResult.Err -> {
                val label = if (listRes.code == 401) {
                    "FAIL (HTTP 401 — check rotated DVR API token)"
                } else {
                    "FAIL (${listRes.message})"
                }
                DualConnectionTest(
                    health = healthRes,
                    authProbeStatus = label,
                    authPassed = false
                )
            }
        }
    }

    override fun isConfigured(): Boolean {
        val ctx = appContext ?: return false
        return CloudflareR2RelayConfig.isEnabled(ctx) &&
            CloudflareR2RelayConfig.getRelayBaseUrl(ctx).startsWith("https://", ignoreCase = true) &&
            CloudflareR2RelayConfig.hasToken(ctx)
    }

    // Worker relay uses static bearer token; no OAuth device flow required here.
    override fun authStart(): CloudResult<DeviceAuthSession> =
        CloudResult.Err(400, "Cloudflare R2 relay uses a Bearer DVR_API_TOKEN.")

    override fun authPoll(deviceCode: String): CloudResult<AuthPollResult> =
        CloudResult.Err(400, "Cloudflare R2 relay does not use OAuth polling.")

    override fun refresh(refreshToken: String): CloudResult<TokenPair> =
        CloudResult.Ok(TokenPair("r2-relay", null, Long.MAX_VALUE / 2))

    private fun execute(req: Request): okhttp3.Response {
        val call = httpClient.newCall(req)
        activeCalls.add(call)
        return try {
            call.execute()
        } finally {
            activeCalls.remove(call)
        }
    }

    /** Calls public `GET /health` to verify bucket, auth, oauth, and multipart capability. */
    fun healthCheck(overrideBaseUrl: String? = null): CloudResult<R2RelayHealth> {
        val base = when (val b = requireBaseUrl(overrideBaseUrl)) {
            is CloudResult.Ok -> b.value
            is CloudResult.Err -> return b
        }
        val req = Request.Builder().url("$base/health").get().build()
        return try {
            execute(req).use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return CloudResult.Err(resp.code, "Health check failed (HTTP ${resp.code}): ${text.take(160)}")
                }
                val o = JSONObject(text)
                CloudResult.Ok(
                    R2RelayHealth(
                        ok = o.optBoolean("ok", true),
                        service = o.optString("service", "daotv-dvr-relay"),
                        bucketBound = o.optBoolean("bucket_bound", false),
                        authConfigured = o.optBoolean("auth_configured", false),
                        oauthConfigured = o.optBoolean("oauth_configured", false),
                        multipart = o.optBoolean("multipart", false)
                    )
                )
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Network error contacting R2 relay", retryable = true)
        }
    }

    override fun quota(accessToken: String): CloudResult<CloudQuota> {
        val listRes = list(accessToken, "", 1000)
        return when (listRes) {
            is CloudResult.Ok -> {
                val used = listRes.value.sumOf { it.sizeBytes }
                appContext?.let { CloudflareR2RelayConfig.setVerifiedUsedBytes(it, used) }
                CloudResult.Ok(
                    CloudQuota(
                        limitBytes = CloudflareR2RelayConfig.FREE_TIER_LIMIT_BYTES,
                        usageBytes = used,
                        usageInDriveBytes = used
                    )
                )
            }
            is CloudResult.Err -> listRes
        }
    }

    override fun ensureFolder(accessToken: String, name: String, parentId: String?): CloudResult<String> =
        CloudResult.Ok("")

    override fun createResumableSession(
        accessToken: String,
        parentFolderId: String,
        fileName: String,
        mimeType: String,
        totalBytes: Long
    ): CloudResult<String> {
        if (totalBytes > CloudflareR2RelayConfig.MAX_OBJECT_BYTES) {
            return CloudResult.Err(413, "File exceeds 2 GiB Worker object cap.")
        }
        val base = when (val b = requireBaseUrl()) {
            is CloudResult.Ok -> b.value
            is CloudResult.Err -> return b
        }
        val tok = when (val t = requireToken(accessToken)) {
            is CloudResult.Ok -> t.value
            is CloudResult.Err -> return t
        }
        val url = "$base/multipart/create?key=${encodeParam(fileName)}"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $tok")
            .header("x-user-id", requireUserId())
            .header("X-Total-Bytes", totalBytes.toString())
            .header("Content-Type", mimeType.ifBlank { "video/mp4" })
            .post(ByteArray(0).toRequestBody(null))
            .build()
        return try {
            execute(req).use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 401) {
                    return CloudResult.Err(401, "Unauthorized — check DVR API token in R2 Settings or local.properties.", isUnauthorized = true)
                }
                if (resp.code == 413) {
                    return CloudResult.Err(413, "File exceeds 2 GiB limit on R2 relay.")
                }
                if (!resp.isSuccessful) {
                    return CloudResult.Err(resp.code, "Multipart create failed (HTTP ${resp.code}): ${text.take(160)}", retryable = resp.code in 500..599)
                }
                val o = JSONObject(text)
                val uploadId = o.optString("uploadId")
                val key = o.optString("key", fileName)
                if (uploadId.isBlank()) return CloudResult.Err(500, "Relay response missing uploadId")
                CloudResult.Ok("$uploadId|$key")
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Network error creating multipart upload", retryable = true)
        }
    }

    override fun uploadResumable(
        accessToken: String,
        sessionUri: String,
        file: File,
        startOffset: Long,
        chunkSizeBytes: Int,
        maxBytesPerSec: Long,
        isCancelled: () -> Boolean,
        onProgress: (uploadedBytes: Long, sessionUri: String) -> Unit
    ): CloudResult<CloudFile> {
        val parts = sessionUri.split('|', limit = 2)
        if (parts.size != 2) return CloudResult.Err(400, "Invalid multipart session")
        return uploadMultipart(
            recordingId = file.name,
            objectKey = parts[1],
            file = file,
            mimeType = if (file.extension.equals("mp4", true)) "video/mp4" else "video/mp2t",
            existingState = null,
            isCancelled = isCancelled,
            onProgress = { uploaded, _ -> onProgress(uploaded, sessionUri) }
        )
    }

    /**
     * Full smart upload entry point:
     * - <= 90 MiB: single `PUT /dvr/objects/:key`
     * - > 90 MiB: multipart 16 MiB chunks, max 4 concurrent, 3 retries w/ backoff,
     *   persisted resume state, final size verification, abort on unrecoverable failure.
     */
    fun uploadRecording(
        recordingId: String,
        objectKey: String,
        file: File,
        mimeType: String = if (file.extension.equals("mp4", true)) "video/mp4" else "video/mp2t",
        isCancelled: () -> Boolean,
        onProgress: (uploadedBytes: Long, totalBytes: Long) -> Unit
    ): CloudResult<CloudFile> {
        val ctx = appContext ?: return CloudResult.Err(400, "R2 relay not initialized")
        if (!file.exists() || file.length() <= 0L) {
            return CloudResult.Err(400, "Recording file missing or empty")
        }
        val size = file.length()
        if (size > CloudflareR2RelayConfig.MAX_OBJECT_BYTES) {
            return CloudResult.Err(413, "Recording exceeds 2 GiB R2 relay cap. Enable compression or pick a smaller quality.")
        }

        if (size <= SINGLE_PUT_MAX_BYTES) {
            return uploadSinglePut(objectKey, file, mimeType, isCancelled) { uploaded ->
                onProgress(uploaded, size)
            }
        }

        val saved = CloudflareR2RelayConfig.loadMultipartState(ctx, recordingId)
        val validResume = saved?.takeIf {
            it.filePath == file.absolutePath &&
                it.fileSize == size &&
                it.fileMtime == file.lastModified() &&
                it.key == objectKey
        }
        return uploadMultipart(
            recordingId = recordingId,
            objectKey = objectKey,
            file = file,
            mimeType = mimeType,
            existingState = validResume,
            isCancelled = isCancelled,
            onProgress = { uploaded, total -> onProgress(uploaded, total) }
        )
    }

    private fun uploadSinglePut(
        objectKey: String,
        file: File,
        mimeType: String,
        isCancelled: () -> Boolean,
        onProgress: (Long) -> Unit
    ): CloudResult<CloudFile> {
        val base = when (val b = requireBaseUrl()) {
            is CloudResult.Ok -> b.value
            is CloudResult.Err -> return b
        }
        val tok = when (val t = requireToken()) {
            is CloudResult.Ok -> t.value
            is CloudResult.Err -> return t
        }
        if (isCancelled()) return CloudResult.Err(499, "Upload cancelled", retryable = true)

        val url = "$base/dvr/objects/${encodePathSegment(objectKey)}"
        val mediaType = if (mimeType.contains("mp4")) MP4_MEDIA_TYPE else OCTET_MEDIA_TYPE
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $tok")
            .header("x-user-id", requireUserId())
            .header("Content-Type", mimeType)
            .put(file.asRequestBody(mediaType))
            .build()
        return try {
            execute(req).use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 401) {
                    return CloudResult.Err(401, "Unauthorized — check DVR API token in R2 Settings or local.properties.", isUnauthorized = true)
                }
                if (resp.code == 413) {
                    return CloudResult.Err(413, "Recording exceeds 2 GiB R2 relay cap.")
                }
                if (!resp.isSuccessful) {
                    return CloudResult.Err(resp.code, "R2 single upload failed (HTTP ${resp.code}): ${text.take(160)}", retryable = resp.code in 500..599)
                }
                onProgress(file.length())
                val o = runCatching { JSONObject(text) }.getOrNull()
                val remoteSize = o?.optLong("size", file.length()) ?: file.length()
                if (remoteSize != file.length()) {
                    return CloudResult.Err(500, "Size mismatch after upload (local=${file.length()} B, remote=$remoteSize B). Keeping local copy.")
                }
                CloudResult.Ok(
                    CloudFile(
                        id = o?.optString("key", objectKey)?.ifBlank { objectKey } ?: objectKey,
                        name = objectKey.substringAfterLast('/'),
                        sizeBytes = remoteSize,
                        mimeType = mimeType,
                        modifiedTimeMs = System.currentTimeMillis()
                    )
                )
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "R2 upload failed", retryable = true)
        }
    }

    private fun uploadMultipart(
        recordingId: String,
        objectKey: String,
        file: File,
        mimeType: String,
        existingState: R2MultipartState?,
        isCancelled: () -> Boolean,
        onProgress: (uploadedBytes: Long, totalBytes: Long) -> Unit
    ): CloudResult<CloudFile> {
        val ctx = appContext ?: return CloudResult.Err(400, "R2 relay not initialized")
        val base = when (val b = requireBaseUrl()) {
            is CloudResult.Ok -> b.value
            is CloudResult.Err -> return b
        }
        val tok = when (val t = requireToken()) {
            is CloudResult.Ok -> t.value
            is CloudResult.Err -> return t
        }

        val totalBytes = file.length()
        val partSize = existingState?.partSizeBytes ?: MULTIPART_PART_SIZE_BYTES
        val uploadId: String
        val resolvedKey: String
        val completedParts = ConcurrentHashMap<Int, String>()

        if (existingState != null) {
            uploadId = existingState.uploadId
            resolvedKey = existingState.key
            completedParts.putAll(existingState.completedParts)
        } else {
            val init = createResumableSession(tok, "", objectKey, mimeType, totalBytes)
            if (init is CloudResult.Err) return init
            val split = (init as CloudResult.Ok).value.split('|', limit = 2)
            uploadId = split[0]
            resolvedKey = split[1]
            CloudflareR2RelayConfig.saveMultipartState(
                ctx,
                R2MultipartState(
                    recordingId = recordingId,
                    key = resolvedKey,
                    uploadId = uploadId,
                    filePath = file.absolutePath,
                    fileSize = totalBytes,
                    fileMtime = file.lastModified(),
                    partSizeBytes = partSize,
                    completedParts = emptyMap()
                )
            )
        }

        val totalParts = ((totalBytes + partSize - 1L) / partSize).toInt()
        val alreadyUploaded = completedParts.keys.sumOf { num ->
            val off = (num - 1L) * partSize
            minOf(partSize.toLong(), totalBytes - off)
        }
        val uploadedCounter = AtomicLong(alreadyUploaded)
        val aborted = AtomicBoolean(false)
        val firstError = AtomicReference<CloudResult.Err?>(null)
        val stateLock = Any()

        onProgress(alreadyUploaded, totalBytes)

        val pendingParts = (1..totalParts).filter { !completedParts.containsKey(it) }
        val pool = Executors.newFixedThreadPool(MAX_CONCURRENT_PARTS)
        try {
            val futures = mutableListOf<Future<*>>()
            for (partNum in pendingParts) {
                val future = pool.submit {
                    if (aborted.get() || isCancelled()) {
                        aborted.set(true)
                        return@submit
                    }
                    val offset = (partNum - 1L) * partSize
                    val len = minOf(partSize.toLong(), totalBytes - offset).toInt()
                    val chunk = ByteArray(len)
                    try {
                        RandomAccessFile(file, "r").use { raf ->
                            raf.seek(offset)
                            raf.readFully(chunk, 0, len)
                        }
                    } catch (e: Exception) {
                        firstError.compareAndSet(null, CloudResult.Err(0, e.message ?: "Local read error"))
                        aborted.set(true)
                        return@submit
                    }

                    val res = uploadPartWithRetry(base, tok, resolvedKey, uploadId, partNum, chunk, isCancelled)
                    when (res) {
                        is CloudResult.Ok -> {
                            completedParts[partNum] = res.value
                            val curUploaded = uploadedCounter.addAndGet(len.toLong())
                            synchronized(stateLock) {
                                CloudflareR2RelayConfig.saveMultipartState(
                                    ctx,
                                    R2MultipartState(
                                        recordingId = recordingId,
                                        key = resolvedKey,
                                        uploadId = uploadId,
                                        filePath = file.absolutePath,
                                        fileSize = totalBytes,
                                        fileMtime = file.lastModified(),
                                        partSizeBytes = partSize,
                                        completedParts = HashMap(completedParts)
                                    )
                                )
                            }
                            onProgress(curUploaded, totalBytes)
                        }
                        is CloudResult.Err -> {
                            firstError.compareAndSet(null, res)
                            aborted.set(true)
                        }
                    }
                }
                futures.add(future)
            }
            for (f in futures) {
                runCatching { f.get() }
            }
        } finally {
            pool.shutdownNow()
        }

        if (isCancelled()) {
            return CloudResult.Err(499, "Upload paused — resume state saved.", retryable = true)
        }
        val err = firstError.get()
        if (err != null) {
            if (!err.retryable) {
                abortMultipart(resolvedKey, uploadId)
                CloudflareR2RelayConfig.clearMultipartState(ctx, recordingId)
            }
            return err
        }

        // Complete multipart upload and verify remote size matches local file size
        val partsArr = JSONArray()
        for (partNum in 1..totalParts) {
            val etag = completedParts[partNum]
                ?: run {
                    abortMultipart(resolvedKey, uploadId)
                    CloudflareR2RelayConfig.clearMultipartState(ctx, recordingId)
                    return CloudResult.Err(500, "Missing ETag for part $partNum")
                }
            partsArr.put(JSONObject().put("partNumber", partNum).put("etag", etag))
        }
        val completeBody = JSONObject().put("parts", partsArr).toString()
        val completeUrl = "$base/multipart/complete?key=${encodeParam(resolvedKey)}&uploadId=${encodeParam(uploadId)}"
        val req = Request.Builder()
            .url(completeUrl)
            .header("Authorization", "Bearer $tok")
            .header("x-user-id", requireUserId())
            .header("Content-Type", "application/json")
            .post(completeBody.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        return try {
            execute(req).use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 401) {
                    return CloudResult.Err(401, "Unauthorized — check DVR API token in R2 Settings or local.properties.", isUnauthorized = true)
                }
                if (!resp.isSuccessful) {
                    abortMultipart(resolvedKey, uploadId)
                    CloudflareR2RelayConfig.clearMultipartState(ctx, recordingId)
                    return CloudResult.Err(resp.code, "Multipart complete failed (HTTP ${resp.code}): ${text.take(160)}")
                }
                val o = JSONObject(text)
                val remoteSize = o.optLong("size", -1L)
                CloudflareR2RelayConfig.clearMultipartState(ctx, recordingId)
                if (remoteSize != totalBytes) {
                    return CloudResult.Err(
                        500,
                        "Uploaded size mismatch (local=$totalBytes B, remote=$remoteSize B). Keeping local copy."
                    )
                }
                CloudResult.Ok(
                    CloudFile(
                        id = o.optString("key", resolvedKey).ifBlank { resolvedKey },
                        name = resolvedKey.substringAfterLast('/'),
                        sizeBytes = remoteSize,
                        mimeType = mimeType,
                        modifiedTimeMs = System.currentTimeMillis()
                    )
                )
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Network error finalizing multipart upload", retryable = true)
        }
    }

    private fun uploadPartWithRetry(
        base: String,
        tok: String,
        key: String,
        uploadId: String,
        partNum: Int,
        chunk: ByteArray,
        isCancelled: () -> Boolean
    ): CloudResult<String> {
        val url = "$base/multipart/part?key=${encodeParam(key)}&uploadId=${encodeParam(uploadId)}&partNumber=$partNum"
        var lastErr: CloudResult.Err? = null
        for (attempt in 1..PART_MAX_RETRIES) {
            if (isCancelled()) return CloudResult.Err(499, "Cancelled", retryable = true)
            val req = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $tok")
                .header("x-user-id", requireUserId())
                .header("Content-Type", "application/octet-stream")
                .put(chunk.toRequestBody(OCTET_MEDIA_TYPE))
                .build()
            try {
                execute(req).use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (resp.code == 401) {
                        // Never retry-loop on 401
                        return CloudResult.Err(401, "Unauthorized — check DVR API token in R2 Settings or local.properties.", isUnauthorized = true)
                    }
                    if (resp.isSuccessful) {
                        val o = JSONObject(text)
                        val etag = o.optString("etag")
                        if (etag.isNotBlank()) return CloudResult.Ok(etag)
                        return CloudResult.Err(500, "Part $partNum response missing etag")
                    }
                    lastErr = CloudResult.Err(
                        resp.code,
                        "Part $partNum failed (HTTP ${resp.code}): ${text.take(120)}",
                        retryable = resp.code == 429 || resp.code in 500..599
                    )
                    if (!lastErr!!.retryable) return lastErr!!
                }
            } catch (e: Exception) {
                lastErr = CloudResult.Err(0, e.message ?: "Part $partNum network error", retryable = true)
            }
            if (attempt < PART_MAX_RETRIES) {
                runCatching { Thread.sleep(1000L * (1L shl (attempt - 1))) }
            }
        }
        return lastErr ?: CloudResult.Err(500, "Part $partNum failed after $PART_MAX_RETRIES attempts")
    }

    fun abortMultipart(key: String, uploadId: String): CloudResult<Unit> {
        val base = when (val b = requireBaseUrl()) {
            is CloudResult.Ok -> b.value
            is CloudResult.Err -> return b
        }
        val tok = when (val t = requireToken()) {
            is CloudResult.Ok -> t.value
            is CloudResult.Err -> return t
        }
        val url = "$base/multipart/abort?key=${encodeParam(key)}&uploadId=${encodeParam(uploadId)}"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $tok")
            .header("x-user-id", requireUserId())
            .delete()
            .build()
        return try {
            execute(req).use { resp ->
                if (resp.isSuccessful || resp.code == 404) CloudResult.Ok(Unit)
                else CloudResult.Err(resp.code, "Abort failed (HTTP ${resp.code})")
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Abort error")
        }
    }

    /** Range GET streaming through `/dvr/objects/:key` for instant Media3 seeking. */
    override fun openRange(
        accessToken: String,
        fileId: String,
        rangeStart: Long,
        rangeEndInclusive: Long?
    ): CloudResult<RangeResponse> {
        val base = when (val b = requireBaseUrl()) {
            is CloudResult.Ok -> b.value
            is CloudResult.Err -> return b
        }
        val tok = when (val t = requireToken(accessToken)) {
            is CloudResult.Ok -> t.value
            is CloudResult.Err -> return t
        }
        val rangeHeader = if (rangeEndInclusive != null) {
            "bytes=$rangeStart-$rangeEndInclusive"
        } else {
            "bytes=$rangeStart-"
        }
        val url = "$base/dvr/objects/${encodePathSegment(fileId)}"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $tok")
            .header("x-user-id", requireUserId())
            .header("Range", rangeHeader)
            .get()
            .build()
        return try {
            val resp = execute(req)
            if (!resp.isSuccessful && resp.code != 206) {
                val msg = if (resp.code == 401) {
                    "Unauthorized — check DVR API token in R2 Settings or local.properties."
                } else {
                    "HTTP ${resp.code} streaming from R2"
                }
                resp.close()
                return CloudResult.Err(resp.code, msg, isUnauthorized = resp.code == 401)
            }
            val body = resp.body ?: run {
                resp.close()
                return CloudResult.Err(500, "Empty response body from R2 relay")
            }
            val contentLength = resp.header("Content-Length")?.toLongOrNull() ?: body.contentLength()
            val totalSize = parseTotalFromContentRange(resp.header("Content-Range")) ?: contentLength
            CloudResult.Ok(
                RangeResponse(
                    code = resp.code,
                    contentLength = contentLength,
                    totalSize = totalSize,
                    stream = body.byteStream(),
                    closeAction = { resp.close() }
                )
            )
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "R2 stream read failed", retryable = true)
        }
    }

    override fun list(accessToken: String, folderId: String, pageSize: Int): CloudResult<List<CloudFile>> {
        val base = when (val b = requireBaseUrl()) {
            is CloudResult.Ok -> b.value
            is CloudResult.Err -> return b
        }
        val tok = when (val t = requireToken(accessToken)) {
            is CloudResult.Ok -> t.value
            is CloudResult.Err -> return t
        }
        val req = Request.Builder()
            .url("$base/dvr/list")
            .header("Authorization", "Bearer $tok")
            .header("x-user-id", requireUserId())
            .get()
            .build()
        return try {
            execute(req).use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code == 401) {
                    return CloudResult.Err(401, "Unauthorized — check DVR API token in R2 Settings or local.properties.", isUnauthorized = true)
                }
                if (!resp.isSuccessful) {
                    return CloudResult.Err(resp.code, "R2 list failed (HTTP ${resp.code}): ${text.take(160)}")
                }
                val parsed = parseListJson(text)
                CloudResult.Ok(parsed.sortedByDescending { it.modifiedTimeMs })
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "R2 list network error", retryable = true)
        }
    }

    override fun delete(accessToken: String, fileId: String): CloudResult<Unit> {
        val base = when (val b = requireBaseUrl()) {
            is CloudResult.Ok -> b.value
            is CloudResult.Err -> return b
        }
        val tok = when (val t = requireToken(accessToken)) {
            is CloudResult.Ok -> t.value
            is CloudResult.Err -> return t
        }
        val req = Request.Builder()
            .url("$base/dvr/objects/${encodePathSegment(fileId)}")
            .header("Authorization", "Bearer $tok")
            .header("x-user-id", requireUserId())
            .delete()
            .build()
        return try {
            execute(req).use { resp ->
                if (resp.code == 401) {
                    return CloudResult.Err(401, "Unauthorized — check DVR API token in R2 Settings or local.properties.", isUnauthorized = true)
                }
                if (resp.isSuccessful || resp.code == 204 || resp.code == 404) {
                    CloudResult.Ok(Unit)
                } else {
                    CloudResult.Err(resp.code, "R2 delete failed (HTTP ${resp.code})")
                }
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "R2 delete error", retryable = true)
        }
    }

    internal fun parseListJson(text: String): List<CloudFile> {
        val arr = try {
            if (text.trimStart().startsWith("[")) {
                JSONArray(text)
            } else {
                val obj = JSONObject(text)
                obj.optJSONArray("objects") ?: obj.optJSONArray("items") ?: obj.optJSONArray("files") ?: JSONArray()
            }
        } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<CloudFile>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val key = o.optString("key").ifBlank { o.optString("id") }
            if (key.isBlank()) continue
            val size = o.optLong("size", o.optLong("sizeBytes", 0L))
            val uploadedMs = o.optLong("uploadedMs", o.optLong("modifiedTimeMs", 0L))
            out.add(
                CloudFile(
                    id = key,
                    name = key.substringAfterLast('/'),
                    sizeBytes = size,
                    mimeType = if (key.endsWith(".mp4", true)) "video/mp4" else "video/mp2t",
                    modifiedTimeMs = uploadedMs,
                    sha256Checksum = o.optString("etag").ifBlank { null }
                )
            )
        }
        return out
    }

    internal fun encodeParam(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun encodePathSegment(key: String): String =
        key.trimStart('/').split('/').joinToString("/") { encodeParam(it) }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val slash = header.lastIndexOf('/')
        if (slash < 0 || slash + 1 >= header.length) return null
        return header.substring(slash + 1).trim().takeIf { it != "*" }?.toLongOrNull()
    }
}
