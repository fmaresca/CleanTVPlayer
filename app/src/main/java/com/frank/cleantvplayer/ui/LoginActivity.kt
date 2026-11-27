package com.frank.cleantvplayer.ui

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.databinding.ActivityLoginBinding
import kotlinx.coroutines.launch

class LoginActivity : AppCompatActivity() {
    private lateinit var binding: ActivityLoginBinding
    private lateinit var authRepository: AuthRepository

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        authRepository = AuthRepository(this)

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
        binding.progressBar.visibility = View.VISIBLE
        binding.btnSignIn.isEnabled = false

        lifecycleScope.launch {
            try {
                val response = authRepository.login(user, pass)
                binding.progressBar.visibility = View.GONE
                binding.btnSignIn.isEnabled = true

                if (response.error == 0) {
                    Toast.makeText(this@LoginActivity, "Login successful", Toast.LENGTH_SHORT).show()
                    startActivity(Intent(this@LoginActivity, MainBrowseActivity::class.java))
                    finish()
                } else {
                    val msg = response.message ?: "Authentication failed (code: ${response.error})"
                    Toast.makeText(this@LoginActivity, "Login failed: $msg", Toast.LENGTH_LONG).show()
                }
            } catch (e: Exception) {
                binding.progressBar.visibility = View.GONE
                binding.btnSignIn.isEnabled = true
                Toast.makeText(this@LoginActivity, "Error: ${e.message}", Toast.LENGTH_LONG).show()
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
            hint = "Base API URL (e.g. https://my-iptv-server.com)"
            setText(config.baseUrl)
        }
        val etUserAgent = EditText(this).apply {
            hint = "Custom User-Agent"
            setText(config.userAgent)
        }

        layout.addView(etBaseUrl)
        layout.addView(etUserAgent)

        AlertDialog.Builder(this)
            .setTitle("Provider Server Settings")
            .setView(layout)
            .setPositiveButton("Save") { _, _ ->
                val newUrl = etBaseUrl.text.toString().trim()
                val newUa = etUserAgent.text.toString().trim()
                ProviderConfig.saveOverrides(this, newUrl, newUa)
                Toast.makeText(this, "Settings saved", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
