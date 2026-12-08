package com.frank.cleantvplayer.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class LoginRequest(
    val user: String,
    val password: String
)

data class LoginResponse(
    val token: String? = null,
    val error: Int = -1,
    val message: String? = null
)

class AuthRepository(private val context: Context) {
    private val prefs = context.getSharedPreferences("cleantv_prefs", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val client = MediaApiClient.getInstance(context)

    @Volatile
    var lastStorageError: String? = null
        private set

    private val encryptedPrefs: SharedPreferences? by lazy {
        try {
            val masterKey = MasterKey.Builder(context.applicationContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()
            EncryptedSharedPreferences.create(
                context.applicationContext,
                "daotv_secure_creds",
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        } catch (e: Exception) {
            lastStorageError = "Secure credential storage unavailable: ${e.message}"
            null
        }
    }

    fun getToken(): String {
        val ep = encryptedPrefs
        if (ep != null) {
            val secureToken = ep.getString("tokenkey", null)
            if (!secureToken.isNullOrEmpty()) return secureToken
            // One-time migration from legacy plain SharedPreferences
            val legacy = prefs.getString("tokenkey", null)
            if (!legacy.isNullOrEmpty()) {
                ep.edit().putString("tokenkey", legacy).apply()
                prefs.edit().remove("tokenkey").apply()
                return legacy
            }
            return ""
        }
        return prefs.getString("tokenkey", "") ?: ""
    }

    @get:JvmName("getAuthToken")
    val token: String get() = getToken()

    fun isLoggedIn(): Boolean = prefs.getBoolean("islogged", false) && getToken().isNotEmpty()

    @get:JvmName("checkIsLoggedIn")
    val isLoggedIn: Boolean get() = isLoggedIn()

    fun saveSession(token: String) {
        val ep = encryptedPrefs
        if (ep != null) {
            ep.edit().putString("tokenkey", token).apply()
            prefs.edit().remove("tokenkey").putBoolean("islogged", true).apply()
        } else {
            prefs.edit()
                .putString("tokenkey", token)
                .putBoolean("islogged", true)
                .apply()
        }
    }

    fun clearSession(clearSavedCreds: Boolean = false) {
        encryptedPrefs?.edit()?.remove("tokenkey")?.apply()
        prefs.edit()
            .remove("tokenkey")
            .putBoolean("islogged", false)
            .apply()
        if (clearSavedCreds) {
            clearSavedCredentials(resetRememberDefault = true)
        }
    }

    fun logout() = clearSession(clearSavedCreds = true)

    fun isRememberMeEnabled(): Boolean {
        return encryptedPrefs?.getBoolean(KEY_REMEMBER_ME, true) ?: true
    }

    fun setRememberMeEnabled(enabled: Boolean) {
        encryptedPrefs?.edit()?.putBoolean(KEY_REMEMBER_ME, enabled)?.apply()
    }

    fun saveCredentials(username: String, password: String): Boolean {
        val ep = encryptedPrefs ?: return false
        ep.edit()
            .putString(KEY_SAVED_USER, username)
            .putString(KEY_SAVED_PASS, password)
            .putBoolean(KEY_REMEMBER_ME, true)
            .apply()
        return true
    }

    fun getSavedUsername(): String? = encryptedPrefs?.getString(KEY_SAVED_USER, null)

    fun getSavedPassword(): String? = encryptedPrefs?.getString(KEY_SAVED_PASS, null)

    fun hasSavedCredentials(): Boolean {
        val u = getSavedUsername()
        val p = getSavedPassword()
        return !u.isNullOrBlank() && !p.isNullOrEmpty()
    }

    fun clearSavedCredentials(resetRememberDefault: Boolean = false) {
        val editor = encryptedPrefs?.edit() ?: return
        editor.remove(KEY_SAVED_USER).remove(KEY_SAVED_PASS)
        if (resetRememberDefault) {
            editor.putBoolean(KEY_REMEMBER_ME, true)
        }
        editor.apply()
    }

    suspend fun login(email: String, password: String): LoginResponse = withContext(Dispatchers.IO) {
        val config = ProviderConfig.load(context)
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
    }
}
