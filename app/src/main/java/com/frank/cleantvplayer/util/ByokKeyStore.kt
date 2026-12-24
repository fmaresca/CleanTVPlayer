package com.frank.cleantvplayer.util

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/**
 * Stage 4 (v1.50.2-vc113): Encrypted BYOK API-key store (AES256-SIV / AES256-GCM).
 * - NO baked TMDB key.
 * - Optional override fields for SubDL / OpenSubtitles (baked BuildConfig defaults remain untouched).
 * - Keys are masked in UI and NEVER logged or included in diagnostics / bug reports.
 */
object ByokKeyStore {
    private const val PREFS_NAME = "daotv_byok_keys"
    private const val KEY_TMDB = "byok_tmdb_api_key"
    private const val KEY_SUBDL_OVERRIDE = "byok_subdl_api_key"
    private const val KEY_OPENSUB_OVERRIDE = "byok_opensubtitles_api_key"

    private fun createEncryptedPrefs(appCtx: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(appCtx)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appCtx,
            PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun resetCorruptKeystoreAndPrefs(appCtx: Context, error: Throwable) {
        runCatching {
            android.util.Log.w("ByokKeyStore", "Recovering corrupt encrypted prefs", error)
            val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(MasterKey.DEFAULT_MASTER_KEY_ALIAS)) {
                ks.deleteEntry(MasterKey.DEFAULT_MASTER_KEY_ALIAS)
            }
        }
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                appCtx.deleteSharedPreferences(PREFS_NAME)
            } else {
                appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }
    }

    private fun getEncryptedPrefs(context: Context): SharedPreferences? {
        val appCtx = context.applicationContext
        return try {
            createEncryptedPrefs(appCtx)
        } catch (e: java.security.GeneralSecurityException) {
            resetCorruptKeystoreAndPrefs(appCtx, e)
            runCatching { createEncryptedPrefs(appCtx) }.getOrNull()
        } catch (_: java.io.IOException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun safeGetKey(context: Context, key: String): String? {
        val appCtx = context.applicationContext
        return try {
            getEncryptedPrefs(appCtx)?.getString(key, null)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (e: java.security.GeneralSecurityException) {
            resetCorruptKeystoreAndPrefs(appCtx, e)
            runCatching {
                createEncryptedPrefs(appCtx).getString(key, null)?.trim()?.takeIf { it.isNotEmpty() }
            }.getOrNull()
        } catch (_: java.io.IOException) {
            null
        }
    }

    private fun safeSetKey(context: Context, key: String, value: String?) {
        val appCtx = context.applicationContext
        val clean = value?.trim().orEmpty()
        fun writeTo(p: SharedPreferences) {
            p.edit().apply {
                if (clean.isEmpty()) remove(key) else putString(key, clean)
            }.apply()
        }
        try {
            getEncryptedPrefs(appCtx)?.let { writeTo(it) }
        } catch (e: java.security.GeneralSecurityException) {
            resetCorruptKeystoreAndPrefs(appCtx, e)
            runCatching { writeTo(createEncryptedPrefs(appCtx)) }
        } catch (_: java.io.IOException) {
            // Ignore transient storage IO failure safely.
        }
    }

    fun getTmdbApiKey(context: Context): String? = safeGetKey(context, KEY_TMDB)

    fun setTmdbApiKey(context: Context, key: String?) = safeSetKey(context, KEY_TMDB, key)

    fun getSubdlApiKeyOverride(context: Context): String? = safeGetKey(context, KEY_SUBDL_OVERRIDE)

    fun setSubdlApiKeyOverride(context: Context, key: String?) = safeSetKey(context, KEY_SUBDL_OVERRIDE, key)

    fun getOpenSubtitlesApiKeyOverride(context: Context): String? = safeGetKey(context, KEY_OPENSUB_OVERRIDE)

    fun setOpenSubtitlesApiKeyOverride(context: Context, key: String?) = safeSetKey(context, KEY_OPENSUB_OVERRIDE, key)

    fun maskKey(key: String?): String {
        val clean = key?.trim().orEmpty()
        if (clean.isEmpty()) return "Not set"
        return if (clean.length <= 6) "••••••" else "••••••${clean.takeLast(4)}"
    }

    fun diagnosticsStatus(context: Context): String {
        val tmdb = if (getTmdbApiKey(context) != null) "set" else "none"
        val subdl = if (getSubdlApiKeyOverride(context) != null) "override" else "default"
        val os = if (getOpenSubtitlesApiKeyOverride(context) != null) "override" else "default"
        return "byok(tmdb=$tmdb subdl=$subdl opensub=$os)"
    }
}
