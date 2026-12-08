package com.frank.cleantvplayer.ui

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.frank.cleantvplayer.R
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ActivityLoginBinding
import com.frank.cleantvplayer.ui.phone.PhoneHomeActivity
import com.frank.cleantvplayer.util.DeviceModeManager
import kotlinx.coroutines.launch

class LoginActivity : FragmentActivity() {
    private lateinit var binding: ActivityLoginBinding
    private lateinit var authRepository: AuthRepository
    private var isPasswordVisible: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Lock to landscape only on TV devices; phones support portrait and rotation
        val isTv = DeviceModeManager.isTv(this)
        if (isTv) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }

        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        authRepository = AuthRepository(this)

        binding.cbRememberMe.isChecked = authRepository.isRememberMeEnabled()
        authRepository.lastStorageError?.let { err ->
            binding.tvLoginError.text = err
            binding.tvLoginError.visibility = View.VISIBLE
        }

        val savedUser = authRepository.getSavedUsername()
        val savedPass = authRepository.getSavedPassword()
        if (!savedUser.isNullOrBlank() && !savedPass.isNullOrEmpty()) {
            binding.etUsername.setText(savedUser)
            binding.etPassword.setText(savedPass)
            performLogin(savedUser, savedPass)
        }

        binding.btnTogglePassword.setOnClickListener {
            isPasswordVisible = !isPasswordVisible
            val selection = binding.etPassword.selectionEnd
            if (isPasswordVisible) {
                binding.etPassword.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
                binding.btnTogglePassword.setImageResource(R.drawable.ic_visibility)
            } else {
                binding.etPassword.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                binding.btnTogglePassword.setImageResource(R.drawable.ic_visibility_off)
            }
            if (selection >= 0) {
                binding.etPassword.setSelection(selection.coerceAtMost(binding.etPassword.text.length))
            }
        }

        binding.btnSignIn.setOnClickListener {
            val user = binding.etUsername.text.toString().trim()
            val pass = binding.etPassword.text.toString().trim()

            if (user.isEmpty() || pass.isEmpty()) {
                Toast.makeText(this, "Please enter username and password", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            performLogin(user, pass)
        }

        binding.btnSettings.setOnClickListener {
            showServerSettingsDialog()
        }
    }

    private fun performLogin(user: String, pass: String) {
        binding.tvLoginError.visibility = View.GONE
        binding.progressBar.visibility = View.VISIBLE
        binding.btnSignIn.isEnabled = false

        lifecycleScope.launch {
            try {
                val response = authRepository.login(user, pass)
                binding.progressBar.visibility = View.GONE
                binding.btnSignIn.isEnabled = true

                if (response.error == 0) {
                    if (binding.cbRememberMe.isChecked) {
                        val saved = authRepository.saveCredentials(user, pass)
                        if (!saved) {
                            Toast.makeText(
                                this@LoginActivity,
                                authRepository.lastStorageError ?: "Could not save credentials securely",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    } else {
                        authRepository.setRememberMeEnabled(false)
                        authRepository.clearSavedCredentials(resetRememberDefault = false)
                    }

                    Toast.makeText(this@LoginActivity, "Login successful", Toast.LENGTH_SHORT).show()
                    val isTv = DeviceModeManager.isTv(this@LoginActivity)
                    if (isTv) {
                        com.frank.cleantvplayer.tv.HomeScreenSyncWorker.schedule(applicationContext)
                        com.frank.cleantvplayer.tv.HomeScreenSyncManager.triggerSync(applicationContext, "post_login")
                    }
                    val target = if (isTv) MainBrowseActivity::class.java else PhoneHomeActivity::class.java
                    startActivity(Intent(this@LoginActivity, target))
                    finish()
                } else {
                    val msg = response.message ?: "Authentication failed (code: ${response.error})"
                    binding.tvLoginError.text = "Login failed: $msg"
                    binding.tvLoginError.visibility = View.VISIBLE
                    Toast.makeText(this@LoginActivity, "Login failed: $msg", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                binding.progressBar.visibility = View.GONE
                binding.btnSignIn.isEnabled = true
                val errMsg = "Error: ${e.message}"
                binding.tvLoginError.text = errMsg
                binding.tvLoginError.visibility = View.VISIBLE
                Toast.makeText(this@LoginActivity, errMsg, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun showServerSettingsDialog() {
        val config = ProviderConfig.load(this)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 24)
        }

        val etBaseUrl = EditText(this).apply {
            hint = "Base API URL (e.g. https://api.viu.rs/api)"
            setText(config.baseUrl)
        }
        val etUserAgent = EditText(this).apply {
            hint = "Custom User-Agent"
            setText(config.userAgent)
        }

        val btnMode = android.widget.Button(this).apply {
            val cur = DeviceModeManager.getInterfaceMode(this@LoginActivity)
            text = "Interface Mode: ${cur.uppercase()}"
            setOnClickListener {
                val modes = arrayOf("Auto (Detect)", "Force TV Mode", "Force Phone Mode")
                val curIdx = when (cur) {
                    DeviceModeManager.MODE_TV -> 1
                    DeviceModeManager.MODE_PHONE -> 2
                    else -> 0
                }
                AlertDialog.Builder(this@LoginActivity)
                    .setTitle("Select Interface Mode")
                    .setSingleChoiceItems(modes, curIdx) { d, which ->
                        val sel = when (which) {
                            1 -> DeviceModeManager.MODE_TV
                            2 -> DeviceModeManager.MODE_PHONE
                            else -> DeviceModeManager.MODE_AUTO
                        }
                        DeviceModeManager.setInterfaceMode(this@LoginActivity, sel)
                        text = "Interface Mode: ${sel.uppercase()}"
                        d.dismiss()
                        recreate()
                    }
                    .show()
            }
        }

        val btnLabs = android.widget.Button(this).apply {
            text = "DaoTV Labs & Fallbacks"
            setOnClickListener {
                val labels = arrayOf(
                    "Thai Subtitle Scraper / Local Import",
                    "Thai Voice Search (th-TH)",
                    "Aggressive Client Retry & Dialogs",
                    "Local Offline Favorites Cache",
                    "Background DVR Engine",
                    "Home-screen Channels (Android TV)"
                )
                val checked = booleanArrayOf(
                    com.frank.cleantvplayer.util.FallbackPreferences.isThaiSubtitlesEnabled(this@LoginActivity),
                    com.frank.cleantvplayer.util.FallbackPreferences.isThaiVoiceSearchEnabled(this@LoginActivity),
                    com.frank.cleantvplayer.util.FallbackPreferences.isAggressiveRetryEnabled(this@LoginActivity),
                    com.frank.cleantvplayer.util.FallbackPreferences.isLocalFavoritesCacheEnabled(this@LoginActivity),
                    com.frank.cleantvplayer.util.FallbackPreferences.isDvrEnabled(this@LoginActivity),
                    com.frank.cleantvplayer.util.FallbackPreferences.isHomeScreenChannelsEnabled(this@LoginActivity)
                )

                val currentPreset = com.frank.cleantvplayer.util.FallbackPreferences.getPlaybackBufferPreset(this@LoginActivity)
                AlertDialog.Builder(this@LoginActivity)
                    .setTitle("DaoTV Labs & Fallbacks")
                    .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                        when (which) {
                            0 -> com.frank.cleantvplayer.util.FallbackPreferences.setThaiSubtitlesEnabled(this@LoginActivity, isChecked)
                            1 -> com.frank.cleantvplayer.util.FallbackPreferences.setThaiVoiceSearchEnabled(this@LoginActivity, isChecked)
                            2 -> com.frank.cleantvplayer.util.FallbackPreferences.setAggressiveRetryEnabled(this@LoginActivity, isChecked)
                            3 -> com.frank.cleantvplayer.util.FallbackPreferences.setLocalFavoritesCacheEnabled(this@LoginActivity, isChecked)
                            4 -> com.frank.cleantvplayer.util.FallbackPreferences.setDvrEnabled(this@LoginActivity, isChecked)
                            5 -> {
                                com.frank.cleantvplayer.util.FallbackPreferences.setHomeScreenChannelsEnabled(this@LoginActivity, isChecked)
                                if (!isChecked) {
                                    com.frank.cleantvplayer.tv.HomeScreenChannelPublisher.deleteAllPublishedChannels(this@LoginActivity)
                                } else {
                                    com.frank.cleantvplayer.tv.HomeScreenSyncManager.triggerSync(this@LoginActivity.applicationContext, "toggle_on")
                                }
                            }
                        }
                    }
                    .setNeutralButton("Buffer: $currentPreset") { _, _ ->
                        val presets = arrayOf("Standard (Stability - 30s min / 60s max)", "Large (Flaky Wi-Fi - 60s min / 90s max)")
                        val sel = if (currentPreset == com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_LARGE) 1 else 0
                        AlertDialog.Builder(this@LoginActivity)
                            .setTitle("Playback Buffer Preset")
                            .setSingleChoiceItems(presets, sel) { d, w ->
                                val chosen = if (w == 1) com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_LARGE else com.frank.cleantvplayer.util.FallbackPreferences.BUFFER_PRESET_STANDARD
                                com.frank.cleantvplayer.util.FallbackPreferences.setPlaybackBufferPreset(this@LoginActivity, chosen)
                                Toast.makeText(this@LoginActivity, "Playback buffer set to: $chosen", Toast.LENGTH_SHORT).show()
                                d.dismiss()
                            }
                            .setNegativeButton("Cancel", null)
                            .show()
                    }
                    .setPositiveButton("Done", null)
                    .show()
            }
        }

        val btnImportM3u = android.widget.Button(this).apply {
            text = "Import Channels (M3U)"
            setOnClickListener {
                startActivity(Intent(this@LoginActivity, ImportM3uActivity::class.java))
            }
        }

        layout.addView(etBaseUrl)
        layout.addView(etUserAgent)
        layout.addView(btnMode)
        layout.addView(btnLabs)
        layout.addView(btnImportM3u)

        AlertDialog.Builder(this)
            .setTitle("Provider Server Settings")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val newUrl = etBaseUrl.text.toString().trim()
                val newUa = etUserAgent.text.toString().trim()
                ProviderConfig.saveOverrides(this, newUrl, newUa)
                com.frank.cleantvplayer.data.MediaApiClient.getInstance(this).reloadConfig()
                Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
