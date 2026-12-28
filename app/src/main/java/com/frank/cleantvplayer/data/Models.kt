package com.frank.cleantvplayer.data

import com.google.gson.annotations.SerializedName
import java.io.Serializable

data class MediaItem(
    @SerializedName("code", alternate = ["streamId", "stream_id"]) val code: Int? = null,
    @SerializedName("id") private val rawId: String? = null,
    @SerializedName("title", alternate = ["name"]) val title: String = "",
    @SerializedName("description") val description: String? = null,
    @SerializedName("cover", alternate = ["posterUrl", "poster", "logo", "thumb"]) val cover: String? = null,
    @SerializedName("background", alternate = ["backdropUrl", "backdrop"]) val background: String? = null,
    @SerializedName("is_series", alternate = ["isSeries"]) val isSeriesRaw: Int? = null,
    @SerializedName("is_live", alternate = ["isLive"]) val isLiveRaw: Int? = null,
    @SerializedName("live_url", alternate = ["streamUrl", "url"]) val streamUrl: String? = null,
    @SerializedName("durationMs") val durationMs: Long? = null,
    val resumePositionMs: Long? = null,
    @SerializedName("type") private val explicitType: String? = null,
    @SerializedName("published_at", alternate = ["published", "created_at", "time", "date", "timestamp"]) val publishedAt: String? = null,
    @SerializedName("year", alternate = ["release"]) val year: String? = null,
    @SerializedName("imdb", alternate = ["rating", "imdb_vote"]) val imdb: String? = null,
    @SerializedName("episode_name", alternate = ["episode_title", "episodeName"]) val episodeName: String? = null,
    @SerializedName("episode_number", alternate = ["episode", "episodeNumber"]) val episodeNumber: Int? = null,
    @SerializedName("season_number", alternate = ["season", "seasonNumber"]) val seasonNumber: Int? = null,
    @SerializedName("tmdb_id", alternate = ["tmdbId", "tmdb"]) val tmdbId: String? = null,
    @SerializedName("imdb_id", alternate = ["imdbId"]) val imdbId: String? = null
) : Serializable {
    val id: String
        get() = rawId ?: code?.toString() ?: title.hashCode().toString()

    val streamId: Int?
        get() = code ?: rawId?.toIntOrNull()

    val posterUrl: String?
        get() = cover ?: background

    val backdropUrl: String?
        get() = background ?: cover

    val type: String
        get() = explicitType ?: when {
            isLiveRaw != null && isLiveRaw > 0 -> "LIVE"
            isSeriesRaw != null && isSeriesRaw > 0 -> "SERIES"
            else -> "MOVIE"
        }

    val isLive: Boolean
        get() = type == "LIVE" || (isLiveRaw != null && isLiveRaw > 0)

    val isSeries: Boolean
        get() = type == "SERIES" || (isSeriesRaw != null && isSeriesRaw > 0)

    fun formatMetadataText(durationText: String? = null): String? {
        val parts = mutableListOf<String>()
        year?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", true) && !it.equals("NA", true) }?.let { parts.add(it) }
        durationText?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", true) }?.let { parts.add(it) }
        imdb?.trim()?.takeIf { it.isNotEmpty() && !it.equals("null", true) && !it.equals("NA", true) && it != "0" }?.let { parts.add("IMDb $it") }
        return if (parts.isEmpty()) null else parts.joinToString(" • ")
    }
}

data class MediaCategory(
    @SerializedName("id") private val rawId: String? = null,
    @SerializedName("header", alternate = ["title", "name"]) val header: String = "",
    @SerializedName("items") val items: List<MediaItem> = emptyList()
) : Serializable {
    val id: String
        get() = rawId ?: header.hashCode().toString()

    val title: String
        get() = header
}

data class Channel(
    @SerializedName("stream_id", alternate = ["streamId", "code", "id"]) val streamId: Int = 0,
    @SerializedName("name", alternate = ["title"]) val name: String = "",
    @SerializedName("stream_icon", alternate = ["logoUrl", "logo", "icon"]) val logoUrl: String? = null,
    @SerializedName("stream_type", alternate = ["type", "category", "category_name", "group", "region"]) val streamType: String? = null,
    @SerializedName("tags") val tags: String? = null,
    @SerializedName("channel_id", alternate = ["channelId", "callsign"]) val channelId: String? = null,
    @SerializedName("live_url", alternate = ["streamUrl", "url"]) val streamUrl: String? = null,
    @SerializedName("schedule", alternate = ["programs"]) val programs: List<EpgProgram> = emptyList(),
    @SerializedName("schedules") val schedules: List<Schedule> = emptyList(),
    @SerializedName("tv_archive") val tv_archive: Int = 0,
    @SerializedName("tv_archive_duration") val tv_archive_duration: Int = 0,
    @SerializedName("is_favorite", alternate = ["isFavorite", "favorite", "fav"]) val isFavorite: Boolean? = null
) : Serializable {
    val id: String
        get() = streamId.toString()

    /**
     * Step 2.1 (vc101): Unified view combining Channel.programs and Channel.schedules
     * (converting Schedule.timestart/timeend via EpgTimestampNormalizer).
     */
    fun allRawPrograms(): List<EpgProgram> {
        if (schedules.isEmpty()) return programs
        val converted = schedules.mapNotNull { s ->
            val title = s.name.trim()
            if (title.isEmpty()) return@mapNotNull null
            EpgProgram(
                id = "",
                title = title,
                description = s.description,
                startEpochMs = EpgTimestampNormalizer.parseEpochMs(s.timestart, s.timezone),
                endEpochMs = EpgTimestampNormalizer.parseEpochMs(s.timeend, s.timezone)
            )
        }
        if (programs.isEmpty()) return converted
        return (programs + converted)
            .distinctBy { p ->
                val pid = p.id.trim()
                if (pid.isNotEmpty()) "id:$pid" else "${p.startEpochMs}|${p.title.trim().lowercase()}"
            }
            .sortedBy { it.startEpochMs }
    }
}

data class Schedule(
    @SerializedName("name") val name: String = "",
    @SerializedName("description") val description: String? = null,
    @SerializedName("timestart") val timestart: String = "",
    @SerializedName("timeend") val timeend: String = "",
    @SerializedName("timezone") val timezone: String? = null
) : Serializable

data class FavoriteRequest(
    @SerializedName("stream_id") val stream_id: Int = 0,
    @SerializedName("title_id") val title_id: Int = 0,
    @SerializedName("title_type") val title_type: Int = 0
) : Serializable

data class FavoritesResponse(
    @SerializedName("result") val result: Int? = null,
    @SerializedName("error") val error: Int? = null,
    @SerializedName("success") val success: Boolean? = null,
    @SerializedName("message") val message: String? = null
) : Serializable {
    fun isExplicitFailure(): Boolean = result == 0 || error == 1 || success == false
}

data class PendingFavoriteOp(
    @SerializedName("id") val id: String,
    @SerializedName("streamId") val streamId: Int,
    @SerializedName("type") val type: String, // "LIVE", "MOVIE", "SERIES"
    @SerializedName("action") val action: Int, // 1 = add, 2 = remove
    @SerializedName("timestampMs") val timestampMs: Long = System.currentTimeMillis()
) : Serializable

data class ServerFavoriteEntry(
    val id: String,
    val streamId: Int,
    val type: String, // "LIVE", "MOVIE", "SERIES"
    val title: String? = null,
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    val streamUrl: String? = null
)

data class ServerFavoritesResult(
    val isAuthoritative: Boolean,
    val entries: List<ServerFavoriteEntry>,
    val statusCode: Int = -1,
    val errorMessage: String? = null
)

data class LiveStreamError(
    @SerializedName("stream_id") val stream_id: Int = 0,
    @SerializedName("stream_name") val stream_name: String = "",
    @SerializedName("device") val device: String = ""
) : Serializable

data class ProviderSubtitle(
    @SerializedName("URL", alternate = ["url"]) val URL: String = "",
    @SerializedName("display_language", alternate = ["displayLanguage", "label"]) val display_language: String = "",
    @SerializedName("file_name", alternate = ["fileName"]) val file_name: String = "",
    @SerializedName("iso_lang", alternate = ["isoLang", "language"]) val iso_lang: String = ""
) : Serializable

typealias SubtitleTrack = ProviderSubtitle

data class EpgProgram(
    @SerializedName("id") val id: String = "",
    @SerializedName("title", alternate = ["name"]) val title: String = "",
    @SerializedName("description") val description: String? = null,
    @SerializedName("startEpochMs", alternate = ["start", "start_epoch"]) val startEpochMs: Long = 0L,
    @SerializedName("endEpochMs", alternate = ["end", "end_epoch"]) val endEpochMs: Long = 0L
) : Serializable

data class DvrRecording(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String,
    @SerializedName("filePath") val filePath: String,
    @SerializedName("timestamp") val timestamp: Long,
    @SerializedName("durationMs") val durationMs: Long,
    @SerializedName("isLive") val isLive: Boolean = false,
    @SerializedName("metaFilePath") val metaFilePath: String? = null,
    @SerializedName("source") val source: String = "RECORDED",
    @SerializedName("quality") val quality: String? = null,
    @SerializedName("subtitlePath") val subtitlePath: String? = null,
    @SerializedName("seriesRuleId") val seriesRuleId: String? = null,
    @SerializedName("keepPolicy") val keepPolicy: String? = null,
    @SerializedName("mediaType") val mediaType: String? = null,
    @SerializedName("sizeBytes") val sizeBytes: Long = 0L,
    @SerializedName("channelName") val channelName: String? = null,
    @SerializedName("epgStartMs") val epgStartMs: Long = 0L,
    @SerializedName("epgEndMs") val epgEndMs: Long = 0L,
    @SerializedName("episodeId") val episodeId: String? = null,
    @SerializedName("sha256") val sha256: String? = null,
    @SerializedName("providerFileId") val providerFileId: String? = null,
    @SerializedName("cloudStatus") val cloudStatus: String? = null
) : Serializable

data class StreamLinksResponse(
    @SerializedName("url", alternate = ["live_link", "link", "stream_url", "streamUrl"]) val url: String? = null,
    @SerializedName("uhd_link") val uhdLink: String? = null,
    @SerializedName("hd_link") val hdLink: String? = null,
    @SerializedName("sd_link") val sdLink: String? = null,
    @SerializedName("error") val error: Int? = null,
    @SerializedName("message") val message: String? = null,
    @SerializedName("subtitles") val subtitles: List<ProviderSubtitle> = emptyList(),
    @SerializedName("bufferTime") val bufferTime: Int = 0,
    @SerializedName("maxbufferTime") val maxbufferTime: Int = 0,
    @SerializedName("rebufferTime") val rebufferTime: Int = 0,
    @SerializedName("reconnectbufferTime") val reconnectbufferTime: Int = 0,
    @SerializedName("is_favorite") val isFavorite: Boolean = false
) : Serializable

data class RetryActionItem(
    val tag: String,
    val message: String
) : Serializable

data class DvrSchedulerActionItem(
    val activeCount: Int,
    val scheduledCount: Int,
    val recordedCount: Int
) : Serializable

data class FavoriteLiveManageActionItem(
    val favoriteCount: Int
) : Serializable

data class AccountInfo(
    @SerializedName("Username", alternate = ["username"]) val username: String? = null,
    @SerializedName("First_Name", alternate = ["first_name", "firstName"]) val firstName: String? = null,
    @SerializedName("Last_Name", alternate = ["last_name", "lastName"]) val lastName: String? = null,
    @SerializedName("Your_Premium_Status", alternate = ["your_premium_status", "status", "premiumStatus"]) val status: String? = null,
    @SerializedName("Premium_Expires_on", alternate = ["premium_expires_on", "expiresOn", "expireDate"]) val expireDate: String? = null,
    @SerializedName("Account_Created_on", alternate = ["account_created_on", "createdOn"]) val createdDate: String? = null
) : Serializable

data class Tag(
    @SerializedName("parameter_name", alternate = ["tag", "id"]) val id: String = "",
    @SerializedName("displayname", alternate = ["name", "title"]) val name: String = ""
) : Serializable

data class SupportInfo(
    @SerializedName("message") val message: String? = null,
    @SerializedName("qrcodeurl", alternate = ["qrCodeUrl"]) val qrCodeUrl: String? = null
) : Serializable

data class StatusServices(
    @SerializedName("message1") val message1: String? = null,
    @SerializedName("message2") val message2: String? = null,
    @SerializedName("message3") val message3: String? = null
) : Serializable

data class ListSeason(
    @SerializedName("serie_name", alternate = ["name", "title"]) val name: String = "",
    @SerializedName("serie_overview", alternate = ["overview"]) val overview: String? = null,
    @SerializedName("plot") val plot: String? = null,
    @SerializedName("description") val description: String? = null,
    @SerializedName("synopsis") val synopsis: String? = null,
    @SerializedName("serie_backdrop", alternate = ["backdrop", "background"]) val backdrop: String? = null,
    @SerializedName("trailer") val trailer: String? = null,
    @SerializedName("tmdb_id", alternate = ["tmdbId", "tmdb"]) val tmdbId: String? = null,
    @SerializedName("imdb_id", alternate = ["imdbId"]) val imdbId: String? = null,
    @SerializedName("seasons") val seasons: List<SeriesSeason> = emptyList()
) : Serializable {
    fun resolveOverview(fallback: String?): String {
        val candidates = listOf(overview, plot, description, synopsis, fallback)
        return candidates
            .mapNotNull { it?.trim() }
            .firstOrNull { it.isNotEmpty() && !it.equals("null", true) && !it.equals("NA", true) }
            ?: "No description available."
    }
}

data class SeriesSeason(
    @SerializedName("season_number", alternate = ["season", "seasonNumber"]) val seasonNumber: Int = 1,
    @SerializedName("episodes") val episodes: List<EpisodeDetail> = emptyList()
) : Serializable

data class EpisodeDetail(
    @SerializedName("name", alternate = ["title"]) val name: String = "",
    @SerializedName("season") val season: Int = 1,
    @SerializedName("episode_number", alternate = ["episode", "episodeNumber"]) val episodeNumber: Int = 1,
    @SerializedName("episode_id", alternate = ["id", "code"]) val episodeId: Int = 0,
    @SerializedName("cover", alternate = ["poster", "posterUrl"]) val cover: String? = null,
    @SerializedName("backdrop", alternate = ["background"]) val backdrop: String? = null,
    @SerializedName("description", alternate = ["overview"]) val description: String? = null,
    @SerializedName("runtime") val runtime: String? = null,
    @SerializedName("hd") val hd: String? = null,
    @SerializedName("sd") val sd: String? = null,
    @SerializedName("uhd") val uhd: String? = null
) : Serializable {
    val displayTitle: String
        get() = "E$episodeNumber: ${name.ifBlank { "Episode $episodeNumber" }}"
}

data class MovieDetailResponse(
    @SerializedName("code", alternate = ["id", "movie_id", "stream_id"]) val code: Int? = null,
    @SerializedName("title", alternate = ["name"]) val title: String? = null,
    @SerializedName("description", alternate = ["overview", "plot"]) val description: String? = null,
    @SerializedName("cover", alternate = ["poster", "posterUrl"]) val cover: String? = null,
    @SerializedName("background", alternate = ["backdrop", "backdropUrl"]) val background: String? = null,
    @SerializedName("duration", alternate = ["runtime"]) val duration: String? = null,
    @SerializedName("release", alternate = ["year"]) val releaseYear: String? = null,
    @SerializedName("rating") val rating: String? = null,
    @SerializedName("imdb_vote") val imdbVote: String? = null,
    @SerializedName("trailer") val trailer: String? = null,
    @SerializedName("tmdb_id", alternate = ["tmdbId", "tmdb"]) val tmdbId: String? = null,
    @SerializedName("imdb_id", alternate = ["imdbId"]) val imdbId: String? = null
) : Serializable {
    fun bestRating(): String? {
        val r = rating?.trim()?.takeIf { it.isNotEmpty() && !it.equals("NA", true) && !it.equals("null", true) && it != "0" }
        if (r != null) return r
        return imdbVote?.trim()?.takeIf { it.isNotEmpty() && !it.equals("NA", true) && !it.equals("null", true) && it != "0" }
    }
}

fun String?.toPlayableTrailerUrl(): String? {
    val trimmed = this?.trim() ?: return null
    if (trimmed.isEmpty() || trimmed == "0" || trimmed.equals("null", true) ||
        trimmed.equals("false", true) || trimmed.equals("NA", true)
    ) {
        return null
    }
    if (!trimmed.startsWith("http://", ignoreCase = true) && !trimmed.startsWith("https://", ignoreCase = true)) {
        return null
    }
    return trimmed
}

data class CategorySearchActionItem(
    val category: String,
    val label: String
) : Serializable

data class AllChannelsActionItem(
    val label: String = "TV Guide",
    val subtitle: String = "Live TV"
) : Serializable
