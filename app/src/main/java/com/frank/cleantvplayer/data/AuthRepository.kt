package com.frank.cleantvplayer.data

import android.content.Context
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

    fun getToken(): String = prefs.getString("tokenkey", "") ?: ""

    @get:JvmName("getAuthToken")
    val token: String get() = getToken()

    fun isLoggedIn(): Boolean = prefs.getBoolean("islogged", false) && getToken().isNotEmpty()

    @get:JvmName("checkIsLoggedIn")
    val isLoggedIn: Boolean get() = isLoggedIn()

    fun saveSession(token: String) {
        prefs.edit()
            .putString("tokenkey", token)
            .putBoolean("islogged", true)
            .apply()
    }

    fun clearSession() {
        prefs.edit()
            .remove("tokenkey")
            .putBoolean("islogged", false)
            .apply()
    }

    fun logout() = clearSession()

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
}
