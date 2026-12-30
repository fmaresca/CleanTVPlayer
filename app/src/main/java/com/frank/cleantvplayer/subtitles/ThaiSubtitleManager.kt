package com.frank.cleantvplayer.subtitles

import android.app.AlertDialog
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.util.Log
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.util.AtomicFileHelper
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

class ThaiSubtitleManager(
    private val config: SubtitlePipelineConfig = SubtitlePipelineConfig(),
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val cacheDir: File? = null,
    private val gson: Gson = Gson(),
    private val retryBaseDelayMs: Long = 1000L,
    private val providerHosts: Set<String> = emptySet(),
    private val providerHeadersProvider: (() -> Map<String, String>)? = null,
    private val onRefreshProviderAuth: (suspend () -> Boolean)? = null
) {
    private class SubtitleHttpException(val code: Int, override val message: String) : RuntimeException(message)

    private fun logSubtitleHttp(tier: String, rawUrl: String, status: Int?, hasAuth: Boolean, note: String = "") {
        val parsed = rawUrl.toHttpUrlOrNull()
        val host = parsed?.host ?: "invalid-host"
        val path = parsed?.encodedPath ?: "/"
        val msg = buildString {
            append("[$tier] host=").append(host)
            append(" path=").append(path)
            append(" status=").append(status?.toString() ?: "err")
            append(" hasAuth=").append(hasAuth)
            if (note.isNotBlank()) append(" (").append(note).append(")")
        }
        // verbose subtitle trace omitted in release builds
    }

    private fun isProviderHost(rawUrl: String): Boolean {
        val host = rawUrl.toHttpUrlOrNull()?.host?.lowercase(Locale.US)?.trimEnd('.') ?: return false
        return providerHosts.any { configured ->
            val clean = configured.lowercase(Locale.US).trimEnd('.')
            clean.isNotEmpty() && (host == clean || host.endsWith(".$clean"))
        }
    }

    private val geminiHttpClient: OkHttpClient by lazy {
        httpClient.newBuilder()
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    interface SubtitleCallback {
        fun onSubtitleReady(uri: Uri, label: String, language: String, config: MediaItem.SubtitleConfiguration)
        fun onStatusChanged(status: SubtitleStatus) {}
    }

    /**
     * Executes the 3-tier cascading Thai subtitle pipeline:
     * Tier 1: SubDL API v2 (unpack_files[])
     * Tier 2: OpenSubtitles REST API v1 (moviehash -> tmdb_id -> imdb_id -> query)
     * Tier 3: English .srt + Gemini (gemini-2.5-flash) AI translation with local cache
     */
    suspend fun fetchThaiSubtitle(
        query: SubtitleSearchQuery,
        outputDir: File,
        onStatus: (SubtitleStatus) -> Unit = {}
    ): SubtitlePipelineResult? = withContext(Dispatchers.IO) {
        if (!outputDir.exists()) outputDir.mkdirs()

        onStatus(SubtitleStatus.Searching("Searching Thai subtitles..."))
        var authErrorMsg: String? = null
        var networkErrorMsg: String? = null
        var lastErrorType: SubtitleErrorType? = null

        // Tier 1: SubDL API v1
        val tier1Result = try {
            fetchFromSubdl(query, language = "TH", outputDir = outputDir)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: SubtitleSizeExceededException) {
            val (t, msg) = classifySubtitleError(err, provider = "SubDL")
            lastErrorType = t
            networkErrorMsg = msg
            null
        } catch (err: SubtitleHttpException) {
            val (t, msg) = classifySubtitleError(err, httpCode = err.code, provider = "SubDL")
            lastErrorType = t
            authErrorMsg = if (t == SubtitleErrorType.AUTH_QUOTA) err.message else msg
            onStatus(SubtitleStatus.Searching(err.message))
            null
        } catch (ioe: java.io.IOException) {
            val (t, msg) = classifySubtitleError(ioe, provider = "SubDL")
            lastErrorType = t
            networkErrorMsg = msg
            null
        } catch (_: Exception) {
            null
        }
        if (tier1Result != null) {
            onStatus(SubtitleStatus.Loaded(tier1Result.label, tier1Result.source, "Thai subtitles loaded"))
            return@withContext tier1Result
        }

        // Tier 2: OpenSubtitles REST API v1 (triggered only when Tier 1 returns zero valid Thai .srt)
        val tier2Result = try {
            fetchFromOpenSubtitles(query, language = "th", outputDir = outputDir)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: SubtitleSizeExceededException) {
            val (t, msg) = classifySubtitleError(err, provider = "OpenSubtitles")
            lastErrorType = t
            networkErrorMsg = msg
            null
        } catch (err: SubtitleHttpException) {
            val (t, msg) = classifySubtitleError(err, httpCode = err.code, provider = "OpenSubtitles")
            lastErrorType = t
            authErrorMsg = if (t == SubtitleErrorType.AUTH_QUOTA) err.message else msg
            onStatus(SubtitleStatus.Searching(err.message))
            null
        } catch (ioe: java.io.IOException) {
            val (t, msg) = classifySubtitleError(ioe, provider = "OpenSubtitles")
            if (lastErrorType == null) lastErrorType = t
            networkErrorMsg = networkErrorMsg ?: msg
            null
        } catch (_: Exception) {
            null
        }
        if (tier2Result != null) {
            onStatus(SubtitleStatus.Loaded(tier2Result.label, tier2Result.source, "Thai subtitles loaded"))
            return@withContext tier2Result
        }

        // Tier 3: English .srt + Gemini AI Translation (triggered only when Tier 1 and Tier 2 return zero Thai subtitles)
        val cachedFile = resolveTranslationCacheFile(query, outputDir)
        if (cachedFile.exists() && cachedFile.length() > 0L) {
            runCatching { cachedFile.setLastModified(System.currentTimeMillis()) }
            val normalizedCache = SubtitleEncodingNormalizer.ensureThaiUtf8File(cachedFile, outputDir)
            val label = "${query.title} [TH AI Cached]"
            onStatus(SubtitleStatus.Loaded(label, SubtitleSource.AI_TRANSLATED_CACHED, "Thai subtitles loaded"))
            return@withContext SubtitlePipelineResult(
                file = normalizedCache,
                label = label,
                language = "th",
                source = SubtitleSource.AI_TRANSLATED_CACHED
            )
        }

        if (config.geminiApiKey.isBlank()) {
            when {
                authErrorMsg != null -> {
                    com.frank.cleantvplayer.util.DeviceCapabilities.lastErrorClass =
                        "Subtitle:${lastErrorType?.label ?: "Auth/Quota"}"
                    onStatus(SubtitleStatus.Error(authErrorMsg))
                }
                networkErrorMsg != null -> {
                    com.frank.cleantvplayer.util.DeviceCapabilities.lastErrorClass =
                        "Subtitle:${lastErrorType?.label ?: "Network"}"
                    onStatus(SubtitleStatus.Error(networkErrorMsg))
                }
                config.subdlApiKey.isBlank() && config.openSubtitlesApiKey.isBlank() -> onStatus(
                    SubtitleStatus.NotFound(
                        "No Thai subtitles found. SubDL/OpenSubtitles not configured; add keys in Options & Settings → Subtitle API Keys, or import a local .srt."
                    )
                )
                else -> onStatus(
                    SubtitleStatus.NotFound(
                        "No Thai subtitles found on SubDL/OpenSubtitles. Add an optional Gemini API key in Options & Settings → Subtitle API Keys for AI translation, or import a local .srt."
                    )
                )
            }
            return@withContext null
        }

        onStatus(SubtitleStatus.Translating("Translating English track to Thai..."))

        val englishResult = try {
            fetchEnglishSubtitle(query, outputDir)
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: SubtitleHttpException) {
            authErrorMsg = err.message
            null
        } catch (ioe: java.io.IOException) {
            networkErrorMsg = networkErrorMsg ?: "Network error while fetching English subtitles"
            null
        } catch (_: Exception) {
            null
        }

        if (englishResult == null) {
            when {
                authErrorMsg != null -> onStatus(SubtitleStatus.Error(authErrorMsg))
                networkErrorMsg != null -> onStatus(SubtitleStatus.Error(networkErrorMsg))
                else -> onStatus(SubtitleStatus.NotFound("No Thai or English subtitles found"))
            }
            return@withContext null
        }

        val translatedFile = try {
            translateSrtFileToThai(englishResult.file, cachedFile, onStatus)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        } finally {
            // Delete temporary English .srt after translation attempt
            runCatching {
                if (englishResult.file.absolutePath != cachedFile.absolutePath) {
                    englishResult.file.delete()
                }
            }
        }

        if (translatedFile != null && translatedFile.exists() && translatedFile.length() > 0L) {
            val label = "${query.title} [TH AI]"
            onStatus(SubtitleStatus.Loaded(label, SubtitleSource.AI_TRANSLATED, "Thai subtitles loaded"))
            return@withContext SubtitlePipelineResult(
                file = translatedFile,
                label = label,
                language = "th",
                source = SubtitleSource.AI_TRANSLATED
            )
        }

        onStatus(SubtitleStatus.Error("Failed to translate English subtitles to Thai"))
        null
    }

    // --- Tier 1: SubDL API v1 ---

    internal fun searchSubdlCandidates(query: SubtitleSearchQuery, language: String): List<SubtitleCandidate> {
        if (config.subdlApiKey.isBlank()) {
            logSubtitleHttp("SubDL", config.subdlBaseUrl, null, hasAuth = false, note = "skipped: missing api key")
            return emptyList()
        }
        val searchKeys = buildList {
            query.tmdbId?.trim()?.takeIf { it.isNotEmpty() }?.let { add("tmdb_id" to it) }
            query.imdbId?.trim()?.takeIf { it.isNotEmpty() }?.let { add("imdb_id" to it) }
            cleanTitleForSearch(query.title).takeIf { it.isNotEmpty() }?.let { add("film_name" to it) }
        }
        for ((paramName, paramValue) in searchKeys) {
            val candidates = executeSubdlSearch(paramName, paramValue, query, language)
            if (candidates.isNotEmpty()) return candidates
        }
        return emptyList()
    }

    private fun executeSubdlSearch(
        paramName: String,
        paramValue: String,
        query: SubtitleSearchQuery,
        language: String
    ): List<SubtitleCandidate> {
        val urlBuilder = "${config.subdlBaseUrl.trimEnd('/')}/api/v1/subtitles".toHttpUrlOrNull()
            ?.newBuilder() ?: return emptyList()

        if (config.subdlApiKey.isNotBlank()) {
            urlBuilder.addQueryParameter("api_key", config.subdlApiKey)
        }
        urlBuilder.addQueryParameter(paramName, paramValue)
        urlBuilder.addQueryParameter("languages", language.uppercase())
        urlBuilder.addQueryParameter("unpack", "1")
        if (query.isSeries) {
            urlBuilder.addQueryParameter("type", "tv")
            query.season?.let { urlBuilder.addQueryParameter("season_number", it.toString()) }
            query.episode?.let { urlBuilder.addQueryParameter("episode_number", it.toString()) }
        } else {
            urlBuilder.addQueryParameter("type", "movie")
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("User-Agent", config.userAgent)
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(request).execute().use { response ->
            logSubtitleHttp("SubDL-Search", request.url.toString(), response.code, hasAuth = config.subdlApiKey.isNotBlank())
            if (!response.isSuccessful) {
                val errBody = response.body?.string().orEmpty()
                when (response.code) {
                    402 -> throw SubtitleHttpException(402, "SubDL paid API key required (paid_api_required)")
                    401, 403 -> throw SubtitleHttpException(response.code, "SubDL authentication failed (HTTP ${response.code})")
                    else -> if (errBody.contains("paid_api_required", ignoreCase = true)) {
                        throw SubtitleHttpException(response.code, "SubDL paid API key required (paid_api_required)")
                    }
                }
                return emptyList()
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()
            return parseSubdlResponse(body, query, language)
        }
    }

    internal fun parseSubdlResponse(
        jsonBody: String,
        query: SubtitleSearchQuery,
        targetLanguage: String
    ): List<SubtitleCandidate> {
        val parsed = runCatching {
            gson.fromJson(jsonBody, SubdlSearchResponse::class.java)
        }.getOrNull() ?: return emptyList()

        val candidates = mutableListOf<SubtitleCandidate>()
        for (entry in parsed.subtitles) {
            val entryRelease = entry.releaseName.orEmpty()
            if (entry.unpackFiles.isNotEmpty()) {
                for (unpacked in entry.unpackFiles) {
                    val fileName = unpacked.fileName.orEmpty()
                    val rawUrl = unpacked.url.orEmpty()
                    if (rawUrl.isBlank()) continue
                    val cleanPath = rawUrl.substringBefore('?')
                    val isSupportedSub = fileName.endsWith(".srt", ignoreCase = true) ||
                        fileName.endsWith(".vtt", ignoreCase = true) ||
                        cleanPath.endsWith(".srt", ignoreCase = true) ||
                        cleanPath.endsWith(".vtt", ignoreCase = true)
                    if (!isSupportedSub) continue

                    val lang = unpacked.langOrDefault(entry.language ?: targetLanguage)
                    if (!matchesLanguage(lang, targetLanguage)) continue

                    if (query.isSeries && !matchesEpisodeIfSpecified(fileName, unpacked.season ?: entry.season, unpacked.episode ?: entry.episode, query.season, query.episode)) {
                        continue
                    }

                    candidates.add(
                        SubtitleCandidate(
                            label = fileName.ifBlank { entryRelease.ifBlank { "SubDL ($targetLanguage)" } },
                            downloadUrl = resolveSubdlDownloadUrl(rawUrl),
                            source = SubtitleSource.SUBDL,
                            language = lang.lowercase(),
                            downloadCount = entry.downloadCount,
                            releaseName = "$entryRelease $fileName".trim(),
                            isZipArchive = false
                        )
                    )
                }
            } else {
                val rawUrl = entry.url.orEmpty()
                if (rawUrl.isBlank()) continue
                val cleanUrlPath = rawUrl.substringBefore('?')
                val isSupportedSub = cleanUrlPath.endsWith(".srt", ignoreCase = true) ||
                    cleanUrlPath.endsWith(".vtt", ignoreCase = true)
                val isZip = cleanUrlPath.endsWith(".zip", ignoreCase = true)
                if (!isSupportedSub && !isZip) continue

                val lang = entry.language ?: targetLanguage
                if (!matchesLanguage(lang, targetLanguage)) continue

                candidates.add(
                    SubtitleCandidate(
                        label = entryRelease.ifBlank { "SubDL ($targetLanguage)" },
                        downloadUrl = resolveSubdlDownloadUrl(rawUrl),
                        source = SubtitleSource.SUBDL,
                        language = lang.lowercase(),
                        downloadCount = entry.downloadCount,
                        releaseName = entryRelease,
                        isZipArchive = isZip
                    )
                )
            }
        }

        return rankCandidates(candidates, query)
    }

    private suspend fun fetchFromSubdl(
        query: SubtitleSearchQuery,
        language: String,
        outputDir: File
    ): SubtitlePipelineResult? {
        val candidates = searchSubdlCandidates(query, language)
        for (candidate in candidates) {
            val file = downloadAndNormalizeCandidate(candidate, query, outputDir)
            if (file != null) {
                return SubtitlePipelineResult(
                    file = file,
                    label = candidate.label,
                    language = language.lowercase(),
                    source = SubtitleSource.SUBDL
                )
            }
        }
        return null
    }

    // --- Tier 2: OpenSubtitles REST API v1 ---

    internal fun searchOpenSubtitlesCandidates(
        query: SubtitleSearchQuery,
        language: String
    ): List<SubtitleCandidate> {
        if (config.openSubtitlesApiKey.isBlank()) {
            logSubtitleHttp("OpenSubtitles", config.openSubtitlesBaseUrl, null, hasAuth = false, note = "skipped: missing api key")
            return emptyList()
        }
        val movieHash = query.localMediaPath
            ?.takeIf { it.isNotBlank() }
            ?.let { rawPath ->
                val resolvedPath = if (rawPath.startsWith("file://", ignoreCase = true)) {
                    runCatching { java.net.URI(rawPath).path }.getOrNull() ?: rawPath.removePrefix("file://")
                } else {
                    rawPath
                }
                OpenSubtitlesHasher.computeMovieHash(File(resolvedPath))
            }

        val searchSteps = buildList {
            if (!movieHash.isNullOrBlank()) {
                add(Triple("moviehash", movieHash, false))
            }
            query.tmdbId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add(Triple("tmdb_id", it, query.isSeries))
            }
            query.imdbId?.trim()?.takeIf { it.isNotEmpty() }?.let {
                add(Triple("imdb_id", it.removePrefix("tt"), query.isSeries))
            }
            cleanTitleForSearch(query.title).takeIf { it.isNotEmpty() }?.let {
                add(Triple("query", it, query.isSeries))
            }
        }

        for ((paramName, paramValue, includeEpisode) in searchSteps) {
            val candidates = executeOpenSubtitlesSearch(paramName, paramValue, includeEpisode, query, language)
            if (candidates.isNotEmpty()) return candidates
        }
        return emptyList()
    }

    private fun executeOpenSubtitlesSearch(
        paramName: String,
        paramValue: String,
        includeEpisode: Boolean,
        query: SubtitleSearchQuery,
        language: String
    ): List<SubtitleCandidate> {
        val urlBuilder = "${config.openSubtitlesBaseUrl.trimEnd('/')}/api/v1/subtitles".toHttpUrlOrNull()
            ?.newBuilder() ?: return emptyList()

        urlBuilder.addQueryParameter("languages", language.lowercase())
        urlBuilder.addQueryParameter(paramName, paramValue)
        if (includeEpisode) {
            query.season?.let { urlBuilder.addQueryParameter("season_number", it.toString()) }
            query.episode?.let { urlBuilder.addQueryParameter("episode_number", it.toString()) }
        }

        val request = Request.Builder()
            .url(urlBuilder.build())
            .header("Api-Key", config.openSubtitlesApiKey)
            .header("User-Agent", config.userAgent)
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(request).execute().use { response ->
            logSubtitleHttp("OpenSubtitles-Search", request.url.toString(), response.code, hasAuth = config.openSubtitlesApiKey.isNotBlank())
            if (!response.isSuccessful) {
                if (response.code == 401 || response.code == 403) {
                    throw SubtitleHttpException(response.code, "OpenSubtitles authentication failed (HTTP ${response.code})")
                }
                if (response.code == 429) {
                    throw SubtitleHttpException(response.code, formatQuotaMessage(response.code, "OpenSubtitles"))
                }
                return emptyList()
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return emptyList()
            return parseOpenSubtitlesResponse(body, query, language)
        }
    }

    internal fun parseOpenSubtitlesResponse(
        jsonBody: String,
        query: SubtitleSearchQuery,
        targetLanguage: String
    ): List<SubtitleCandidate> {
        val parsed = runCatching {
            gson.fromJson(jsonBody, OpenSubtitlesSearchResponse::class.java)
        }.getOrNull() ?: return emptyList()

        val candidates = mutableListOf<SubtitleCandidate>()
        for (item in parsed.data) {
            val attrs = item.attributes ?: continue
            val lang = attrs.language ?: targetLanguage
            if (!matchesLanguage(lang, targetLanguage)) continue
            val file = attrs.files.firstOrNull { it.fileId > 0 } ?: continue
            val label = file.fileName?.takeIf { it.isNotBlank() }
                ?: attrs.release?.takeIf { it.isNotBlank() }
                ?: "OpenSubtitles ($targetLanguage)"

            candidates.add(
                SubtitleCandidate(
                    label = label,
                    downloadUrl = "",
                    source = SubtitleSource.OPENSUBTITLES,
                    language = lang.lowercase(),
                    downloadCount = attrs.downloadCount,
                    releaseName = attrs.release.orEmpty(),
                    rating = attrs.ratings,
                    openSubtitlesFileId = file.fileId
                )
            )
        }
        return rankCandidates(candidates, query)
    }

    internal fun resolveOpenSubtitlesDownloadUrl(fileId: Int): String? {
        val url = "${config.openSubtitlesBaseUrl.trimEnd('/')}/api/v1/download"
        val payload = gson.toJson(OpenSubtitlesDownloadRequest(fileId = fileId))
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Api-Key", config.openSubtitlesApiKey)
            .header("User-Agent", config.userAgent)
            .header("Accept", "application/json")
            .build()

        httpClient.newCall(request).execute().use { response ->
            logSubtitleHttp("OpenSubtitles-Resolve", url, response.code, hasAuth = config.openSubtitlesApiKey.isNotBlank())
            if (!response.isSuccessful) {
                if (response.code == 401 || response.code == 403) {
                    throw SubtitleHttpException(response.code, "OpenSubtitles authentication failed (HTTP ${response.code})")
                }
                if (response.code == 429) {
                    throw SubtitleHttpException(response.code, formatQuotaMessage(response.code, "OpenSubtitles"))
                }
                return null
            }
            val body = response.body?.string().orEmpty()
            if (body.isBlank()) return null
            val parsed = runCatching {
                gson.fromJson(body, OpenSubtitlesDownloadResponse::class.java)
            }.getOrNull() ?: return null
            return parsed.link?.takeIf { it.isNotBlank() }
        }
    }

    private suspend fun fetchFromOpenSubtitles(
        query: SubtitleSearchQuery,
        language: String,
        outputDir: File
    ): SubtitlePipelineResult? {
        val candidates = searchOpenSubtitlesCandidates(query, language)
        for (candidate in candidates) {
            val fileId = candidate.openSubtitlesFileId ?: continue
            val resolvedLink = resolveOpenSubtitlesDownloadUrl(fileId) ?: continue
            val resolvedCandidate = candidate.copy(downloadUrl = resolvedLink)
            val file = downloadAndNormalizeCandidate(resolvedCandidate, query, outputDir)
            if (file != null) {
                return SubtitlePipelineResult(
                    file = file,
                    label = candidate.label,
                    language = language.lowercase(),
                    source = SubtitleSource.OPENSUBTITLES
                )
            }
        }
        return null
    }

    // --- Tier 3: English .srt + Gemini AI Translation ---

    private suspend fun fetchEnglishSubtitle(query: SubtitleSearchQuery, outputDir: File): SubtitlePipelineResult? {
        val providerUrl = query.fallbackEnglishSubtitleUrl?.takeIf { it.isNotBlank() }
        if (providerUrl != null) {
            val providerCandidate = SubtitleCandidate(
                label = "${query.title}_provider_en",
                downloadUrl = providerUrl,
                source = SubtitleSource.LOCAL_FILE,
                language = "en"
            )
            val providerFile = try {
                downloadAndNormalizeCandidate(providerCandidate, query, outputDir)
            } catch (ce: CancellationException) {
                throw ce
            } catch (she: SubtitleHttpException) {
                throw she
            } catch (_: Exception) {
                null
            }
            if (providerFile != null) {
                return SubtitlePipelineResult(
                    file = providerFile,
                    label = providerCandidate.label,
                    language = "en",
                    source = SubtitleSource.LOCAL_FILE
                )
            }
        }
        val subdlEn = try {
            fetchFromSubdl(query, "EN", outputDir)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
        if (subdlEn != null) return subdlEn
        return try {
            fetchFromOpenSubtitles(query, "en", outputDir)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    suspend fun translateSrtFileToThai(
        englishFile: File,
        targetFile: File,
        onStatus: (SubtitleStatus) -> Unit = {}
    ): File {
        val normalizedEnglish = SubtitleEncodingNormalizer.normalizeToUtf8String(englishFile.readBytes())
        val cues = SrtParser.parse(normalizedEnglish)
        if (cues.isEmpty()) {
            throw IllegalStateException("English SRT contained no valid cues")
        }
        val translatedCues = translateCues(cues, onStatus)
        val formattedSrt = SrtParser.format(translatedCues)
        targetFile.parentFile?.mkdirs()
        AtomicFileHelper.writeTextAtomic(targetFile, formattedSrt)
        targetFile.parentFile?.let { dir ->
            pruneSubtitleCache(
                dir = dir,
                maxFiles = MAX_CACHE_FILES,
                maxBytes = MAX_CACHE_DIR_BYTES,
                preserveFile = targetFile,
                thaiCacheOnly = true
            )
        }
        return targetFile
    }

    internal suspend fun translateCues(
        cues: List<SrtCue>,
        onStatus: (SubtitleStatus) -> Unit = {}
    ): List<SrtCue> {
        val batchSize = config.translationBatchSize.coerceAtLeast(1)
        val chunks = cues.chunked(batchSize)
        val totalBatches = chunks.size
        val result = ArrayList<SrtCue>(cues.size)

        for ((batchIdx, chunk) in chunks.withIndex()) {
            currentCoroutineContext().ensureActive()
            onStatus(SubtitleStatus.Translating("Translating batch ${batchIdx + 1}/$totalBatches..."))
            val translatedTexts = translateBatchWithGemini(chunk)
            for ((idx, cue) in chunk.withIndex()) {
                val translated = translatedTexts[idx] ?: cue.text
                // Strictly preserve cue.index and cue.timestampLine untouched
                result.add(cue.copy(text = translated))
            }
        }
        return result
    }

    private suspend fun translateBatchWithGemini(batch: List<SrtCue>): Map<Int, String> {
        val inputItems = batch.mapIndexed { index, cue ->
            mapOf("i" to index, "text" to cue.text)
        }
        val prompt = buildString {
            appendLine("Translate the following subtitle dialogue lines from English to natural, conversational Thai.")
            appendLine("Rules:")
            appendLine("1. Return ONLY a JSON array of objects with keys \"i\" (integer index) and \"text\" (translated Thai string).")
            appendLine("2. Preserve line breaks (\\n) and any HTML/subtitle formatting tags like <i>...</i>.")
            appendLine("3. Keep the exact same number of items and the exact same \"i\" indices.")
            appendLine("4. Do not include timestamps or cue numbers.")
            appendLine()
            append(gson.toJson(inputItems))
        }

        val requestPayload = GeminiGenerateRequest(
            contents = listOf(GeminiContent(parts = listOf(GeminiPart(prompt)))),
            generationConfig = GeminiGenerationConfig(
                temperature = 0.2,
                responseMimeType = "application/json",
                thinkingConfig = GeminiThinkingConfig(0)
            )
        )

        val url = "${config.geminiBaseUrl.trimEnd('/')}/v1beta/models/${config.geminiModel}:generateContent"
        val requestBodyJson = gson.toJson(requestPayload)

        val maxAttempts = 3
        var lastError: Throwable? = null
        for (attempt in 0 until maxAttempts) {
            currentCoroutineContext().ensureActive()
            if (attempt > 0 && retryBaseDelayMs > 0L) {
                val delayMs = retryBaseDelayMs * (1L shl (attempt - 1))
                delay(delayMs)
            }

            val request = Request.Builder()
                .url(url)
                .post(requestBodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .header("x-goog-api-key", config.geminiApiKey)
                .header("Accept", "application/json")
                .build()

            try {
                geminiHttpClient.newCall(request).execute().use { response ->
                    if (response.code == 429 || response.code >= 500) {
                        lastError = SubtitleHttpException(response.code, "Gemini API returned HTTP ${response.code}")
                        return@use
                    }
                    if (response.code in 400..499) {
                        throw SubtitleHttpException(response.code, "Gemini API client error HTTP ${response.code}")
                    }
                    if (!response.isSuccessful) {
                        throw SubtitleHttpException(response.code, "Gemini API returned HTTP ${response.code}")
                    }
                    val body = response.body?.string().orEmpty()
                    val geminiResp = gson.fromJson(body, GeminiGenerateResponse::class.java)
                    val rawText = geminiResp?.candidates
                        ?.firstOrNull()
                        ?.content
                        ?.parts
                        ?.firstOrNull()
                        ?.text
                        ?.trim()
                        ?: throw IllegalStateException("Gemini API returned empty translation content")

                    return parseGeminiTranslationJson(rawText)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (he: SubtitleHttpException) {
                // Fail fast on non-retryable 4xx client errors (except 429)
                if (he.code in 400..499 && he.code != 429) {
                    throw he
                }
                if (attempt == maxAttempts - 1) throw he
                lastError = he
            } catch (ioe: java.io.IOException) {
                if (attempt == maxAttempts - 1) throw ioe
                lastError = ioe
            }
        }
        throw lastError ?: IllegalStateException("Gemini API failed after $maxAttempts attempts")
    }

    internal fun parseGeminiTranslationJson(rawText: String): Map<Int, String> {
        val cleaned = rawText
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()

        val jsonArray = JsonParser.parseString(cleaned).asJsonArray
        val map = mutableMapOf<Int, String>()
        for (element in jsonArray) {
            val obj = element.asJsonObject
            val idx = obj.get("i")?.asInt ?: continue
            val text = obj.get("text")?.asString ?: continue
            map[idx] = text
        }
        return map
    }

    // --- Download, Zip Extraction, Cache & Ranking Helpers ---

    private suspend fun downloadAndNormalizeCandidate(
        candidate: SubtitleCandidate,
        query: SubtitleSearchQuery,
        outputDir: File,
        allowAuthRefreshRetry: Boolean = true
    ): File? {
        if (candidate.downloadUrl.isBlank()) return null
        val useProviderSession = candidate.source == SubtitleSource.LOCAL_FILE || isProviderHost(candidate.downloadUrl)
        val providerHeaders = if (useProviderSession) {
            providerHeadersProvider?.invoke().orEmpty()
        } else {
            emptyMap()
        }

        val reqBuilder = Request.Builder().url(candidate.downloadUrl)
        if (providerHeaders.isNotEmpty()) {
            providerHeaders.forEach { (k, v) ->
                if (v.isNotBlank()) reqBuilder.header(k, v)
            }
            if (!providerHeaders.containsKey("User-Agent")) {
                reqBuilder.header("User-Agent", config.userAgent)
            }
        } else {
            reqBuilder.header("User-Agent", config.userAgent)
        }
        val hasAuth = providerHeaders.keys.any {
            it.equals("Authorization", ignoreCase = true) ||
                it.equals("X-Auth-Token", ignoreCase = true) ||
                it.equals("Cookie", ignoreCase = true)
        } || candidate.downloadUrl.contains("api_key=", ignoreCase = true)

        val request = reqBuilder.build()

        var shouldRetryWithFreshAuth = false
        val bytes = httpClient.newCall(request).execute().use { response ->
            logSubtitleHttp("Download-${candidate.source.name}", candidate.downloadUrl, response.code, hasAuth = hasAuth)
            if (!response.isSuccessful) {
                val errBody = runCatching { response.body?.string().orEmpty() }.getOrDefault("")
                when (response.code) {
                    402 -> throw SubtitleHttpException(402, "SubDL paid API key required (paid_api_required)")
                    401, 403 -> {
                        if (useProviderSession && allowAuthRefreshRetry && onRefreshProviderAuth != null) {
                            shouldRetryWithFreshAuth = true
                            return@use null
                        }
                        throw SubtitleHttpException(response.code, "Subtitle download auth failed (HTTP ${response.code})")
                    }
                    else -> if (errBody.contains("paid_api_required", ignoreCase = true)) {
                        throw SubtitleHttpException(response.code, "SubDL paid API key required (paid_api_required)")
                    }
                }
                return null
            }
            val bodyStream = response.body?.byteStream() ?: return null
            val tempDir = File(cacheDir ?: outputDir, "subtitles").apply { if (!exists()) mkdirs() }
            val tempFile = File.createTempFile("dl_", ".tmp", tempDir)
            streamToTempFile(bodyStream, tempFile, MAX_DOWNLOAD_BYTES.toLong())
        }

        if (shouldRetryWithFreshAuth) {
            val refreshed = runCatching { onRefreshProviderAuth?.invoke() == true }.getOrDefault(false)
            if (refreshed) {
                return downloadAndNormalizeCandidate(
                    candidate = candidate,
                    query = query,
                    outputDir = outputDir,
                    allowAuthRefreshRetry = false
                )
            }
            throw SubtitleHttpException(401, "Subtitle download auth failed after session refresh")
        }

        if (bytes == null || !bytes.exists() || bytes.length() == 0L) {
            bytes?.delete()
            return null
        }

        return try {
            val header = ByteArray(4)
            val headerRead = bytes.inputStream().use { it.read(header) }
            val isZip = candidate.isZipArchive || (headerRead >= 4 && isZipHeader(header))
            val extracted: Pair<String, ByteArray> = if (isZip) {
                extractSubtitleFromZipFile(bytes, query) ?: return null
            } else {
                val defaultFormat = detectSubtitleFormat(candidate.label)
                    ?: detectSubtitleFormat(candidate.downloadUrl.substringBefore('?'))
                    ?: SubtitleFormat.SRT
                defaultFormat.extension to bytes.readBytes()
            }

            val ext = extracted.first
            val subBytes = extracted.second
            val safeBase = candidate.label
                .removeSuffix(".srt")
                .removeSuffix(".vtt")
                .replace(Regex("[^a-zA-Z0-9._-]"), "_")
                .take(80)
            val rawFile = File(outputDir, "${candidate.source.name.lowercase()}_${safeBase}.$ext")
            rawFile.writeBytes(subBytes)
            pruneSubtitleCache(
                dir = bytes.parentFile ?: outputDir,
                preserveFile = bytes,
                thaiCacheOnly = true
            )
            val finalFile = SubtitleEncodingNormalizer.ensureThaiUtf8File(rawFile, outputDir)
            pruneSubtitleCache(
                dir = outputDir,
                maxFiles = MAX_CACHE_FILES,
                maxBytes = MAX_CACHE_DIR_BYTES,
                preserveFile = finalFile,
                thaiCacheOnly = true
            )
            finalFile
        } finally {
            bytes.delete()
        }
    }

    internal fun extractSrtFromZip(zipBytes: ByteArray, query: SubtitleSearchQuery): ByteArray? =
        extractSubtitleFromZip(zipBytes, query)?.second

    internal data class ZipSubtitleEntry(
        val name: String,
        val format: SubtitleFormat,
        val bytes: ByteArray
    )

    internal fun detectSubtitleFormat(entryName: String): SubtitleFormat? {
        val normalized = entryName.lowercase(Locale.US)
        return when {
            normalized.endsWith(".srt") -> SubtitleFormat.SRT
            normalized.endsWith(".vtt") -> SubtitleFormat.VTT
            else -> null
        }
    }

    internal fun readZipEntryBytes(
        zis: ZipInputStream,
        maxEntryBytes: Int,
        remainingTotalBytes: Int
    ): ByteArray {
        val baos = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        var entryBytes = 0
        while (true) {
            val read = zis.read(buffer)
            if (read <= 0) break
            entryBytes += read
            if (entryBytes > maxEntryBytes) {
                throw IllegalStateException("Subtitle ZIP entry exceeds $maxEntryBytes byte limit")
            }
            if (entryBytes > remainingTotalBytes) {
                throw IllegalStateException("Subtitle ZIP archive exceeds total byte limit")
            }
            baos.write(buffer, 0, read)
        }
        return baos.toByteArray()
    }

    internal fun selectZipSubtitleEntry(
        entries: List<ZipSubtitleEntry>,
        query: SubtitleSearchQuery
    ): ZipSubtitleEntry? {
        if (entries.isEmpty()) return null
        if (entries.size == 1 || !query.isSeries) {
            return entries.first()
        }
        return entries.firstOrNull { entry ->
            matchesEpisodeIfSpecified(entry.name, null, null, query.season, query.episode)
        } ?: entries.first()
    }

    internal fun extractSubtitleFromZip(
        zipBytes: ByteArray,
        query: SubtitleSearchQuery,
        maxEntryBytes: Int = MAX_ZIP_ENTRY_BYTES,
        maxTotalBytes: Int = MAX_ZIP_TOTAL_BYTES
    ): Pair<String, ByteArray>? {
        return extractSubtitleFromZipStream(ByteArrayInputStream(zipBytes), query, maxEntryBytes, maxTotalBytes)
    }

    internal fun extractSubtitleFromZipFile(
        zipFile: File,
        query: SubtitleSearchQuery,
        maxEntryBytes: Int = MAX_ZIP_ENTRY_BYTES,
        maxTotalBytes: Int = MAX_ZIP_TOTAL_BYTES
    ): Pair<String, ByteArray>? {
        return zipFile.inputStream().use { fis ->
            extractSubtitleFromZipStream(fis, query, maxEntryBytes, maxTotalBytes)
        }
    }

    private fun extractSubtitleFromZipStream(
        inputStream: java.io.InputStream,
        query: SubtitleSearchQuery,
        maxEntryBytes: Int = MAX_ZIP_ENTRY_BYTES,
        maxTotalBytes: Int = MAX_ZIP_TOTAL_BYTES
    ): Pair<String, ByteArray>? {
        val entries = mutableListOf<ZipSubtitleEntry>()
        var totalUncompressed = 0
        ZipInputStream(inputStream).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory) {
                    val format = detectSubtitleFormat(entry.name)
                    if (format != null) {
                        val remaining = (maxTotalBytes - totalUncompressed).coerceAtLeast(0)
                        val entryBytes = readZipEntryBytes(zis, maxEntryBytes, remaining)
                        totalUncompressed += entryBytes.size
                        entries.add(ZipSubtitleEntry(entry.name, format, entryBytes))
                    }
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        val selected = selectZipSubtitleEntry(entries, query) ?: return null
        return selected.format.extension to selected.bytes
    }

    internal fun resolveTranslationCacheFile(query: SubtitleSearchQuery, fallbackDir: File): File {
        val baseDir = cacheDir ?: fallbackDir
        if (!baseDir.exists()) baseDir.mkdirs()

        val keyPart = when {
            !query.tmdbId.isNullOrBlank() -> "tmdb_${sanitizeKey(query.tmdbId)}"
            !query.imdbId.isNullOrBlank() -> "imdb_${sanitizeKey(query.imdbId)}"
            else -> "title_${sanitizeKey(cleanTitleForSearch(query.title))}"
        }
        val episodePart = if (query.isSeries && query.season != null && query.episode != null) {
            "_s${query.season}e${query.episode}"
        } else {
            ""
        }
        return File(baseDir, "ai_th_${keyPart}${episodePart}.srt")
    }

    private fun rankCandidates(
        candidates: List<SubtitleCandidate>,
        query: SubtitleSearchQuery
    ): List<SubtitleCandidate> {
        return candidates.sortedWith(
            compareByDescending<SubtitleCandidate> { candidate ->
                com.frank.cleantvplayer.util.SubtitleScorer.score(
                    candidate = com.frank.cleantvplayer.util.SubtitleScorer.SubtitleCandidate(
                        id = candidate.downloadUrl,
                        fileName = candidate.releaseName,
                        language = candidate.language,
                        releaseName = candidate.releaseName
                    ),
                    targetTitle = query.releaseHint ?: query.title,
                    targetYear = null,
                    targetSeason = query.season,
                    targetEpisode = query.episode
                )
            }
                .thenByDescending { it.rating }
                .thenByDescending { it.downloadCount }
        )
    }

    internal fun resolveSubdlDownloadUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val baseResolved = if (trimmed.contains("://")) {
            trimmed
        } else {
            val path = if (trimmed.startsWith("/")) trimmed else "/$trimmed"
            "${config.subdlDownloadBaseUrl.trimEnd('/')}$path"
        }
        val url = baseResolved.toHttpUrlOrNull() ?: return ""
        if (url.scheme != "https") return ""

        val normalizedHost = url.host.lowercase(Locale.US).trimEnd('.')
        val isSubdlHost = normalizedHost == "subdl.com" || normalizedHost.endsWith(".subdl.com")
        if (!isSubdlHost) return url.toString()

        if (config.subdlApiKey.isBlank()) return url.toString()
        if (url.queryParameter("api_key") != null) return url.toString()
        return url.newBuilder()
            .addQueryParameter("api_key", config.subdlApiKey)
            .build()
            .toString()
    }

    private fun matchesEpisodeIfSpecified(
        fileName: String,
        entrySeason: Int?,
        entryEpisode: Int?,
        targetSeason: Int?,
        targetEpisode: Int?
    ): Boolean {
        if (targetSeason == null || targetEpisode == null) return true
        if (entrySeason != null && entryEpisode != null) {
            return entrySeason == targetSeason && entryEpisode == targetEpisode
        }
        val sPad = targetSeason.toString().padStart(2, '0')
        val ePad = targetEpisode.toString().padStart(2, '0')
        val patterns = listOf(
            Regex("""S0?$targetSeason\s*E0?$targetEpisode\b""", RegexOption.IGNORE_CASE),
            Regex("""\b${targetSeason}x0?$targetEpisode\b""", RegexOption.IGNORE_CASE),
            Regex("""S${sPad}E${ePad}""", RegexOption.IGNORE_CASE)
        )
        // If filename has explicit SxxEyy for another episode, reject it; if it has no episode marker, allow it
        val hasAnyEpisodeMarker = Regex("""S\d{1,2}\s*E\d{1,2}|\b\d{1,2}x\d{1,2}\b""", RegexOption.IGNORE_CASE)
            .containsMatchIn(fileName)
        return if (hasAnyEpisodeMarker) {
            patterns.any { it.containsMatchIn(fileName) }
        } else {
            true
        }
    }

    private fun tokenizeRelease(text: String): Set<String> {
        return text.lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.length >= 2 }
            .toSet()
    }

    internal fun matchesLanguage(raw: String?, target: String): Boolean {
        val norm = raw?.trim()?.lowercase()?.replace('_', '-') ?: return false
        val targetNorm = target.trim().lowercase()
        return when (targetNorm) {
            "th" -> norm == "th" || norm == "tha" || norm == "thai" || norm == "th-th"
            "en" -> norm == "en" || norm == "eng" || norm == "english" || norm == "en-us" || norm == "en-gb"
            else -> norm == targetNorm
        }
    }

    internal fun cleanTitleForSearch(title: String): String {
        return title
            .replace(Regex("""(\s*-\s*S\d+E\d+(?::.*?)?)+$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""[\(\[](?:19|20)\d{2}[\)\]]"""), " ")
            .replace(Regex("""[\(\[](?:4K|UHD|HD|SD|FHD|HDR|HDR10|DV|DoVi|WEB-?DL|WEBRip|BluRay|BDRip|DUAL|THAI|ENG|SUB|MULTI)[\)\]]""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\b(?:2160p|1080p|720p|480p|4K|WEB-?DL|WEBRip|BluRay|BDRip|HDR10?|x264|x265|HEVC|AAC|AC3|DTS|DUAL)\b""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\s{2,}"""), " ")
            .trim()
            .ifBlank { title }
    }

    private fun sanitizeKey(value: String): String =
        value.trim().replace(Regex("[^a-zA-Z0-9._-]"), "_")

    private fun isZipHeader(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()

    private fun SubdlUnpackFile.langOrDefault(fallback: String): String =
        language?.takeIf { it.isNotBlank() } ?: fallback

    enum class SubtitleErrorType(val label: String) {
        OFFLINE("Offline / No Network"),
        DNS("DNS Resolution Failed"),
        TIMEOUT("Connection Timed Out"),
        TLS("TLS / Certificate Error"),
        AUTH_QUOTA("API Key / Rate Limit / Auth Error"),
        SIZE_EXCEEDED("Download Size Limit Exceeded"),
        NOT_FOUND("No Subtitles Found"),
        OTHER("Subtitle Error")
    }

    class SubtitleSizeExceededException(message: String) : java.io.IOException(message)

    companion object {
        const val MAX_DOWNLOAD_BYTES = 2 * 1024 * 1024 // 2 MB raw download cap
        const val MAX_ZIP_ENTRY_BYTES = 4 * 1024 * 1024 // 4 MB decompressed entry cap
        const val MAX_ZIP_TOTAL_BYTES = 4 * 1024 * 1024 // 4 MB total decompressed cap
        const val MAX_CACHE_FILES = 20
        const val MAX_CACHE_DIR_BYTES = 10L * 1024L * 1024L
        const val OPENSUBTITLES_ATTRIBUTION = "Subtitles provided by OpenSubtitles.com"

        fun classifySubtitleError(
            throwable: Throwable?,
            httpCode: Int? = null,
            provider: String = "Subtitle service"
        ): Pair<SubtitleErrorType, String> {
            if (httpCode != null) {
                return when (httpCode) {
                    401, 403 -> SubtitleErrorType.AUTH_QUOTA to "$provider auth failed (HTTP $httpCode). Check API key in Settings."
                    429 -> SubtitleErrorType.AUTH_QUOTA to formatQuotaMessage(httpCode, provider)
                    404 -> SubtitleErrorType.NOT_FOUND to "No subtitles found on $provider."
                    else -> SubtitleErrorType.OTHER to "$provider error (HTTP $httpCode)"
                }
            }
            return when (throwable) {
                is SubtitleSizeExceededException ->
                    SubtitleErrorType.SIZE_EXCEEDED to (throwable.message ?: "Subtitle file exceeded 2 MB safety limit")
                is java.net.UnknownHostException ->
                    SubtitleErrorType.DNS to "DNS lookup failed for $provider. Check internet/DNS settings."
                is java.net.SocketTimeoutException ->
                    SubtitleErrorType.TIMEOUT to "$provider connection timed out. Please try again."
                is javax.net.ssl.SSLException ->
                    SubtitleErrorType.TLS to "TLS/certificate error connecting to $provider."
                is java.net.ConnectException, is java.net.NoRouteToHostException ->
                    SubtitleErrorType.OFFLINE to "No network connection while reaching $provider."
                is java.io.IOException -> {
                    val m = throwable.message.orEmpty().lowercase(Locale.US)
                    when {
                        "network is unreachable" in m || "offline" in m || "failed to connect" in m ->
                            SubtitleErrorType.OFFLINE to "No network connection while reaching $provider."
                        "unable to resolve host" in m ->
                            SubtitleErrorType.DNS to "DNS lookup failed for $provider. Check internet/DNS settings."
                        "timeout" in m || "timed out" in m ->
                            SubtitleErrorType.TIMEOUT to "$provider connection timed out. Please try again."
                        "ssl" in m || "tls" in m || "handshake" in m || "cert" in m ->
                            SubtitleErrorType.TLS to "TLS/certificate error connecting to $provider."
                        else -> SubtitleErrorType.OTHER to "Network error while contacting $provider."
                    }
                }
                else -> SubtitleErrorType.OTHER to "Subtitle error while contacting $provider."
            }
        }

        fun streamToTempFile(
            input: java.io.InputStream,
            destFile: File,
            maxBytes: Long = MAX_DOWNLOAD_BYTES.toLong()
        ): File {
            destFile.parentFile?.let { if (!it.exists()) it.mkdirs() }
            try {
                destFile.outputStream().use { out ->
                    val buffer = ByteArray(8192)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > maxBytes) {
                            throw SubtitleSizeExceededException(
                                "Subtitle download exceeded ${maxBytes / (1024L * 1024L)} MB safety limit"
                            )
                        }
                        out.write(buffer, 0, read)
                    }
                }
                return destFile
            } catch (t: Throwable) {
                runCatching { destFile.delete() }
                throw t
            }
        }

        private val pruneLock = Any()

        private val THAI_CACHE_STRONG_PREFIXES = listOf(
            "subdl_",
            "opensubtitles_",
            "thai_"
        )

        private val THAI_CACHE_EXT_PREFIXES = listOf(
            "ai_",
            "th_",
            "en_"
        )

        private val SUBTITLE_EXTENSIONS = listOf(".srt", ".vtt", ".ass")

        fun isThaiCacheFile(file: File): Boolean {
            var name = file.name.lowercase(Locale.US)
            while (name.startsWith("utf8_")) {
                name = name.removePrefix("utf8_")
            }
            if (name.startsWith("saf_import_")) return false
            val hasSubExt = SUBTITLE_EXTENSIONS.any { name.endsWith(it) }
            if (THAI_CACHE_STRONG_PREFIXES.any { name.startsWith(it) }) return hasSubExt
            if (THAI_CACHE_EXT_PREFIXES.any { name.startsWith(it) }) return hasSubExt
            return hasSubExt && (name.contains("_ai_th") || name.endsWith(".th.srt"))
        }

        fun pruneSubtitleCache(
            dir: File,
            maxFiles: Int = MAX_CACHE_FILES,
            maxBytes: Long = MAX_CACHE_DIR_BYTES,
            preserveFile: File? = null,
            thaiCacheOnly: Boolean = false
        ): Int = synchronized(pruneLock) {
            if (!dir.exists() || !dir.isDirectory) return 0
            val files = dir.listFiles()
                ?.filter { it.isFile && (!thaiCacheOnly || isThaiCacheFile(it)) }
                ?.sortedByDescending { it.lastModified() }
                ?: return 0
            val preservePath = preserveFile?.let { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
            var deleted = 0
            var keptCount = 0
            var runningBytes = 0L
            val preservedInDir = if (preservePath != null) {
                files.firstOrNull { f ->
                    val fp = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                    fp == preservePath
                }
            } else null
            if (preservedInDir != null) {
                keptCount = 1
                runningBytes = preservedInDir.length()
            }
            files.forEach { f ->
                if (preservedInDir != null && f === preservedInDir) return@forEach
                val len = f.length()
                if (keptCount >= maxFiles || runningBytes + len > maxBytes) {
                    if (runCatching { f.delete() }.getOrDefault(false)) deleted++
                } else {
                    keptCount++
                    runningBytes += len
                }
            }
            deleted
        }

        fun formatQuotaMessage(code: Int, provider: String): String =
            if (code == 429) "$provider quota/rate limit reached (HTTP 429). Please try again later."
            else "$provider error (HTTP $code)"

        private val defaultClientInstance: OkHttpClient by lazy { defaultHttpClient() }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()

        fun showImportDialog(
            context: Context,
            scope: CoroutineScope,
            videoTitle: String,
            callback: SubtitleCallback,
            tmdbId: String? = null,
            imdbId: String? = null,
            isSeries: Boolean = false,
            season: Int? = null,
            episode: Int? = null,
            localMediaPath: String? = null,
            fallbackEnglishSubtitleUrl: String? = null,
            onPickDocument: (() -> Unit)? = null,
            onJobStarted: ((kotlinx.coroutines.Job) -> Unit)? = null,
            onDialogCreated: ((AlertDialog) -> Unit)? = null
        ) {
            val options = arrayOf(
                "Scan Local Downloads (/sdcard/Download)",
                "Scan App Subtitles Directory",
                "Auto-Fetch Thai Subtitles (SubDL / OpenSubtitles / AI)",
                "Cancel"
            )

            val dlg = AlertDialog.Builder(context)
                .setTitle("Import Thai Subtitles\nSubtitles provided by OpenSubtitles.com")
                .setItems(options) { dialog, which ->
                    when (which) {
                        0 -> scanLocalFolder(
                            context,
                            scope,
                            context.getExternalFilesDir("Subtitles") ?: File(context.filesDir, "Subtitles"),
                            callback,
                            onPickDocument
                        )
                        1 -> scanLocalFolder(context, scope, context.getExternalFilesDir("Subtitles"), callback)
                        2 -> {
                            val subDir = context.getExternalFilesDir("Subtitles") ?: File(context.filesDir, "Subtitles")
                            val cacheDir = File(context.cacheDir, "thai_subtitles_cache")
                            val providerConfig = ProviderConfig.load(context)
                            val authRepo = AuthRepository(context)
                            val configuredHosts = listOf(providerConfig.baseUrl, providerConfig.epgUrl)
                                .mapNotNull { it.toHttpUrlOrNull()?.host }
                                .toSet()
                            val manager = ThaiSubtitleManager(
                                config = SubtitleApiKeyStore.buildConfig(context),
                                httpClient = defaultClientInstance,
                                cacheDir = cacheDir,
                                providerHosts = configuredHosts,
                                providerHeadersProvider = {
                                    val token = authRepo.token
                                    buildMap {
                                        put("User-Agent", providerConfig.userAgent)
                                        put("Referer", providerConfig.baseUrl)
                                        if (token.isNotBlank()) {
                                            put("Authorization", "Bearer $token")
                                            put("X-Auth-Token", token)
                                        }
                                    }
                                },
                                onRefreshProviderAuth = {
                                    val savedUser = authRepo.getSavedUsername().orEmpty()
                                    val savedPass = authRepo.getSavedPassword().orEmpty()
                                    if (!authRepo.hasSavedCredentials() || savedUser.isBlank() || savedPass.isBlank()) {
                                        false
                                    } else {
                                        val res = runCatching {
                                            authRepo.login(savedUser, savedPass)
                                        }.getOrNull()
                                        res?.error == 0 && !res.token.isNullOrBlank()
                                    }
                                }
                            )
                            val query = SubtitleSearchQuery(
                                title = videoTitle,
                                tmdbId = tmdbId,
                                imdbId = imdbId,
                                isSeries = isSeries,
                                season = season,
                                episode = episode,
                                localMediaPath = localMediaPath,
                                fallbackEnglishSubtitleUrl = fallbackEnglishSubtitleUrl
                            )
                            var hasShownInitialSearchToast = false
                            var hasShownTranslatingStartToast = false
                            val job = scope.launch {
                                val result = manager.fetchThaiSubtitle(query, subDir) { status ->
                                    scope.launch(Dispatchers.Main) {
                                        callback.onStatusChanged(status)
                                        val shouldToast = when (status) {
                                            is SubtitleStatus.Loaded,
                                            is SubtitleStatus.NotFound,
                                            is SubtitleStatus.Error -> true
                                            is SubtitleStatus.Searching -> {
                                                val first = !hasShownInitialSearchToast
                                                hasShownInitialSearchToast = true
                                                first
                                            }
                                            is SubtitleStatus.Translating -> {
                                                val first = !hasShownTranslatingStartToast
                                                hasShownTranslatingStartToast = true
                                                first
                                            }
                                        }
                                        if (shouldToast) {
                                            Toast.makeText(context, status.message, Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                                if (result != null) {
                                    withContext(Dispatchers.Main) {
                                        val subConfig = buildSubtitleConfiguration(result.file, result.label, result.language)
                                        callback.onSubtitleReady(Uri.fromFile(result.file), result.label, result.language, subConfig)
                                    }
                                }
                            }
                            onJobStarted?.invoke(job)
                        }
                        else -> dialog.dismiss()
                    }
                }
                .create()
            dlg.setOnShowListener {
                dlg.listView?.let { lv ->
                    lv.requestFocus()
                    lv.setSelection(0)
                }
            }
            onDialogCreated?.invoke(dlg)
            dlg.show()
        }

        private fun scanLocalFolder(
            context: Context,
            scope: CoroutineScope,
            dir: File?,
            callback: SubtitleCallback,
            onPickDocument: (() -> Unit)? = null
        ) {
            scope.launch(Dispatchers.IO) {
                if (dir == null || !dir.exists()) {
                    withContext(Dispatchers.Main) {
                        if (onPickDocument != null) {
                            onPickDocument()
                        } else {
                            Toast.makeText(context, "Directory not found", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@launch
                }

                val listed = dir.listFiles { file ->
                    val ext = file.extension.lowercase()
                    ext == "srt" || ext == "vtt"
                }
                if (listed == null) {
                    withContext(Dispatchers.Main) {
                        if (onPickDocument != null) {
                            Toast.makeText(context, "Select your subtitle file from Downloads", Toast.LENGTH_SHORT).show()
                            onPickDocument.invoke()
                        } else {
                            Toast.makeText(context, "Unable to read ${dir.name}", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@launch
                }
                if (listed.isEmpty()) {
                    withContext(Dispatchers.Main) {
                        if (onPickDocument != null) {
                            onPickDocument()
                        } else {
                            Toast.makeText(context, "No .srt or .vtt subtitles found in ${dir.name}", Toast.LENGTH_SHORT).show()
                        }
                    }
                    return@launch
                }

                val sortedFiles = listed.sortedWith(
                    compareByDescending<File> { file ->
                        val lower = file.name.lowercase()
                        lower.contains(".th.") || lower.contains("_th.") || lower.contains("thai") || lower.contains("th-")
                    }.thenBy { it.name.lowercase() }
                )

                val names = sortedFiles.map { file ->
                    val lower = file.name.lowercase()
                    if (lower.contains(".th.") || lower.contains("_th.") || lower.contains("thai")) {
                        "★ [Thai] ${file.name}"
                    } else {
                        file.name
                    }
                }.toTypedArray()

                withContext(Dispatchers.Main) {
                    AlertDialog.Builder(context)
                        .setTitle("Select Subtitle File (Thai First)")
                        .setItems(names) { _, index ->
                            val selectedFile = sortedFiles[index]
                            scope.launch(Dispatchers.IO) {
                                val utf8File = ensureThaiUtf8Encoding(context, selectedFile)
                                val config = buildSubtitleConfiguration(utf8File, selectedFile.name, "th")
                                withContext(Dispatchers.Main) {
                                    callback.onSubtitleReady(Uri.fromFile(utf8File), selectedFile.name, "th", config)
                                    callback.onStatusChanged(
                                        SubtitleStatus.Loaded(selectedFile.name, SubtitleSource.LOCAL_FILE, "Thai subtitles loaded")
                                    )
                                }
                            }
                        }
                        .show()
                }
            }
        }

        fun ensureThaiUtf8Encoding(context: Context, file: File): File {
            val writableDir = context.getExternalFilesDir("Subtitles")
                ?: File(context.cacheDir, "thai_subtitles")
            return SubtitleEncodingNormalizer.ensureThaiUtf8File(file, writableDir)
        }

        fun buildSubtitleConfiguration(file: File, label: String, language: String): MediaItem.SubtitleConfiguration {
            val mimeType = if (file.extension.equals("vtt", ignoreCase = true)) {
                MimeTypes.TEXT_VTT
            } else {
                MimeTypes.APPLICATION_SUBRIP
            }

            return MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
                .setMimeType(mimeType)
                .setLanguage(language)
                .setLabel(label)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
        }
    }
}
