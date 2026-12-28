package com.frank.cleantvplayer.cloud

import com.frank.cleantvplayer.BuildConfig
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Google Drive REST API v3 implementation using raw OkHttp only.
 * Scope is strictly `https://www.googleapis.com/auth/drive.file` (least privilege).
 */
object GoogleDriveProvider : CloudProvider {
    override val providerId: String = "gdrive"
    override val displayName: String = "Google Drive"

    const val SCOPE_DRIVE_FILE = "https://www.googleapis.com/auth/drive.file"
    const val CHUNK_SIZE_8_MIB = 8 * 1024 * 1024 // 32 * 256 KiB
    const val FOLDER_DVR = "DaoTV DVR"
    const val FOLDER_BACKUPS = "DaoTV Backups"

    private const val DEVICE_CODE_URL = "https://oauth2.googleapis.com/device/code"
    private const val TOKEN_URL = "https://oauth2.googleapis.com/token"
    private const val DRIVE_API = "https://www.googleapis.com/drive/v3"
    private const val DRIVE_UPLOAD = "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id,name,size,mimeType,modifiedTime,sha256Checksum"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val OCTET_MEDIA = "application/octet-stream".toMediaType()

    internal val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    internal val streamClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun clientId(): String = BuildConfig.GOOGLE_DRIVE_CLIENT_ID.trim()
    private fun clientSecret(): String = BuildConfig.GOOGLE_DRIVE_CLIENT_SECRET.trim()

    override fun isConfigured(): Boolean = clientId().isNotBlank() && clientSecret().isNotBlank()

    override fun authStart(): CloudResult<DeviceAuthSession> {
        if (!isConfigured()) {
            return CloudResult.Err(
                400,
                "Google Drive OAuth client ID/secret not configured in local.properties."
            )
        }
        val body = FormBody.Builder()
            .add("client_id", clientId())
            .add("scope", SCOPE_DRIVE_FILE)
            .build()
        val req = Request.Builder().url(DEVICE_CODE_URL).post(body).build()
        return executeJson(req) { json ->
            val deviceCode = json.str("device_code") ?: return@executeJson CloudResult.Err(500, "Missing device_code")
            val userCode = json.str("user_code") ?: return@executeJson CloudResult.Err(500, "Missing user_code")
            val verifyUrl = json.str("verification_url") ?: "https://www.google.com/device"
            val expiresIn = json.int("expires_in", 1800)
            val interval = json.int("interval", 5).coerceAtLeast(3)
            CloudResult.Ok(DeviceAuthSession(deviceCode, userCode, verifyUrl, expiresIn, interval))
        }
    }

    override fun authPoll(deviceCode: String): CloudResult<AuthPollResult> {
        if (!isConfigured()) {
            return CloudResult.Err(400, "Google Drive OAuth client not configured.")
        }
        val body = FormBody.Builder()
            .add("client_id", clientId())
            .add("client_secret", clientSecret())
            .add("device_code", deviceCode)
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .build()
        val req = Request.Builder().url(TOKEN_URL).post(body).build()
        return try {
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val json = parseJsonObj(raw)
                if (resp.isSuccessful && json != null) {
                    val access = json.str("access_token")
                    if (!access.isNullOrBlank()) {
                        val refresh = json.str("refresh_token")
                        val expiresInSec = json.int("expires_in", 3600)
                        val expiresAt = System.currentTimeMillis() + (expiresInSec * 1000L)
                        return CloudResult.Ok(
                            AuthPollResult.Authorized(
                                TokenPair(access, refresh, expiresAt, json.str("scope"))
                            )
                        )
                    }
                }
                val err = json?.str("error").orEmpty()
                when (err) {
                    "authorization_pending" -> CloudResult.Ok(AuthPollResult.Pending)
                    "slow_down" -> CloudResult.Ok(AuthPollResult.SlowDown)
                    "access_denied" -> CloudResult.Ok(AuthPollResult.Denied("Access denied on phone/browser."))
                    "expired_token" -> CloudResult.Ok(AuthPollResult.Denied("Sign-in code expired. Try again."))
                    else -> CloudResult.Err(
                        resp.code,
                        json?.str("error_description") ?: "Auth poll failed (HTTP ${resp.code})"
                    )
                }
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Network error during auth", retryable = true)
        }
    }

    override fun refresh(refreshToken: String): CloudResult<TokenPair> {
        if (!isConfigured()) {
            return CloudResult.Err(400, "Google Drive OAuth client not configured.")
        }
        val body = FormBody.Builder()
            .add("client_id", clientId())
            .add("client_secret", clientSecret())
            .add("refresh_token", refreshToken)
            .add("grant_type", "refresh_token")
            .build()
        val req = Request.Builder().url(TOKEN_URL).post(body).build()
        return executeJson(req) { json ->
            val access = json.str("access_token")
                ?: return@executeJson CloudResult.Err(401, "Refresh failed: missing access_token", isUnauthorized = true)
            val expiresInSec = json.int("expires_in", 3600)
            CloudResult.Ok(
                TokenPair(
                    accessToken = access,
                    refreshToken = json.str("refresh_token") ?: refreshToken,
                    expiresAtMs = System.currentTimeMillis() + (expiresInSec * 1000L),
                    scope = json.str("scope")
                )
            )
        }
    }

    override fun quota(accessToken: String): CloudResult<CloudQuota> {
        val req = Request.Builder()
            .url("$DRIVE_API/about?fields=storageQuota")
            .header("Authorization", "Bearer $accessToken")
            .build()
        return executeJson(req) { json ->
            val sq = json.getAsJsonObject("storageQuota")
                ?: return@executeJson CloudResult.Err(500, "Missing storageQuota")
            val limit = sq.long("limit", 0L)
            val usage = sq.long("usage", 0L)
            val usageDrive = sq.long("usageInDrive", usage)
            CloudResult.Ok(CloudQuota(limit, usage, usageDrive))
        }
    }

    override fun ensureFolder(accessToken: String, name: String, parentId: String?): CloudResult<String> {
        val escaped = name.replace("'", "\\'")
        val parentClause = if (!parentId.isNullOrBlank()) " and '$parentId' in parents" else ""
        val q = "name='$escaped' and mimeType='application/vnd.google-apps.folder' and trashed=false$parentClause"
        val encQ = URLEncoder.encode(q, "UTF-8")
        val searchReq = Request.Builder()
            .url("$DRIVE_API/files?q=$encQ&fields=files(id,name)&pageSize=5")
            .header("Authorization", "Bearer $accessToken")
            .build()
        when (val found = executeJson(searchReq) { json ->
            val arr = json.getAsJsonArray("files")
            val firstId = if (arr != null && arr.size() > 0) arr[0].asJsonObject.str("id") else null
            CloudResult.Ok(firstId)
        }) {
            is CloudResult.Ok -> if (!found.value.isNullOrBlank()) return CloudResult.Ok(found.value)
            is CloudResult.Err -> return found
        }

        val meta = JsonObject().apply {
            addProperty("name", name)
            addProperty("mimeType", "application/vnd.google-apps.folder")
            if (!parentId.isNullOrBlank()) {
                val parents = com.google.gson.JsonArray().apply { add(parentId) }
                add("parents", parents)
            }
        }
        val createReq = Request.Builder()
            .url("$DRIVE_API/files?fields=id")
            .header("Authorization", "Bearer $accessToken")
            .post(meta.toString().toRequestBody(JSON_MEDIA))
            .build()
        return executeJson(createReq) { json ->
            val id = json.str("id") ?: return@executeJson CloudResult.Err(500, "Failed to create folder '$name'")
            CloudResult.Ok(id)
        }
    }

    override fun createResumableSession(
        accessToken: String,
        parentFolderId: String,
        fileName: String,
        mimeType: String,
        totalBytes: Long
    ): CloudResult<String> {
        val meta = JsonObject().apply {
            addProperty("name", fileName)
            add("parents", com.google.gson.JsonArray().apply { add(parentFolderId) })
        }
        val req = Request.Builder()
            .url(DRIVE_UPLOAD)
            .header("Authorization", "Bearer $accessToken")
            .header("X-Upload-Content-Type", mimeType)
            .header("X-Upload-Content-Length", totalBytes.toString())
            .post(meta.toString().toRequestBody(JSON_MEDIA))
            .build()
        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return mapHttpError(resp.code, resp.body?.string().orEmpty())
                }
                val sessionUri = resp.header("Location")
                    ?: return CloudResult.Err(500, "Drive did not return resumable Location header")
                CloudResult.Ok(sessionUri)
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Network error starting upload", retryable = true)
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
        val total = file.length()
        if (total <= 0L) return CloudResult.Err(400, "Local file is empty")
        val alignedChunk = (chunkSizeBytes / (256 * 1024)).coerceAtLeast(1) * (256 * 1024)
        var offset = startOffset.coerceIn(0L, total)

        RandomAccessFile(file, "r").use { raf ->
            val buffer = ByteArray(alignedChunk)
            while (offset < total) {
                if (isCancelled()) return CloudResult.Err(-1, "Upload paused or cancelled", retryable = true)
                val toRead = minOf(alignedChunk.toLong(), total - offset).toInt()
                raf.seek(offset)
                raf.readFully(buffer, 0, toRead)
                val endInclusive = offset + toRead - 1L
                val chunkStartMs = System.currentTimeMillis()

                val chunkBody = buffer.copyOf(toRead).toRequestBody(OCTET_MEDIA)
                val req = Request.Builder()
                    .url(sessionUri)
                    .header("Authorization", "Bearer $accessToken")
                    .header("Content-Range", "bytes $offset-$endInclusive/$total")
                    .put(chunkBody)
                    .build()

                val res = try {
                    httpClient.newCall(req).execute().use { resp ->
                        when (resp.code) {
                            200, 201 -> {
                                val raw = resp.body?.string().orEmpty()
                                val json = parseJsonObj(raw)
                                val cloudFile = json?.toCloudFile()
                                    ?: return CloudResult.Err(500, "Upload finished but Drive response invalid")
                                onProgress(total, sessionUri)
                                return CloudResult.Ok(cloudFile)
                            }
                            308 -> {
                                val next = parseRangeHeaderNextOffset(resp.header("Range"))
                                    ?: (endInclusive + 1L)
                                offset = next.coerceIn(0L, total)
                                onProgress(offset, sessionUri)
                                null
                            }
                            404, 410 -> CloudResult.Err(resp.code, "Upload session expired", retryable = false)
                            else -> mapHttpError(resp.code, resp.body?.string().orEmpty())
                        }
                    }
                } catch (e: Exception) {
                    CloudResult.Err(0, e.message ?: "Network error during upload", retryable = true)
                }

                if (res != null) return res

                // Optional bandwidth cap throttling (keeps live playback smooth)
                if (maxBytesPerSec > 0L) {
                    val elapsedMs = (System.currentTimeMillis() - chunkStartMs).coerceAtLeast(1L)
                    val targetMs = (toRead.toLong() * 1000L) / maxBytesPerSec
                    val sleepMs = targetMs - elapsedMs
                    if (sleepMs > 0L) {
                        var slept = 0L
                        while (slept < sleepMs && !isCancelled()) {
                            val step = minOf(250L, sleepMs - slept)
                            Thread.sleep(step)
                            slept += step
                        }
                    }
                }
            }
        }
        return CloudResult.Err(500, "Upload ended without Drive finalization")
    }

    /** Small JSON upload (sidecar metadata or settings backup). */
    fun uploadJsonSmall(
        accessToken: String,
        parentFolderId: String,
        fileName: String,
        jsonContent: String
    ): CloudResult<CloudFile> {
        val bytes = jsonContent.toByteArray(Charsets.UTF_8)
        val session = when (val s = createResumableSession(
            accessToken, parentFolderId, fileName, "application/json", bytes.size.toLong()
        )) {
            is CloudResult.Ok -> s.value
            is CloudResult.Err -> return s
        }
        val req = Request.Builder()
            .url(session)
            .header("Authorization", "Bearer $accessToken")
            .header("Content-Range", "bytes 0-${bytes.size - 1}/${bytes.size}")
            .put(bytes.toRequestBody(JSON_MEDIA))
            .build()
        return executeJson(req) { json ->
            val cf = json.toCloudFile() ?: return@executeJson CloudResult.Err(500, "Invalid Drive upload response")
            CloudResult.Ok(cf)
        }
    }

    override fun openRange(
        accessToken: String,
        fileId: String,
        rangeStart: Long,
        rangeEndInclusive: Long?
    ): CloudResult<RangeResponse> {
        val rangeVal = if (rangeEndInclusive != null && rangeEndInclusive >= rangeStart) {
            "bytes=$rangeStart-$rangeEndInclusive"
        } else {
            "bytes=$rangeStart-"
        }
        val req = Request.Builder()
            .url("$DRIVE_API/files/$fileId?alt=media")
            .header("Authorization", "Bearer $accessToken")
            .header("Range", rangeVal)
            .build()
        return try {
            val resp = streamClient.newCall(req).execute()
            if (resp.code == 200 || resp.code == 206) {
                val body = resp.body
                if (body == null) {
                    resp.close()
                    return CloudResult.Err(500, "Empty Drive media response")
                }
                val contentRange = resp.header("Content-Range")
                val totalSize = parseTotalFromContentRange(contentRange) ?: body.contentLength()
                CloudResult.Ok(
                    RangeResponse(
                        code = resp.code,
                        contentLength = body.contentLength(),
                        totalSize = totalSize,
                        stream = body.byteStream(),
                        closeAction = { resp.close() }
                    )
                )
            } else {
                val errBody = resp.body?.string().orEmpty()
                val code = resp.code
                resp.close()
                mapHttpError(code, errBody)
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Network error streaming from Drive", retryable = true)
        }
    }

    fun downloadText(accessToken: String, fileId: String): CloudResult<String> {
        val req = Request.Builder()
            .url("$DRIVE_API/files/$fileId?alt=media")
            .header("Authorization", "Bearer $accessToken")
            .build()
        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return mapHttpError(resp.code, resp.body?.string().orEmpty())
                CloudResult.Ok(resp.body?.string().orEmpty())
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Network error downloading file", retryable = true)
        }
    }

    override fun list(accessToken: String, folderId: String, pageSize: Int): CloudResult<List<CloudFile>> {
        val q = "'$folderId' in parents and trashed=false"
        val encQ = URLEncoder.encode(q, "UTF-8")
        val req = Request.Builder()
            .url("$DRIVE_API/files?q=$encQ&fields=files(id,name,size,mimeType,modifiedTime,sha256Checksum)&pageSize=${pageSize.coerceIn(1, 1000)}&orderBy=modifiedTime%20desc")
            .header("Authorization", "Bearer $accessToken")
            .build()
        return executeJson(req) { json ->
            val arr = json.getAsJsonArray("files") ?: return@executeJson CloudResult.Ok(emptyList())
            val out = mutableListOf<CloudFile>()
            for (i in 0 until arr.size()) {
                arr[i].asJsonObject.toCloudFile()?.let { out.add(it) }
            }
            CloudResult.Ok(out)
        }
    }

    override fun delete(accessToken: String, fileId: String): CloudResult<Unit> {
        val req = Request.Builder()
            .url("$DRIVE_API/files/$fileId")
            .header("Authorization", "Bearer $accessToken")
            .delete()
            .build()
        return try {
            httpClient.newCall(req).execute().use { resp ->
                if (resp.isSuccessful || resp.code == 404) {
                    CloudResult.Ok(Unit)
                } else {
                    mapHttpError(resp.code, resp.body?.string().orEmpty())
                }
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Network error deleting file", retryable = true)
        }
    }

    private fun <T> executeJson(req: Request, parser: (JsonObject) -> CloudResult<T>): CloudResult<T> {
        return try {
            httpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return mapHttpError(resp.code, raw)
                val obj = parseJsonObj(raw) ?: return CloudResult.Err(500, "Invalid JSON from Drive")
                parser(obj)
            }
        } catch (e: Exception) {
            CloudResult.Err(0, e.message ?: "Network error", retryable = true)
        }
    }

    private fun mapHttpError(code: Int, rawBody: String): CloudResult.Err {
        val msg = extractDriveErrorMessage(rawBody) ?: "HTTP $code"
        val isQuota = code == 507 ||
            rawBody.contains("storageQuotaExceeded", ignoreCase = true) ||
            rawBody.contains("quota", ignoreCase = true) && code == 403
        val retryable = code == 429 || code in 500..599
        return CloudResult.Err(
            code = code,
            message = if (isQuota) "Google Drive storage full: $msg" else msg,
            retryable = retryable && !isQuota,
            isUnauthorized = code == 401,
            isQuotaExceeded = isQuota
        )
    }

    private fun extractDriveErrorMessage(raw: String): String? {
        val obj = parseJsonObj(raw) ?: return raw.take(160).takeIf { it.isNotBlank() }
        obj.getAsJsonObject("error")?.let { err ->
            err.str("message")?.let { return it }
        }
        return obj.str("error_description") ?: obj.str("error")
    }

    private fun parseJsonObj(raw: String): JsonObject? =
        runCatching { JsonParser.parseString(raw).asJsonObject }.getOrNull()

    private fun parseRangeHeaderNextOffset(rangeHeader: String?): Long? {
        if (rangeHeader.isNullOrBlank()) return null
        val end = Regex("bytes=\\d+-(\\d+)").find(rangeHeader)?.groupValues?.getOrNull(1)?.toLongOrNull()
        return end?.plus(1L)
    }

    private fun parseTotalFromContentRange(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        return Regex("bytes \\d+-\\d+/(\\d+)").find(header)?.groupValues?.getOrNull(1)?.toLongOrNull()
    }

    private fun JsonObject.str(key: String): String? =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asString

    private fun JsonObject.int(key: String, def: Int): Int =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asInt ?: def

    private fun JsonObject.long(key: String, def: Long): Long =
        get(key)?.takeIf { !it.isJsonNull && it.isJsonPrimitive }?.asLong ?: def

    private fun JsonObject.toCloudFile(): CloudFile? {
        val id = str("id") ?: return null
        val name = str("name") ?: id
        val size = str("size")?.toLongOrNull() ?: long("size", 0L)
        val modMs = parseRfc3339(str("modifiedTime"))
        return CloudFile(
            id = id,
            name = name,
            sizeBytes = size,
            mimeType = str("mimeType"),
            modifiedTimeMs = modMs,
            sha256Checksum = str("sha256Checksum")
        )
    }

    private fun parseRfc3339(value: String?): Long {
        if (value.isNullOrBlank()) return 0L
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return runCatching { fmt.parse(value)?.time ?: 0L }.getOrElse {
            val fallback = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            runCatching { fallback.parse(value)?.time ?: 0L }.getOrDefault(0L)
        }
    }
}
