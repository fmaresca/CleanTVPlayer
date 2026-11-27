package com.frank.cleantvplayer.data

import com.google.gson.annotations.SerializedName
import java.io.Serializable

data class LoginRequest(
    @SerializedName("user") val user: String,
    @SerializedName("password") val password: String
)

data class LoginResponse(
    @SerializedName("token") val token: String? = null,
    @SerializedName("error") val error: Int = 0,
    @SerializedName("message") val message: String? = null
)

data class MediaItem(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String,
    @SerializedName("description") val description: String? = null,
    @SerializedName("posterUrl") val posterUrl: String? = null,
    @SerializedName("backdropUrl") val backdropUrl: String? = null,
    @SerializedName("type") val type: String = "MOVIE", // MOVIE, SERIES, LIVE, RECORDING
    @SerializedName("streamUrl") val streamUrl: String? = null,
    @SerializedName("durationMs") val durationMs: Long? = null,
    @SerializedName("streamId") val streamId: Int? = null
) : Serializable

data class MediaCategory(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String,
    @SerializedName("items") val items: List<MediaItem>
) : Serializable

data class Channel(
    @SerializedName("id") val id: String,
    @SerializedName("streamId") val streamId: Int,
    @SerializedName("name") val name: String,
    @SerializedName("logoUrl") val logoUrl: String? = null,
    @SerializedName("streamUrl") val streamUrl: String? = null,
    @SerializedName("programs") val programs: List<EpgProgram> = emptyList()
) : Serializable

data class EpgProgram(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String,
    @SerializedName("description") val description: String? = null,
    @SerializedName("startEpochMs") val startEpochMs: Long,
    @SerializedName("endEpochMs") val endEpochMs: Long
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
    @SerializedName("url") val url: String?,
    @SerializedName("uhd_link") val uhdLink: String? = null,
    @SerializedName("hd_link") val hdLink: String? = null,
    @SerializedName("sd_link") val sdLink: String? = null,
    @SerializedName("subtitles") val subtitles: List<SubtitleTrack> = emptyList()
)

data class SubtitleTrack(
    @SerializedName("label") val label: String,
    @SerializedName("language") val language: String,
    @SerializedName("url") val url: String
) : Serializable
