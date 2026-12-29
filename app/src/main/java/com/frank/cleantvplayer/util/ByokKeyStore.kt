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
    private const val LEGACY_PREFS_NAME = "daotv_byok_keys"
    private const val PREFS_NAME = "daotv_byok_keys_v2"
    private const val META_PREFS_NAME = "daotv_byok_keys_meta"
    private const val KEY_MIGRATED = "migrated_to_v2"
    private const val MASTER_KEY_ALIAS = "daotv_byok_keys_master_key"
    private const val KEY_TMDB = "byok_tmdb_api_key"
    private const val KEY_SUBDL_OVERRIDE = "byok_subdl_api_key"
    private const val KEY_OPENSUB_OVERRIDE = "byok_opensubtitles_api_key"

    @Volatile
    private var migrationChecked = false

    private fun createLegacyPrefs(appCtx: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(appCtx)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            appCtx,
            LEGACY_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    private fun createEncryptedPrefs(appCtx: Context): SharedPreferences {
        migrateLegacyIfNeeded(appCtx)
        val masterKey = MasterKey.Builder(appCtx, MASTER_KEY_ALIAS)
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

    private fun migrateLegacyIfNeeded(appCtx: Context) {
        if (migrationChecked) return
        synchronized(this) {
            if (migrationChecked) return
            val meta = appCtx.getSharedPreferences(META_PREFS_NAME, Context.MODE_PRIVATE)
            if (meta.getBoolean(KEY_MIGRATED, false)) {
                migrationChecked = true
                return
            }
            val legacyFile = java.io.File(appCtx.applicationInfo.dataDir, "shared_prefs/$LEGACY_PREFS_NAME.xml")
            if (!legacyFile.exists()) {
                meta.edit().putBoolean(KEY_MIGRATED, true).apply()
                migrationChecked = true
                return
            }
            try {
                val newMasterKey = MasterKey.Builder(appCtx, MASTER_KEY_ALIAS)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                val target = EncryptedSharedPreferences.create(
                    appCtx,
                    PREFS_NAME,
                    newMasterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
                val existingV2 = target.all
                val editor = target.edit()
                var expectedCount = 0
                // Try BOTH legacy shared default alias (vc130) and isolated alias (vc131), with v2 winning
                val candidates = listOf(null, MASTER_KEY_ALIAS)
                for (alias in candidates) {
                    runCatching {
                        val mk = if (alias == null) {
                            MasterKey.Builder(appCtx).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
                        } else {
                            MasterKey.Builder(appCtx, alias).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
                        }
                        val legacy = EncryptedSharedPreferences.create(
                            appCtx,
                            LEGACY_PREFS_NAME,
                            mk,
                            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                        )
                        for ((k, v) in legacy.all) {
                            if (v is String && v.isNotBlank() && (existingV2[k] as? String).isNullOrBlank()) {
                                editor.putString(k, v)
                                expectedCount++
                            }
                        }
                    }
                }
                val committed = editor.commit()
                if (committed && (expectedCount == 0 || target.all.size >= expectedCount)) {
                    meta.edit().putBoolean(KEY_MIGRATED, true).commit()
                    runCatching {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                            appCtx.deleteSharedPreferences(LEGACY_PREFS_NAME)
                        } else {
                            appCtx.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.w("ByokKeyStore", "Legacy key migration deferred", e)
            }
            migrationChecked = true
        }
    }

    private fun resetCorruptKeystoreAndPrefs(appCtx: Context, error: Throwable) {
        // Do NOT delete MasterKey.DEFAULT_MASTER_KEY_ALIAS here — it is shared with
        // AuthRepository and DeepLinkSecurityHelper. Only clear this store's own prefs file.
        runCatching {
            android.util.Log.w("ByokKeyStore", "Recovering corrupt encrypted prefs (isolated alias=$MASTER_KEY_ALIAS)", error)
            val ks = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (ks.containsAlias(MASTER_KEY_ALIAS)) ks.deleteEntry(MASTER_KEY_ALIAS)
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
