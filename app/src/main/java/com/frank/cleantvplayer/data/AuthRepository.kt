package com.frank.cleantvplayer.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

data class LoginRequest(
    val user: String,
    val password: String
) {
    override fun toString(): String = "LoginRequest(user=$user, password=[redacted])"
}

data class LoginResponse(
    val token: String? = null,
    val error: Int = -1,
    val message: String? = null
) {
    override fun toString(): String =
        "LoginResponse(error=$error, hasToken=${!token.isNullOrEmpty()}, message=$message)"
}

class AuthRepository(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("cleantv_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val client = MediaApiClient.getInstance(appContext)

    @Volatile
    var lastStorageError: String? = null
        private set

    private val encryptedPrefs: SharedPreferences? by lazy {
        createOrRecoverEncryptedPrefs()
    }

    private fun createOrRecoverEncryptedPrefs(): SharedPreferences? {
        fun build(): SharedPreferences {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            return EncryptedSharedPreferences.create(
                appContext,
                "daotv_secure_creds",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }
        return try {
            build()
        } catch (e: Exception) {
            try {
                appContext.deleteSharedPreferences("daotv_secure_creds")
                build()
            } catch (retryErr: Exception) {
                lastStorageError = "Secure credential storage unavailable: ${retryErr.message}"
                null
            }
        }
    }

    fun getToken(): String {
        val ep = encryptedPrefs ?: return ""
        val secureToken = ep.getString("tokenkey", null)
        if (!secureToken.isNullOrEmpty()) return secureToken
        if (prefs.contains("tokenkey")) {
            prefs.edit().remove("tokenkey").apply()
        }
        return ""
    }

    @get:JvmName("getAuthToken")
    val token: String get() = getToken()

    fun isLoggedIn(): Boolean = prefs.getBoolean("islogged", false) && getToken().isNotEmpty()

    fun saveSession(token: String) {
        val ep = encryptedPrefs
        if (ep != null) {
            ep.edit().putString("tokenkey", token).apply()
            prefs.edit().remove("tokenkey").putBoolean("islogged", true).apply()
        } else {
            prefs.edit()
                .remove("tokenkey")
                .putBoolean("islogged", false)
                .apply()
        }
    }

    fun clearSession(clearSavedCreds: Boolean = false) {
        encryptedPrefs?.edit()?.remove("tokenkey")?.commit()
        prefs.edit()
            .remove("tokenkey")
            .putBoolean("islogged", false)
            .commit()
        if (clearSavedCreds) {
            clearSavedCredentials()
        }
    }

    /**
     * Step 1.2 (vc108): Explicit Logout clears active session token ONLY, sets require_manual_login = true,
     * and RETAINS saved_username, saved_password, remember_me_enabled, and saved_cred_origin.
     */
    fun logout() {
        encryptedPrefs?.edit()
            ?.remove("tokenkey")
            ?.putBoolean(KEY_REQUIRE_MANUAL_LOGIN, true)
            ?.commit()
        prefs.edit()
            .remove("tokenkey")
            .putBoolean("islogged", false)
            .commit()
    }

    fun isRequireManualLogin(): Boolean =
        encryptedPrefs?.getBoolean(KEY_REQUIRE_MANUAL_LOGIN, false) ?: false

    /**
     * Step 1.1 (vc108): Absent key defaults FALSE for fresh installs (explicit opt-in).
     * Existing upgraded installs with remember_me_enabled = true keep their opt-in intact.
     */
    fun isRememberMeEnabled(): Boolean {
        return encryptedPrefs?.getBoolean(KEY_REMEMBER_ME, false) ?: false
    }

    fun setRememberMeEnabled(enabled: Boolean) {
        encryptedPrefs?.edit()?.putBoolean(KEY_REMEMBER_ME, enabled)?.commit()
    }

    fun saveUsernameOnly(username: String) {
        val ep = encryptedPrefs ?: return
        ep.edit().putString(KEY_SAVED_USER, username).commit()
    }

    fun saveCredentials(username: String, password: String, baseUrl: String = ProviderConfig.load(appContext).baseUrl): Boolean {
        val ep = encryptedPrefs ?: return false
        val origin = originOf(baseUrl)
        ep.edit()
            .putString(KEY_SAVED_USER, username)
            .putString(KEY_SAVED_PASS, password)
            .putString(KEY_SAVED_ORIGIN, origin)
            .putBoolean(KEY_REMEMBER_ME, true)
            .putBoolean(KEY_REQUIRE_MANUAL_LOGIN, false)
            .commit()
        return true
    }

    fun removeSavedPasswordOnly() {
        encryptedPrefs?.edit()
            ?.remove(KEY_SAVED_PASS)
            ?.remove(KEY_SAVED_ORIGIN)
            ?.putBoolean(KEY_REMEMBER_ME, false)
            ?.putBoolean(KEY_REQUIRE_MANUAL_LOGIN, false)
            ?.commit()
    }

    fun getSavedUsername(): String? = encryptedPrefs?.getString(KEY_SAVED_USER, null)

    fun getSavedPassword(): String? = encryptedPrefs?.getString(KEY_SAVED_PASS, null)

    fun getSavedOrigin(): String? = encryptedPrefs?.getString(KEY_SAVED_ORIGIN, null)

    /**
     * Backfills `saved_cred_origin` for vc107-remembered users whose saved credentials predate
     * origin binding. Keeps username & password intact when on the current default origin.
     */
    fun backfillSavedOriginIfBlank(baseUrl: String = ProviderConfig.load(appContext).baseUrl): Boolean {
        val ep = encryptedPrefs ?: return false
        val savedUser = ep.getString(KEY_SAVED_USER, null)
        val savedPass = ep.getString(KEY_SAVED_PASS, null)
        val savedOrigin = ep.getString(KEY_SAVED_ORIGIN, null)
        if (!savedUser.isNullOrBlank() && !savedPass.isNullOrEmpty() && savedOrigin.isNullOrBlank()) {
            val origin = originOf(baseUrl)
            if (origin.isNotBlank()) {
                ep.edit().putString(KEY_SAVED_ORIGIN, origin).commit()
                return true
            }
        }
        return false
    }

    fun isSavedPasswordValidForOrigin(baseUrl: String = ProviderConfig.load(appContext).baseUrl): Boolean {
        if (!isRememberMeEnabled()) return false
        val pass = getSavedPassword()
        if (pass.isNullOrEmpty()) return false
        backfillSavedOriginIfBlank(baseUrl)
        val savedOrigin = getSavedOrigin()
        val currentOrigin = originOf(baseUrl)
        return isOriginMatch(savedOrigin, currentOrigin)
    }

    fun hasSavedCredentials(): Boolean {
        val u = getSavedUsername()
        return !u.isNullOrBlank() && isSavedPasswordValidForOrigin()
    }

    fun clearSavedCredentials(resetRememberDefault: Boolean = false) {
        val editor = encryptedPrefs?.edit() ?: return
        editor.remove(KEY_SAVED_USER)
            .remove(KEY_SAVED_PASS)
            .remove(KEY_SAVED_ORIGIN)
            .putBoolean(KEY_REMEMBER_ME, false)
            .putBoolean(KEY_REQUIRE_MANUAL_LOGIN, false)
        editor.commit()
    }

    suspend fun login(email: String, password: String): LoginResponse = withContext(Dispatchers.IO) {
        val config = ProviderConfig.load(appContext)
        val url = MediaApiClient.joinUrl(config.baseUrl, config.loginPath)
        val payload = gson.toJson(LoginRequest(email.trim(), password))
        val raw = client.postJson(url, payload)
            ?: return@withContext LoginResponse(error = -1, message = "Network connection failed")

        return@withContext try {
            val res = gson.fromJson(raw, LoginResponse::class.java)
            if (res.error == 0 && !res.token.isNullOrEmpty()) {
                saveSession(res.token)
            }
            res
        } catch (e: Exception) {
            LoginResponse(error = -1, message = e.message ?: "Invalid server response")
        }
    }

    companion object {
        private const val KEY_REMEMBER_ME = "remember_me_enabled"
        private const val KEY_SAVED_USER = "saved_username"
        private const val KEY_SAVED_PASS = "saved_password"
        private const val KEY_SAVED_ORIGIN = "saved_cred_origin"
        private const val KEY_REQUIRE_MANUAL_LOGIN = "require_manual_login"

        fun originOf(baseUrl: String): String {
            val parsed = baseUrl.trim().toHttpUrlOrNull() ?: return ""
            return "${parsed.scheme.lowercase()}://${parsed.host.lowercase()}:${parsed.port}"
        }

        fun isOriginMatch(savedOrigin: String?, currentOrigin: String): Boolean {
            if (savedOrigin.isNullOrBlank()) return true // Legacy upgrade pre-backfill
            if (currentOrigin.isBlank()) return false
            return savedOrigin.equals(currentOrigin, ignoreCase = true)
        }

        fun shouldAutoLogin(
            rememberMeEnabled: Boolean,
            hasUsername: Boolean,
            hasPassword: Boolean,
            originMatches: Boolean,
            fromLogout: Boolean,
            requireManualLogin: Boolean,
            alreadyAttemptedThisProcess: Boolean
        ): Boolean {
            return rememberMeEnabled &&
                hasUsername &&
                hasPassword &&
                originMatches &&
                !fromLogout &&
                !requireManualLogin &&
                !alreadyAttemptedThisProcess
        }
    }
}
