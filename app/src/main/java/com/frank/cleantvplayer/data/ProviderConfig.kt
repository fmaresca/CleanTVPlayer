package com.frank.cleantvplayer.data

import android.content.Context
import com.google.gson.annotations.SerializedName
import java.io.Serializable

data class ProviderConfig(
    @SerializedName("baseUrl") val baseUrl: String = "https://api.viu.rs/api",
    @SerializedName("userAgent") val userAgent: String = "viutvapp/1.12 LH",
    @SerializedName("loginPath") val loginPath: String = "/4/authenticate",
    @SerializedName("logoutPath") val logoutPath: String = "/4/logout/",
    @SerializedName("homePath") val homePath: String = "/4/home/",
    @SerializedName("moviesListPath") val moviesListPath: String = "/4/list/movies/",
    @SerializedName("seriesListPath") val seriesListPath: String = "/4/list/series/",
    @SerializedName("movieDetailPath") val movieDetailPath: String = "/4/movie/detail/",
    @SerializedName("movieLinksPath") val movieLinksPath: String = "/4/movie/links/",
    @SerializedName("seriesSeasonsPath") val seriesSeasonsPath: String = "/4/seasons/v2/",
    @SerializedName("seriesEpisodesPath") val seriesEpisodesPath: String = "/4/episodes/",
    @SerializedName("seriesLinksPath") val seriesLinksPath: String = "/4/series/links/",
    @SerializedName("liveLinksPath") val liveLinksPath: String = "/4/live-tv/links/",
    @SerializedName("searchPath") val searchPath: String = "/4/search/",
    @SerializedName("epgUrl") val epgUrl: String = "https://api.viu.rs/epgjson.php",
    @SerializedName("epgTagsUrl") val epgTagsUrl: String = "https://api.viu.rs/epg_tags.php"
) : Serializable {

    companion object {
        fun load(context: Context): ProviderConfig = ProviderConfigLoader.load(context)

        fun saveOverrides(context: Context, baseUrl: String?, userAgent: String?) =
            ProviderConfigLoader.saveOverrides(context, baseUrl, userAgent)

        fun clearOverrides(context: Context) =
            ProviderConfigLoader.clearOverrides(context)
    }
}
