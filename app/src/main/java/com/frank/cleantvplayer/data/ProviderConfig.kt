package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.annotations.SerializedName
import java.io.Serializable

data class ProviderConfig(
    @SerializedName("baseUrl") val baseUrl: String = "https://api.example.com/api",
    @SerializedName("userAgent") val userAgent: String = "CleanTVPlayer/1.0",
    @SerializedName("loginPath") val loginPath: String = "/v1/authenticate",
    @SerializedName("logoutPath") val logoutPath: String = "/v1/logout/",
    @SerializedName("homePath") val homePath: String = "/v1/home/",
    @SerializedName("moviesListPath") val moviesListPath: String = "/v1/list/movies/",
    @SerializedName("seriesListPath") val seriesListPath: String = "/v1/list/series/",
    @SerializedName("movieDetailPath") val movieDetailPath: String = "/v1/movie/detail/",
    @SerializedName("movieLinksPath") val movieLinksPath: String = "/v1/movie/links/",
    @SerializedName("seriesSeasonsPath") val seriesSeasonsPath: String = "/v1/seasons/",
    @SerializedName("seriesEpisodesPath") val seriesEpisodesPath: String = "/v1/episodes/",
    @SerializedName("seriesLinksPath") val seriesLinksPath: String = "/v1/series/links/",
    @SerializedName("liveLinksPath") val liveLinksPath: String = "/v1/live-tv/links/",
    @SerializedName("searchPath") val searchPath: String = "/v1/search/",
    @SerializedName("epgUrl") val epgUrl: String = "https://api.example.com/epg.php",
    @SerializedName("epgTagsUrl") val epgTagsUrl: String = "https://api.example.com/epg_tags.php"
) : Serializable {

    companion object {
        fun load(context: Context): ProviderConfig = ProviderConfigLoader.load(context)

        fun saveOverrides(context: Context, baseUrl: String?, userAgent: String?) =
            ProviderConfigLoader.saveOverrides(context, baseUrl, userAgent)

        fun clearOverrides(context: Context) =
            ProviderConfigLoader.clearOverrides(context)
    }
}
