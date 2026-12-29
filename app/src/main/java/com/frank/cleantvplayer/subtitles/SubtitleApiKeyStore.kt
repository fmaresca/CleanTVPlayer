package com.frank.cleantvplayer.subtitles

import android.app.AlertDialog
import android.content.Context
import android.content.SharedPreferences
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.frank.cleantvplayer.BuildConfig

object SubtitleApiKeyStore {
    private const val LEGACY_PREFS_NAME = "daotv_subtitle_api_keys"
    private const val PREFS_NAME = "daotv_subtitle_api_keys_v2"
    private const val META_PREFS_NAME = "daotv_subtitle_api_keys_meta"
    private const val KEY_MIGRATED = "migrated_to_v2"
    private const val MASTER_KEY_ALIAS = "daotv_subtitle_api_keys_master_key"
    private const val KEY_SUBDL = "subdl_api_key"
    private const val KEY_OPENSUBTITLES = "opensubtitles_api_key"
    private const val KEY_GEMINI = "gemini_api_key"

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
                android.util.Log.w("SubtitleApiKeyStore", "Legacy key migration deferred", e)
            }
            migrationChecked = true
        }
    }

    private fun resetCorruptKeystoreAndPrefs(appCtx: Context, error: Throwable) {
        // Do NOT delete MasterKey.DEFAULT_MASTER_KEY_ALIAS here — it is shared with
        // AuthRepository and DeepLinkSecurityHelper. Only clear this store's own prefs file.
        runCatching {
            android.util.Log.w("SubtitleApiKeyStore", "Recovering corrupt encrypted prefs (isolated alias=$MASTER_KEY_ALIAS)", error)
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

    private fun safeGetString(context: Context, key: String): String? {
        val appCtx = context.applicationContext
        return try {
            getEncryptedPrefs(appCtx)?.getString(key, null)?.trim()
        } catch (e: java.security.GeneralSecurityException) {
            resetCorruptKeystoreAndPrefs(appCtx, e)
            runCatching { createEncryptedPrefs(appCtx).getString(key, null)?.trim() }.getOrNull()
        } catch (_: java.io.IOException) {
            null
        }
    }

    fun getSubdlApiKey(context: Context): String {
        val stored = safeGetString(context, KEY_SUBDL)
        return if (!stored.isNullOrEmpty()) stored else BuildConfig.DEFAULT_SUBDL_API_KEY
    }

    fun getOpenSubtitlesApiKey(context: Context): String {
        val stored = safeGetString(context, KEY_OPENSUBTITLES)
        return if (!stored.isNullOrEmpty()) stored else BuildConfig.DEFAULT_OPENSUBTITLES_API_KEY
    }

    fun getGeminiApiKey(context: Context): String {
        val stored = safeGetString(context, KEY_GEMINI)
        return if (!stored.isNullOrEmpty()) stored else BuildConfig.DEFAULT_GEMINI_API_KEY
    }

    fun buildConfig(context: Context): SubtitlePipelineConfig {
        return SubtitlePipelineConfig(
            subdlApiKey = getSubdlApiKey(context),
            openSubtitlesApiKey = getOpenSubtitlesApiKey(context),
            geminiApiKey = getGeminiApiKey(context)
        )
    }

    fun saveKeys(context: Context, subdl: String, openSubtitles: String, gemini: String): Boolean {
        val appCtx = context.applicationContext
        fun writeTo(p: SharedPreferences) {
            p.edit()
                .putString(KEY_SUBDL, subdl.trim())
                .putString(KEY_OPENSUBTITLES, openSubtitles.trim())
                .putString(KEY_GEMINI, gemini.trim())
                .apply()
        }
        return try {
            val prefs = getEncryptedPrefs(appCtx) ?: return false
            writeTo(prefs)
            true
        } catch (e: java.security.GeneralSecurityException) {
            resetCorruptKeystoreAndPrefs(appCtx, e)
            runCatching {
                writeTo(createEncryptedPrefs(appCtx))
                true
            }.getOrDefault(false)
        } catch (_: java.io.IOException) {
            false
        }
    }

    fun showApiKeysDialog(context: Context) {
        val prefs = getEncryptedPrefs(context)
        val currentSubdl = prefs?.getString(KEY_SUBDL, "") ?: ""
        val currentOpenSubtitles = prefs?.getString(KEY_OPENSUBTITLES, "") ?: ""
        val currentGemini = prefs?.getString(KEY_GEMINI, "") ?: ""

        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16 * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, pad / 2)
        }

        val helperText = TextView(context).apply {
            text = "Family defaults are pre-configured. Optional personal override keys from SubDL, OpenSubtitles, or Google AI Studio stay on this device only."
            textSize = 12f
            setPadding(0, 0, 0, (8 * context.resources.displayMetrics.density).toInt())
        }
        layout.addView(helperText)

        fun addField(label: String, initialValue: String, hint: String): EditText {
            val tv = TextView(context).apply {
                text = label
                textSize = 13f
            }
            val et = EditText(context).apply {
                setText(initialValue)
                this.hint = hint
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                isSingleLine = true
            }
            layout.addView(tv)
            layout.addView(et)
            return et
        }

        val etSubdl = addField(
            "SubDL API Key (Tier 1 — optional)",
            currentSubdl,
            if (BuildConfig.DEFAULT_SUBDL_API_KEY.isNotBlank()) "Pre-configured (optional override)" else "Enter SubDL API key (optional)"
        )
        val etOpenSubs = addField(
            "OpenSubtitles API Key (Tier 2 — optional)",
            currentOpenSubtitles,
            if (BuildConfig.DEFAULT_OPENSUBTITLES_API_KEY.isNotBlank()) "Pre-configured (optional override)" else "Enter OpenSubtitles API key (optional)"
        )
        val etGemini = addField(
            "Gemini API Key (Tier 3 AI Translation — optional)",
            currentGemini,
            if (BuildConfig.DEFAULT_GEMINI_API_KEY.isNotBlank()) "Pre-configured (optional override)" else "Enter Gemini API key (optional)"
        )

        val currentTmdb = com.frank.cleantvplayer.util.ByokKeyStore.getTmdbApiKey(context).orEmpty()
        val etTmdb = addField(
            "TMDB API Key (BYOK Metadata — optional, no built-in key)",
            currentTmdb,
            "Enter personal TMDB API key (optional)"
        )

        com.frank.cleantvplayer.util.TvActionBarDialogHelper.showWithStickyActionBar(
            context = context,
            title = "API Keys (Subtitles / TMDB BYOK)",
            bodyView = layout,
            wrapInScrollView = true,
            syncLabel = "Clear",
            saveLabel = "Save",
            cancelLabel = "Cancel",
            isDirty = {
                etSubdl.text.toString() != currentSubdl ||
                    etOpenSubs.text.toString() != currentOpenSubtitles ||
                    etGemini.text.toString() != currentGemini ||
                    etTmdb.text.toString() != currentTmdb
            },
            onSync = { handle ->
                saveKeys(context, "", "", "")
                com.frank.cleantvplayer.util.ByokKeyStore.setTmdbApiKey(context, null)
                Toast.makeText(context, "Cleared custom API keys", Toast.LENGTH_SHORT).show()
                handle.dialog.dismiss()
            },
            onSave = { handle ->
                val ok = saveKeys(
                    context,
                    etSubdl.text.toString(),
                    etOpenSubs.text.toString(),
                    etGemini.text.toString()
                )
                com.frank.cleantvplayer.util.ByokKeyStore.setTmdbApiKey(context, etTmdb.text.toString())
                val msg = if (ok) "API keys saved securely" else "Encrypted storage unavailable"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                handle.dialog.dismiss()
            }
        )
    }
}
