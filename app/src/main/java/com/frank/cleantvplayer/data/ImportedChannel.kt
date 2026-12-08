package com.frank.cleantvplayer.data

import com.google.gson.annotations.SerializedName
import java.io.Serializable
import java.security.MessageDigest

data class ImportedChannel(
    @SerializedName("id") val id: String,
    @SerializedName("name") val name: String,
    @SerializedName("stream_url") val streamUrl: String,
    @SerializedName("logo_url") val logoUrl: String? = null,
    @SerializedName("group_title") val groupTitle: String = "General",
    @SerializedName("user_agent") val userAgent: String? = null,
    @SerializedName("http_referrer") val httpReferrer: String? = null,
    @SerializedName("tvg_id") val tvgId: String? = null,
    @SerializedName("source_url") val sourceUrl: String? = null,
    @SerializedName("imported_at") val importedAt: Long = System.currentTimeMillis()
) : Serializable {
    companion object {
        fun generateId(streamUrl: String): String {
            val md = MessageDigest.getInstance("MD5")
            val digest = md.digest(streamUrl.trim().toByteArray())
            val hex = digest.joinToString("") { "%02x".format(it) }
            return "imported:$hex"
        }
    }
}
