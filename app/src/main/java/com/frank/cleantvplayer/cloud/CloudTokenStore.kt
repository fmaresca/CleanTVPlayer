package com.frank.cleantvplayer.cloud

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.security.GeneralSecurityException
import java.security.KeyStore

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

    fun clear(context: Context, providerId: String) {
        val prefs = getPrefs(context, providerId)
        if (prefs != null) {
            runCatching { prefs.edit().clear().commit() }
        } else {
            resetProviderOnly(context.applicationContext, providerId, IllegalStateException("Manual clear"))
        }
    }

    /**
     * Returns a valid access token, refreshing automatically if expiring within 2 minutes.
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
        val refreshToken = existing.refreshToken
            ?: return if (!forceRefresh && existing.accessToken.isNotBlank()) {
                CloudResult.Ok(existing.accessToken)
            } else {
                CloudResult.Err(401, "Session expired. Please sign in to ${provider.displayName} again.", isUnauthorized = true)
            }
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
