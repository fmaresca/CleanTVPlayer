package com.frank.cleantvplayer.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AuthRepository(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val apiClient = MediaApiClient(context)

    companion object {
        private const val PREFS_NAME = "auth_session_prefs"
        private const val KEY_TOKEN = "auth_token"
        private const val KEY_USER = "auth_user"
        private const val KEY_IS_LOGGED_IN = "is_logged_in"
    }

    var token: String?
        get() = prefs.getString(KEY_TOKEN, null)
        private set(value) {
            prefs.edit().putString(KEY_TOKEN, value).apply()
        }

    var currentUser: String?
        get() = prefs.getString(KEY_USER, null)
        private set(value) {
            prefs.edit().putString(KEY_USER, value).apply()
        }

    val isLoggedIn: Boolean
        get() = prefs.getBoolean(KEY_IS_LOGGED_IN, false) && !token.isNullOrBlank()

    suspend fun login(user: String, pass: String): Result<LoginResponse> = withContext(Dispatchers.IO) {
        val result = apiClient.login(user, pass)
        result.onSuccess { response ->
            if (response.error == 0 && !response.token.isNullOrBlank()) {
                token = response.token
                currentUser = user
                prefs.edit().putBoolean(KEY_IS_LOGGED_IN, true).apply()
            }
        }
        result
    }

    fun logout() {
        prefs.edit().clear().apply()
    }
}
