package com.frank.cleantvplayer.data

import com.google.gson.annotations.SerializedName
import java.io.Serializable

data class PlaybackPosition(
    @SerializedName("id") val id: String,
    @SerializedName("title") val title: String,
    @SerializedName("type") val type: String = "MOVIE", // MOVIE, SERIES, RECORDING, VOD
    @SerializedName("positionMs") val positionMs: Long,
    @SerializedName("durationMs") val durationMs: Long,
    @SerializedName("updatedAt") val updatedAt: Long,
    @SerializedName("streamUrl") val streamUrl: String? = null,
    @SerializedName("streamId") val streamId: Int = -1,
    @SerializedName("isWatched") val isWatched: Boolean = false,
    @SerializedName("posterUrl") val posterUrl: String? = null,
    @SerializedName("season") val season: Int? = null,
    @SerializedName("episode") val episode: Int? = null,
    @SerializedName("tmdbId") val tmdbId: String? = null,
    @SerializedName("imdbId") val imdbId: String? = null,
    @SerializedName("isUpNext") val isUpNext: Boolean = false
) : Serializable
