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
    @SerializedName("type") private val explicitType: String? = null
) : Serializable {
    val id: String
        get() = rawId ?: code?.toString() ?: title.hashCode().toString()

    val streamId: Int?
        get() = code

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
    @SerializedName("stream_type", alternate = ["type"]) val streamType: String? = null,
    @SerializedName("live_url", alternate = ["streamUrl", "url"]) val streamUrl: String? = null,
    @SerializedName("schedule", alternate = ["programs"]) val programs: List<EpgProgram> = emptyList()
) : Serializable {
    val id: String
        get() = streamId.toString()
}

data class EpgProgram(
    @SerializedName("id") val id: String = "",
    @SerializedName("title") val title: String = "",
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
    @SerializedName("metaFilePath") val metaFilePath: String? = null
) : Serializable

data class StreamLinksResponse(
    @SerializedName("url", alternate = ["live_link", "link", "stream_url", "streamUrl"]) val url: String? = null,
    @SerializedName("uhd_link") val uhdLink: String? = null,
    @SerializedName("hd_link") val hdLink: String? = null,
    @SerializedName("sd_link") val sdLink: String? = null,
    @SerializedName("subtitles") val subtitles: List<SubtitleTrack> = emptyList()
) : Serializable

data class SubtitleTrack(
    @SerializedName("label") val label: String,
    @SerializedName("language") val language: String,
    @SerializedName("url") val url: String
) : Serializable
