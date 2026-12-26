package com.frank.cleantvplayer.util

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.ui.PlaybackDeepLinkActivity
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Provides per-install HMAC signing/verification for trusted internal `daotv://playback`
 * deep links (e.g., Android TV Home Screen channels) and strict host-matching against
 * configured provider hosts.
 */
object DeepLinkSecurityHelper {
    private const val PREFS_NAME = "daotv_deeplink_hmac_creds"
    private const val KEY_HMAC_SECRET = "deeplink_hmac_secret"
    private const val HMAC_ALGORITHM = "HmacSHA256"
    const val QUERY_PARAM_SIG = "sig"

    @Volatile
    private var cachedSecret: ByteArray? = null

    private fun getEncryptedPrefs(context: Context): SharedPreferences? {
        val appContext = context.applicationContext
        fun build(): SharedPreferences {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                appContext,
                PREFS_NAME,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
        return try {
            build()
        } catch (_: Exception) {
            try {
                appContext.deleteSharedPreferences(PREFS_NAME)
                build()
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun getOrCreateInstallSecret(context: Context): ByteArray? {
        cachedSecret?.let { return it }
        synchronized(this) {
            cachedSecret?.let { return it }
            val prefs = getEncryptedPrefs(context) ?: return null
            val existing = prefs.getString(KEY_HMAC_SECRET, null)
            if (!existing.isNullOrBlank()) {
                val decoded = runCatching { Base64.decode(existing, Base64.NO_WRAP) }.getOrNull()
                if (decoded != null && decoded.isNotEmpty()) {
                    cachedSecret = decoded
                    return decoded
                }
            }
            val generated = ByteArray(32).also { SecureRandom().nextBytes(it) }
            val encoded = Base64.encodeToString(generated, Base64.NO_WRAP)
            prefs.edit().putString(KEY_HMAC_SECRET, encoded).apply()
            cachedSecret = generated
            return generated
        }
    }

    internal fun buildCanonicalPayload(
        streamUrl: String?,
        mediaType: String,
        title: String,
        streamId: Int,
        isLive: Boolean,
        season: Int?,
        episode: Int?
    ): String {
        val normUrl = streamUrl?.trim().orEmpty()
        val normType = mediaType.trim().uppercase(Locale.US)
        val normTitle = title.trim().replace(Regex("[\\r\\n]+"), " ").take(160).ifEmpty { "Video" }
        val normStreamId = if (streamId > 0) streamId else -1
        val normSeason = season?.takeIf { it > 0 } ?: -1
        val normEpisode = episode?.takeIf { it > 0 } ?: -1
        return "$normUrl|$normType|$normTitle|$normStreamId|$isLive|$normSeason|$normEpisode"
    }

    fun computeHmac(
        secret: ByteArray,
        streamUrl: String?,
        mediaType: String,
        title: String,
        streamId: Int = -1,
        isLive: Boolean = false,
        season: Int? = null,
        episode: Int? = null
    ): String {
        if (secret.isEmpty()) return ""
        val payload = buildCanonicalPayload(streamUrl, mediaType, title, streamId, isLive, season, episode)
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(secret, HMAC_ALGORITHM))
        val digest = mac.doFinal(payload.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun verifyHmac(
        secret: ByteArray,
        streamUrl: String?,
        mediaType: String,
        title: String,
        signature: String?,
        streamId: Int = -1,
        isLive: Boolean = false,
        season: Int? = null,
        episode: Int? = null
    ): Boolean {
        if (secret.isEmpty() || signature.isNullOrBlank()) return false
        val expected = computeHmac(secret, streamUrl, mediaType, title, streamId, isLive, season, episode)
        if (expected.isEmpty()) return false
        val expectedBytes = expected.toByteArray(Charsets.UTF_8)
        val actualBytes = signature.trim().lowercase(Locale.US).toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(expectedBytes, actualBytes)
    }

    fun signPlaybackUriBuilder(
        context: Context,
        builder: Uri.Builder,
        streamUrl: String?,
        mediaType: String,
        title: String,
        streamId: Int = -1,
        isLive: Boolean = false,
        season: Int? = null,
        episode: Int? = null
    ): Uri.Builder {
        val secret = getOrCreateInstallSecret(context) ?: return builder
        val sig = computeHmac(secret, streamUrl, mediaType, title, streamId, isLive, season, episode)
        if (sig.isNotEmpty()) {
            builder.appendQueryParameter(QUERY_PARAM_SIG, sig)
        }
        return builder
    }

    fun verifyPlaybackDeepLink(
        context: Context,
        sanitized: PlaybackDeepLinkActivity.SanitizedDeepLink,
        signature: String?
    ): Boolean {
        if (signature.isNullOrBlank()) return false
        val secret = getOrCreateInstallSecret(context) ?: return false
        return verifyHmac(
            secret = secret,
            streamUrl = sanitized.streamUrl,
            mediaType = sanitized.mediaType,
            title = sanitized.title,
            signature = signature,
            streamId = sanitized.streamId,
            isLive = sanitized.isLive,
            season = sanitized.season,
            episode = sanitized.episode
        )
    }

    fun extractConfiguredProviderHosts(config: ProviderConfig): Set<String> {
        val hosts = linkedSetOf<String>()
        listOf(config.baseUrl, config.epgUrl, config.epgTagsUrl).forEach { raw ->
            val host = raw.trim().toHttpUrlOrNull()?.host?.lowercase(Locale.US)?.trimEnd('.')
            if (!host.isNullOrBlank()) {
                hosts.add(host)
            }
        }
        return hosts
    }

    fun isHostMatchingProvider(streamUrl: String?, configuredHosts: Set<String>): Boolean {
        if (streamUrl.isNullOrBlank() || configuredHosts.isEmpty()) return false
        val parsedHost = streamUrl.trim().toHttpUrlOrNull()?.host?.lowercase(Locale.US)?.trimEnd('.')
            ?: return false
        return configuredHosts.any { providerHost ->
            parsedHost == providerHost || parsedHost.endsWith(".$providerHost")
        }
    }

    fun isStreamUrlTrustedProviderHost(context: Context, streamUrl: String?): Boolean {
        if (streamUrl.isNullOrBlank()) return false
        val config = ProviderConfig.load(context)
        val configuredHosts = extractConfiguredProviderHosts(config)
        return isHostMatchingProvider(streamUrl, configuredHosts)
    }

    data class ScopedPlaybackHeaders(
        val userAgent: String,
        val requestProperties: Map<String, String>
    )

    /**
     * Strips CR/LF control characters and trims header values to prevent HTTP header injection.
     */
    fun sanitizeHeaderValue(raw: String?): String? =
        raw?.replace("\r", "")?.replace("\n", "")?.trim()?.takeIf { it.isNotEmpty() }

    fun resolvePlaybackHeaders(
        streamUrl: String?,
        configuredHosts: Set<String>,
        providerUserAgent: String,
        customUserAgent: String?,
        customReferrer: String?,
        isUntrustedExternal: Boolean
    ): ScopedPlaybackHeaders {
        if (isUntrustedExternal) {
            return ScopedPlaybackHeaders(userAgent = "DaoTV/External", requestProperties = emptyMap())
        }
        val cleanCustomUa = sanitizeHeaderValue(customUserAgent)
        val cleanProviderUa = sanitizeHeaderValue(providerUserAgent) ?: "DaoTV/External"
        val cleanReferrer = sanitizeHeaderValue(customReferrer)
        val isProviderHost = streamUrl.isNullOrBlank() || isHostMatchingProvider(streamUrl, configuredHosts)
        val ua = when {
            cleanCustomUa != null -> cleanCustomUa
            isProviderHost -> cleanProviderUa
            else -> "DaoTV/External"
        }
        val props = if (cleanReferrer != null) {
            mapOf("Referer" to cleanReferrer)
        } else {
            emptyMap()
        }
        return ScopedPlaybackHeaders(userAgent = ua, requestProperties = props)
    }
}
