package com.frank.cleantvplayer.cloud

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyStore

/** Compression presets for pre-upload hardware AVC transcoding. */
enum class CompressionQuality(
    val id: String,
    val label: String,
    val maxWidth: Int,
    val maxHeight: Int,
    val videoBitrateBps: Int,
    val audioBitrateBps: Int = 128_000,
    val keyframeIntervalSec: Int = 2
) {
    BALANCED("balanced", "Balanced (720p • 2.5 Mbps)", 1280, 720, 2_500_000),
    HIGH("high", "High (1080p • 5.0 Mbps)", 1920, 1080, 5_000_000),
    SMALL("small", "Small (540p • 1.2 Mbps)", 960, 540, 1_200_000);

    fun estimateBytes(durationMs: Long): Long {
        if (durationMs <= 0L) return 0L
        val seconds = durationMs / 1000.0
        val totalBps = videoBitrateBps + audioBitrateBps
        return ((totalBps / 8.0) * seconds * 1.03).toLong() // ~3% MP4 container overhead
    }

    companion object {
        fun fromId(id: String?): CompressionQuality =
            entries.firstOrNull { it.id.equals(id, ignoreCase = true) } ?: BALANCED
    }
}

data class R2RelayHealth(
    val ok: Boolean,
    val service: String,
    val bucketBound: Boolean,
    val authConfigured: Boolean,
    val oauthConfigured: Boolean,
    val multipart: Boolean
) {
    fun toPlainLanguageSummary(): String = buildString {
        append("Relay status: ").append(if (ok) "Online" else "Unhealthy").append('\n')
        append("• R2 bucket bound: ").append(if (bucketBound) "Yes" else "No").append('\n')
        append("• DVR auth token configured: ").append(if (authConfigured) "Yes" else "No").append('\n')
        append("• Drive OAuth configured: ").append(if (oauthConfigured) "Yes" else "No (optional for R2)").append('\n')
        append("• Multipart uploads (>90 MiB): ").append(if (multipart) "Enabled" else "Unavailable")
    }
}

data class R2MultipartState(
    val recordingId: String,
    val key: String,
    val uploadId: String,
    val filePath: String,
    val fileSize: Long,
    val fileMtime: Long,
    val partSizeBytes: Int,
    val completedParts: Map<Int, String>
) {
    fun toJson(): String {
        val partsArr = JSONArray()
        for ((num, etag) in completedParts.entries.sortedBy { it.key }) {
            partsArr.put(JSONObject().put("partNumber", num).put("etag", etag))
        }
        return JSONObject()
            .put("recordingId", recordingId)
            .put("key", key)
            .put("uploadId", uploadId)
            .put("filePath", filePath)
            .put("fileSize", fileSize)
            .put("fileMtime", fileMtime)
            .put("partSizeBytes", partSizeBytes)
            .put("parts", partsArr)
            .toString()
    }

    companion object {
        fun fromJson(raw: String): R2MultipartState? = try {
            val o = JSONObject(raw)
            val arr = o.optJSONArray("parts") ?: JSONArray()
            val map = linkedMapOf<Int, String>()
            for (i in 0 until arr.length()) {
                val p = arr.getJSONObject(i)
                map[p.getInt("partNumber")] = p.getString("etag")
            }
            R2MultipartState(
                recordingId = o.getString("recordingId"),
                key = o.getString("key"),
                uploadId = o.getString("uploadId"),
                filePath = o.getString("filePath"),
                fileSize = o.getLong("fileSize"),
                fileMtime = o.getLong("fileMtime"),
                partSizeBytes = o.optInt("partSizeBytes", CloudflareR2DvrProvider.MULTIPART_PART_SIZE_BYTES),
                completedParts = map
            )
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Per-provider Android Keystore encrypted configuration for the Cloudflare R2 Worker relay.
 * Never logs or commits secret tokens.
 */
object CloudflareR2RelayConfig {
    private const val TAG = "R2RelayConfig"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val MASTER_ALIAS = "daotv_cloud_r2_relay_master_key"
    private const val SECURE_PREFS = "daotv_cloud_r2_relay_secure"
    private const val META_PREFS = "daotv_cloud_r2_relay_meta"

    const val DEFAULT_RELAY_BASE_URL = "https://daotv-dvr-relay.fjmarescaworkersdev.workers.dev"
    const val DEFAULT_RELAY_HOST = "daotv-dvr-relay.fjmarescaworkersdev.workers.dev"
    const val DEFAULT_USER_ID = "frank-primary"
    const val FREE_TIER_LIMIT_BYTES: Long = 10L * 1024L * 1024L * 1024L
    const val QUOTA_WARN_BYTES: Long = (FREE_TIER_LIMIT_BYTES * 85L) / 100L
    const val QUOTA_AUTO_PAUSE_BYTES: Long = (FREE_TIER_LIMIT_BYTES * 95L) / 100L // 9.5 GiB hard auto-pause gate
    const val MAX_OBJECT_BYTES: Long = 2L * 1024L * 1024L * 1024L // 2 GiB Worker cap

    private const val KEY_API_TOKEN = "dvr_api_token"
    private const val KEY_MULTIPART_PREFIX = "mp_state_"

    private const val KEY_ENABLED = "r2_enabled"
    private const val KEY_RELAY_URL = "r2_relay_url"
    private const val KEY_USER_ID = "r2_user_id"
    private const val KEY_TRACKED_BYTES = "r2_tracked_bytes"
    private const val KEY_QUOTA_VERIFIED_MS = "r2_quota_verified_ms"
    private const val KEY_COMPRESS_ENABLED = "r2_compress_enabled"
    private const val KEY_COMPRESS_QUALITY = "r2_compress_quality"
    private const val KEY_DELETE_LOCAL = "r2_delete_local_after_upload"
    private const val KEY_LAST_ERROR = "r2_last_error"
    private const val KEY_COMPRESSED_SUMMARY_PREFIX = "comp_sum_"

    private fun createEncryptedPrefs(appCtx: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(appCtx, MASTER_ALIAS)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appCtx,
            SECURE_PREFS,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun resetSecureStore(appCtx: Context, error: Throwable) {
        runCatching {
            Log.w(TAG, "Recovering encrypted R2 relay store", error)
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(MASTER_ALIAS)) ks.deleteEntry(MASTER_ALIAS)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                appCtx.deleteSharedPreferences(SECURE_PREFS)
            } else {
                appCtx.getSharedPreferences(SECURE_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }

    private fun securePrefs(context: Context): SharedPreferences? {
        val appCtx = context.applicationContext
        return try {
            createEncryptedPrefs(appCtx)
        } catch (e: GeneralSecurityException) {
            resetSecureStore(appCtx, e)
            runCatching { createEncryptedPrefs(appCtx) }.getOrNull()
        } catch (_: Exception) {
            null
        }
    }

    private fun metaPrefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = metaPrefs(context).getBoolean(KEY_ENABLED, false)
    fun setEnabled(context: Context, enabled: Boolean) = metaPrefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()

    fun getRelayBaseUrl(context: Context): String =
        metaPrefs(context).getString(KEY_RELAY_URL, DEFAULT_RELAY_BASE_URL)
            ?.trim()
            ?.trimEnd('/')
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_RELAY_BASE_URL

    fun setRelayBaseUrl(context: Context, url: String) {
        val clean = url.trim().trimEnd('/').ifEmpty { DEFAULT_RELAY_BASE_URL }
        metaPrefs(context).edit().putString(KEY_RELAY_URL, clean).apply()
    }

    fun getUserId(context: Context): String =
        metaPrefs(context).getString(KEY_USER_ID, DEFAULT_USER_ID)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: DEFAULT_USER_ID

    fun setUserId(context: Context, userId: String) {
        val clean = userId.trim().ifEmpty { DEFAULT_USER_ID }
        metaPrefs(context).edit().putString(KEY_USER_ID, clean).apply()
    }

    /**
     * Reads ONLY from Android Keystore EncryptedSharedPreferences (`daotv_cloud_r2_relay_secure`).
     * Never falls back to BuildConfig or any hardcoded literal (fail-closed auth).
     */
    fun getApiToken(context: Context): String =
        securePrefs(context)?.getString(KEY_API_TOKEN, null)?.trim().orEmpty()

    fun hasToken(context: Context): Boolean = getApiToken(context).isNotEmpty()

    fun saveApiToken(context: Context, token: String): Boolean {
        val prefs = securePrefs(context) ?: return false
        return try {
            prefs.edit().putString(KEY_API_TOKEN, token.trim()).commit()
        } catch (_: Exception) {
            false
        }
    }

    fun clearApiToken(context: Context) {
        val prefs = securePrefs(context)
        if (prefs != null) {
            runCatching { prefs.edit().remove(KEY_API_TOKEN).commit() }
        }
    }

    /** Default strictly ON for R2 per spec. */
    fun isCompressionEnabled(context: Context): Boolean =
        metaPrefs(context).getBoolean(KEY_COMPRESS_ENABLED, true)

    fun setCompressionEnabled(context: Context, enabled: Boolean) =
        metaPrefs(context).edit().putBoolean(KEY_COMPRESS_ENABLED, enabled).apply()

    fun getCompressionQuality(context: Context): CompressionQuality =
        CompressionQuality.fromId(metaPrefs(context).getString(KEY_COMPRESS_QUALITY, CompressionQuality.BALANCED.id))

    fun setCompressionQuality(context: Context, quality: CompressionQuality) =
        metaPrefs(context).edit().putString(KEY_COMPRESS_QUALITY, quality.id).apply()

    /** Default OFF: keep local copy until user opts in. */
    fun isDeleteLocalAfterUpload(context: Context): Boolean =
        metaPrefs(context).getBoolean(KEY_DELETE_LOCAL, false)

    fun setDeleteLocalAfterUpload(context: Context, enabled: Boolean) =
        metaPrefs(context).edit().putBoolean(KEY_DELETE_LOCAL, enabled).apply()

    fun getTrackedUsedBytes(context: Context): Long =
        metaPrefs(context).getLong(KEY_TRACKED_BYTES, 0L).coerceAtLeast(0L)

    fun setTrackedUsedBytes(context: Context, bytes: Long) =
        metaPrefs(context).edit().putLong(KEY_TRACKED_BYTES, bytes.coerceAtLeast(0L)).apply()

    fun addTrackedUsedBytes(context: Context, deltaBytes: Long) =
        setTrackedUsedBytes(context, getTrackedUsedBytes(context) + deltaBytes)

    fun setVerifiedUsedBytes(context: Context, bytes: Long) {
        metaPrefs(context).edit()
            .putLong(KEY_TRACKED_BYTES, bytes.coerceAtLeast(0L))
            .putLong(KEY_QUOTA_VERIFIED_MS, System.currentTimeMillis())
            .apply()
    }

    fun isQuotaVerified(context: Context): Boolean =
        metaPrefs(context).getLong(KEY_QUOTA_VERIFIED_MS, 0L) > 0L

    fun getLastError(context: Context): String? =
        metaPrefs(context).getString(KEY_LAST_ERROR, null)?.takeIf { it.isNotBlank() }

    fun setLastError(context: Context, err: String?) =
        metaPrefs(context).edit().putString(KEY_LAST_ERROR, err).apply()

    fun setCompressedSummary(context: Context, recordingId: String, summary: String) {
        metaPrefs(context).edit().putString(KEY_COMPRESSED_SUMMARY_PREFIX + recordingId, summary).apply()
    }

    fun getCompressedSummary(context: Context, recordingId: String): String? =
        metaPrefs(context).getString(KEY_COMPRESSED_SUMMARY_PREFIX + recordingId, null)?.takeIf { it.isNotBlank() }

    fun saveMultipartState(context: Context, state: R2MultipartState) {
        metaPrefs(context).edit().putString(KEY_MULTIPART_PREFIX + state.recordingId, state.toJson()).apply()
    }

    fun loadMultipartState(context: Context, recordingId: String): R2MultipartState? =
        metaPrefs(context).getString(KEY_MULTIPART_PREFIX + recordingId, null)?.let(R2MultipartState::fromJson)

    fun clearMultipartState(context: Context, recordingId: String) {
        metaPrefs(context).edit().remove(KEY_MULTIPART_PREFIX + recordingId).apply()
    }
}
