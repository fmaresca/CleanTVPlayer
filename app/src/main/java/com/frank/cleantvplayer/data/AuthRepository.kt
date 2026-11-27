package com.frank.cleantvplayer.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AuthRepository(
    private val context: Context,
    private val apiClient: MediaApiClient = MediaApiClient.getInstance(context)
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    companion object {
        private const val PREFS_NAME = "auth_session_prefs"
        private const val KEY_TOKEN = "auth_token"
        private const val KEY_USER = "auth_user"
        private const val KEY_IS_LOGGED_IN = "is_logged_in"

        const val ERROR_SUCCESS = 0
        const val ERROR_TOKEN_EXPIRED_3 = 3
        const val ERROR_TOKEN_EXPIRED_4 = 4
        const val ERROR_ACCOUNT_LOCKED = 7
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

    fun getToken(): String? = token

    fun isLoggedIn(): Boolean = isLoggedIn

    fun getCurrentUser(): String? = currentUser

    fun isSuccess(error: Int): Boolean = error == ERROR_SUCCESS

    fun isTokenExpired(error: Int): Boolean =
        error == ERROR_TOKEN_EXPIRED_3 || error == ERROR_TOKEN_EXPIRED_4

    fun isAccountLocked(error: Int): Boolean = error == ERROR_ACCOUNT_LOCKED

    fun handleAuthError(error: Int): String {
        return when (error) {
            ERROR_SUCCESS -> "Success"
            ERROR_TOKEN_EXPIRED_3, ERROR_TOKEN_EXPIRED_4 -> "Session token has expired or is invalid. Please log in again."
            ERROR_ACCOUNT_LOCKED -> "Account is locked. Please contact support or administrator."
            else -> "Authentication failed (code: $error)."
        }
    }

    fun invalidateSession() {
        prefs.edit().apply {
            remove(KEY_TOKEN)
            putBoolean(KEY_IS_LOGGED_IN, false)
            apply()
        }
    }

    fun logout() {
        prefs.edit().clear().apply()
    }

    suspend fun login(user: String, pass: String): Result<LoginResponse> = withContext(Dispatchers.IO) {
        val result = apiClient.login(user, pass)
        result.onSuccess { response ->
            if (response.error == ERROR_SUCCESS && !response.token.isNullOrBlank()) {
                token = response.token
                currentUser = user
                prefs.edit().putBoolean(KEY_IS_LOGGED_IN, true).apply()
            } else if (isTokenExpired(response.error)) {
                invalidateSession()
            }
        }
        result
    }
}
