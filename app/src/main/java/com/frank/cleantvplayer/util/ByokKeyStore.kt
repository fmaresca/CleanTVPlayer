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

    private fun getEncryptedPrefs(context: Context): SharedPreferences? {
        val appCtx = context.applicationContext
        return try {
            createEncryptedPrefs(appCtx)
        } catch (e: java.security.GeneralSecurityException) {
            // Keystore corruption / AEADBadTagException recovery: delete corrupt prefs & retry once.
            runCatching {
                android.util.Log.w("ByokKeyStore", "Recovering corrupt encrypted prefs", e)
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                    appCtx.deleteSharedPreferences(PREFS_NAME)
                } else {
                    appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
                }
            }
            runCatching { createEncryptedPrefs(appCtx) }.getOrNull()
        } catch (_: Exception) {
            null
        }
    }

    fun getTmdbApiKey(context: Context): String? =
        getEncryptedPrefs(context)?.getString(KEY_TMDB, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setTmdbApiKey(context: Context, key: String?) {
        val clean = key?.trim().orEmpty()
        getEncryptedPrefs(context)?.edit()?.apply {
            if (clean.isEmpty()) remove(KEY_TMDB) else putString(KEY_TMDB, clean)
        }?.apply()
    }

    fun getSubdlApiKeyOverride(context: Context): String? =
        getEncryptedPrefs(context)?.getString(KEY_SUBDL_OVERRIDE, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setSubdlApiKeyOverride(context: Context, key: String?) {
        val clean = key?.trim().orEmpty()
        getEncryptedPrefs(context)?.edit()?.apply {
            if (clean.isEmpty()) remove(KEY_SUBDL_OVERRIDE) else putString(KEY_SUBDL_OVERRIDE, clean)
        }?.apply()
    }

    fun getOpenSubtitlesApiKeyOverride(context: Context): String? =
        getEncryptedPrefs(context)?.getString(KEY_OPENSUB_OVERRIDE, null)?.trim()?.takeIf { it.isNotEmpty() }

    fun setOpenSubtitlesApiKeyOverride(context: Context, key: String?) {
        val clean = key?.trim().orEmpty()
        getEncryptedPrefs(context)?.edit()?.apply {
            if (clean.isEmpty()) remove(KEY_OPENSUB_OVERRIDE) else putString(KEY_OPENSUB_OVERRIDE, clean)
        }?.apply()
    }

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
