package com.frank.cleantvplayer.cloud

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Per-provider Android Keystore encrypted token store.
 * Uses a dedicated MasterKey alias so corruption recovery NEVER cascades
 * into AuthRepository, SubtitleApiKeyStore, ByokKeyStore, or DeepLinkSecurityHelper.
 */
object CloudTokenStore {
    private const val TAG = "CloudTokenStore"
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val KEY_ACCESS = "access_token"
    private const val KEY_REFRESH = "refresh_token"
    private const val KEY_EXPIRES_AT = "expires_at_ms"
    private const val KEY_EMAIL = "account_label"
    private const val ENC_PREFIX = "enc:v1:"
    private const val SESSION_KEY_ALIAS_PREFIX = "daotv_cloud_sess_"

    private fun masterAliasFor(providerId: String): String = "daotv_cloud_${providerId}_master_key"
    private fun prefsNameFor(providerId: String): String = "daotv_cloud_${providerId}_tokens"

    private fun createEncryptedPrefs(appCtx: Context, providerId: String): SharedPreferences {
        val alias = masterAliasFor(providerId)
        val masterKey = MasterKey.Builder(appCtx, alias)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appCtx,
            prefsNameFor(providerId),
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun resetProviderOnly(appCtx: Context, providerId: String, error: Throwable) {
        val alias = masterAliasFor(providerId)
        val prefsName = prefsNameFor(providerId)
        runCatching {
            Log.w(TAG, "Recovering encrypted token store for provider=$providerId", error)
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(alias)) {
                ks.deleteEntry(alias)
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                appCtx.deleteSharedPreferences(prefsName)
            } else {
                appCtx.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }

    private fun getPrefs(context: Context, providerId: String): SharedPreferences? {
        val appCtx = context.applicationContext
        return try {
            createEncryptedPrefs(appCtx, providerId)
        } catch (e: GeneralSecurityException) {
            resetProviderOnly(appCtx, providerId, e)
            runCatching { createEncryptedPrefs(appCtx, providerId) }.getOrNull()
        } catch (_: Exception) {
            null
        }
    }

    fun saveTokens(context: Context, providerId: String, tokens: TokenPair, accountLabel: String? = null): Boolean {
        val prefs = getPrefs(context, providerId) ?: return false
        return try {
            val editor = prefs.edit()
                .putString(KEY_ACCESS, tokens.accessToken)
                .putLong(KEY_EXPIRES_AT, tokens.expiresAtMs)
            if (!tokens.refreshToken.isNullOrBlank()) {
                editor.putString(KEY_REFRESH, tokens.refreshToken)
            }
            if (!accountLabel.isNullOrBlank()) {
                editor.putString(KEY_EMAIL, accountLabel)
            }
            editor.commit()
        } catch (_: Exception) {
            false
        }
    }

    fun loadTokens(context: Context, providerId: String): TokenPair? {
        val prefs = getPrefs(context, providerId) ?: return null
        val access = prefs.getString(KEY_ACCESS, null)?.takeIf { it.isNotBlank() } ?: return null
        val refresh = prefs.getString(KEY_REFRESH, null)?.takeIf { it.isNotBlank() }
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        return TokenPair(accessToken = access, refreshToken = refresh, expiresAtMs = expiresAt)
    }

    fun getAccountLabel(context: Context, providerId: String): String? =
        getPrefs(context, providerId)?.getString(KEY_EMAIL, null)?.takeIf { it.isNotBlank() }

    fun isSignedIn(context: Context, providerId: String): Boolean {
        val tokens = loadTokens(context, providerId) ?: return false
        return tokens.accessToken.isNotBlank() || !tokens.refreshToken.isNullOrBlank()
    }

    private fun getOrCreateSessionKey(providerId: String): SecretKey {
        val alias = "$SESSION_KEY_ALIAS_PREFIX$providerId"
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        gen.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    /** Encrypts a sensitive string (e.g. resumable session_uri) with a per-provider Keystore AES-GCM key. */
    fun encryptString(providerId: String, plaintext: String?): String? {
        if (plaintext.isNullOrBlank()) return null
        if (plaintext.startsWith(ENC_PREFIX)) return plaintext
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSessionKey(providerId))
            val iv = cipher.iv
            val ct = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val payload = ByteArray(1 + iv.size + ct.size)
            payload[0] = iv.size.toByte()
            System.arraycopy(iv, 0, payload, 1, iv.size)
            System.arraycopy(ct, 0, payload, 1 + iv.size, ct.size)
            ENC_PREFIX + Base64.encodeToString(payload, Base64.NO_WRAP)
        } catch (_: Exception) {
            // Fail-closed: never fall back to writing plaintext session_uri to SQLite
            null
        }
    }

    /** Decrypts values written by [encryptString], passing legacy plaintext rows through untouched. */
    fun decryptString(providerId: String, stored: String?): String? {
        if (stored.isNullOrBlank()) return null
        if (!stored.startsWith(ENC_PREFIX)) return stored // legacy plaintext row
        return try {
            val raw = Base64.decode(stored.removePrefix(ENC_PREFIX), Base64.NO_WRAP)
            if (raw.size < 2) return null
            val ivLen = raw[0].toInt() and 0xFF
            if (raw.size < 1 + ivLen + 1) return null
            val iv = raw.copyOfRange(1, 1 + ivLen)
            val ct = raw.copyOfRange(1 + ivLen, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSessionKey(providerId), GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    fun clear(context: Context, providerId: String) {
        val prefs = getPrefs(context, providerId)
        if (prefs != null) {
            runCatching { prefs.edit().clear().commit() }
        } else {
            resetProviderOnly(context.applicationContext, providerId, IllegalStateException("Manual clear"))
        }
    }

    private val refreshLock = Any()

    /**
     * Returns a valid access token, refreshing automatically under a single-flight lock
     * if expiring within 2 minutes. Never replays a cached expired access token when
     * refreshToken is missing/blank.
     */
    fun getValidAccessToken(
        context: Context,
        provider: CloudProvider,
        forceRefresh: Boolean = false
    ): CloudResult<String> {
        val existing = loadTokens(context, provider.providerId)
            ?: return CloudResult.Err(401, "Not signed in to ${provider.displayName}", isUnauthorized = true)
        val now = System.currentTimeMillis()
        val needsRefresh = forceRefresh || existing.expiresAtMs <= now + 120_000L
        if (!needsRefresh && existing.accessToken.isNotBlank()) {
            return CloudResult.Ok(existing.accessToken)
        }
        synchronized(refreshLock) {
            val latest = loadTokens(context, provider.providerId)
                ?: return CloudResult.Err(401, "Not signed in to ${provider.displayName}", isUnauthorized = true)
            val recheckNow = System.currentTimeMillis()
            // Another concurrent caller may have already refreshed while waiting on refreshLock
            if (!forceRefresh && latest.expiresAtMs > recheckNow + 120_000L && latest.accessToken.isNotBlank()) {
                return CloudResult.Ok(latest.accessToken)
            }
            if (forceRefresh && latest.accessToken != existing.accessToken && latest.expiresAtMs > recheckNow + 120_000L) {
                return CloudResult.Ok(latest.accessToken)
            }
            val refreshToken = latest.refreshToken?.takeIf { it.isNotBlank() }
                ?: return CloudResult.Err(
                    401,
                    "Signed out: missing refresh token for ${provider.displayName}. Please sign in again.",
                    retryable = false,
                    isUnauthorized = true
                )
            return when (val r = provider.refresh(refreshToken)) {
                is CloudResult.Ok -> {
                    val merged = r.value.copy(refreshToken = r.value.refreshToken ?: refreshToken)
                    saveTokens(context, provider.providerId, merged)
                    CloudResult.Ok(merged.accessToken)
                }
                is CloudResult.Err -> r
            }
        }
    }
}
