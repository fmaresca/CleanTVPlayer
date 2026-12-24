package com.frank.cleantvplayer.subtitles

import com.frank.cleantvplayer.BuildConfig
import com.google.gson.annotations.SerializedName

enum class SubtitleSource {
    SUBDL,
    OPENSUBTITLES,
    AI_TRANSLATED,
    AI_TRANSLATED_CACHED,
    LOCAL_FILE
}

enum class SubtitleFormat(val extension: String) {
    SRT("srt"),
    VTT("vtt")
}

sealed class SubtitleStatus(open val message: String) {
    data class Searching(override val message: String = "Searching Thai subtitles...") : SubtitleStatus(message)
    data class Translating(override val message: String = "Translating English track to Thai...") : SubtitleStatus(message)
    data class Loaded(
        val label: String,
        val source: SubtitleSource,
        override val message: String = "Thai subtitles loaded"
    ) : SubtitleStatus(message)
    data class NotFound(override val message: String = "No Thai subtitles found") : SubtitleStatus(message)
    data class Error(override val message: String) : SubtitleStatus(message)
}

data class SubtitleSearchQuery(
    val title: String,
    val tmdbId: String? = null,
    val imdbId: String? = null,
    val isSeries: Boolean = false,
    val season: Int? = null,
    val episode: Int? = null,
    val releaseHint: String? = null,
    val localMediaPath: String? = null,
    val fallbackEnglishSubtitleUrl: String? = null
)

data class SubtitlePipelineConfig(
    val subdlApiKey: String = BuildConfig.DEFAULT_SUBDL_API_KEY,
    val openSubtitlesApiKey: String = BuildConfig.DEFAULT_OPENSUBTITLES_API_KEY,
    val geminiApiKey: String = BuildConfig.DEFAULT_GEMINI_API_KEY,
    val userAgent: String = "CleanTVPlayer/1.0 (Android TV)",
    val subdlBaseUrl: String = "https://api.subdl.com",
    val subdlDownloadBaseUrl: String = "https://dl.subdl.com",
    val openSubtitlesBaseUrl: String = "https://api.opensubtitles.com",
    val geminiBaseUrl: String = "https://generativelanguage.googleapis.com",
    val geminiModel: String = "gemini-2.5-flash",
    val translationBatchSize: Int = 25
) {
    override fun toString(): String {
        return "SubtitlePipelineConfig(" +
            "subdlApiKey=${redact(subdlApiKey)}, " +
            "openSubtitlesApiKey=${redact(openSubtitlesApiKey)}, " +
            "geminiApiKey=${redact(geminiApiKey)}, " +
            "userAgent=$userAgent, " +
            "subdlBaseUrl=$subdlBaseUrl, " +
            "subdlDownloadBaseUrl=$subdlDownloadBaseUrl, " +
            "openSubtitlesBaseUrl=$openSubtitlesBaseUrl, " +
            "geminiBaseUrl=$geminiBaseUrl, " +
            "geminiModel=$geminiModel, " +
            "translationBatchSize=$translationBatchSize)"
    }

    private fun redact(secret: String): String =
        if (secret.isBlank()) "<empty>" else "<redacted:${secret.length}>"
}

data class SubtitleCandidate(
    val label: String,
    val downloadUrl: String,
    val source: SubtitleSource,
    val language: String,
    val downloadCount: Int = 0,
    val releaseName: String = "",
    val rating: Double = 0.0,
    val openSubtitlesFileId: Int? = null,
    val isZipArchive: Boolean = false
)

data class SubtitlePipelineResult(
    val file: java.io.File,
    val label: String,
    val language: String,
    val source: SubtitleSource
)

// --- SubDL API v2 Models ---

data class SubdlSearchResponse(
    @SerializedName("status") val status: Boolean = false,
    @SerializedName("error") val error: String? = null,
    @SerializedName("subtitles", alternate = ["results"]) val subtitles: List<SubdlSubtitleEntry> = emptyList()
)

data class SubdlSubtitleEntry(
    @SerializedName("sd_id", alternate = ["id"]) val id: Long? = null,
    @SerializedName("release_name", alternate = ["name"]) val releaseName: String? = null,
    @SerializedName("lang", alternate = ["language"]) val language: String? = null,
    @SerializedName("url") val url: String? = null,
    @SerializedName("download_count", alternate = ["downloads"]) val downloadCount: Int = 0,
    @SerializedName("season") val season: Int? = null,
    @SerializedName("episode") val episode: Int? = null,
    @SerializedName("unpack_files") val unpackFiles: List<SubdlUnpackFile> = emptyList()
)

data class SubdlUnpackFile(
    @SerializedName("file_name", alternate = ["name", "filename"]) val fileName: String? = null,
    @SerializedName("url", alternate = ["download_url"]) val url: String? = null,
    @SerializedName("lang", alternate = ["language"]) val language: String? = null,
    @SerializedName("season") val season: Int? = null,
    @SerializedName("episode") val episode: Int? = null,
    @SerializedName("size") val size: Long = 0L
)

// --- OpenSubtitles REST API v1 Models ---

data class OpenSubtitlesSearchResponse(
    @SerializedName("total_count") val totalCount: Int = 0,
    @SerializedName("data") val data: List<OpenSubtitlesItem> = emptyList()
)

data class OpenSubtitlesItem(
    @SerializedName("id") val id: String? = null,
    @SerializedName("type") val type: String? = null,
    @SerializedName("attributes") val attributes: OpenSubtitlesAttributes? = null
)

data class OpenSubtitlesAttributes(
    @SerializedName("language") val language: String? = null,
    @SerializedName("download_count") val downloadCount: Int = 0,
    @SerializedName("ratings") val ratings: Double = 0.0,
    @SerializedName("release") val release: String? = null,
    @SerializedName("files") val files: List<OpenSubtitlesFile> = emptyList()
)

data class OpenSubtitlesFile(
    @SerializedName("file_id") val fileId: Int = 0,
    @SerializedName("cd_number") val cdNumber: Int = 1,
    @SerializedName("file_name") val fileName: String? = null
)

data class OpenSubtitlesDownloadRequest(
    @SerializedName("file_id") val fileId: Int
)

data class OpenSubtitlesDownloadResponse(
    @SerializedName("link") val link: String? = null,
    @SerializedName("file_name") val fileName: String? = null,
    @SerializedName("remaining") val remaining: Int? = null,
    @SerializedName("message") val message: String? = null
)

// --- Gemini API Models ---

data class GeminiGenerateRequest(
    @SerializedName("contents") val contents: List<GeminiContent>,
    @SerializedName("generationConfig") val generationConfig: GeminiGenerationConfig? = null
)

data class GeminiContent(
    @SerializedName("role") val role: String = "user",
    @SerializedName("parts") val parts: List<GeminiPart>
)

data class GeminiPart(
    @SerializedName("text") val text: String
)

data class GeminiThinkingConfig(
    @SerializedName("thinkingBudget") val thinkingBudget: Int = 0
)

data class GeminiGenerationConfig(
    @SerializedName("temperature") val temperature: Double = 0.2,
    @SerializedName("responseMimeType") val responseMimeType: String = "application/json",
    @SerializedName("thinkingConfig") val thinkingConfig: GeminiThinkingConfig? = GeminiThinkingConfig(0)
)

data class GeminiGenerateResponse(
    @SerializedName("candidates") val candidates: List<GeminiCandidate>? = null
)

data class GeminiCandidate(
    @SerializedName("content") val content: GeminiContent? = null
)
