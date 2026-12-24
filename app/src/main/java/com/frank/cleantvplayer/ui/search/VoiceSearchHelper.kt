package com.frank.cleantvplayer.ui.search

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.view.View
import android.widget.Toast
import androidx.activity.result.ActivityResult
import androidx.activity.result.ActivityResultLauncher

import com.frank.cleantvplayer.util.FallbackPreferences

/**
 * Shared system speech-recognizer launcher using RecognizerIntent.ACTION_RECOGNIZE_SPEECH.
 * Does not require RECORD_AUDIO permission and safely falls back to text input if unavailable.
 */
object VoiceSearchHelper {

    fun buildSpeechIntent(context: Context, prompt: String, preferOffline: Boolean = false): Intent {
        val thaiEnabled = runCatching { FallbackPreferences.isThaiVoiceSearchEnabled(context) }.getOrDefault(false)
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, preferOffline)
            if (thaiEnabled) {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "th-TH")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "th-TH")
                putExtra(RecognizerIntent.EXTRA_SUPPORTED_LANGUAGES, arrayListOf("th-TH", "en-US"))
            } else {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "en-US")
            }
        }
    }

    fun messageForResultCode(resultCode: Int): String = when (resultCode) {
        RecognizerIntent.RESULT_NO_MATCH -> "No speech matched — try again or type"
        RecognizerIntent.RESULT_NETWORK_ERROR -> "Voice network error — check connection or type"
        RecognizerIntent.RESULT_AUDIO_ERROR -> "Microphone error — type to search"
        RecognizerIntent.RESULT_SERVER_ERROR -> "Voice service busy — type to search"
        RecognizerIntent.RESULT_CLIENT_ERROR -> "Voice input error — type to search"
        else -> "Voice search cancelled"
    }

    fun launch(
        context: Context,
        launcher: ActivityResultLauncher<Intent>,
        prompt: String,
        fallbackFocusView: View? = null
    ) {
        val intent = buildSpeechIntent(context, prompt)
        val resolved = context.packageManager.resolveActivity(intent, 0)
        if (resolved == null) {
            Toast.makeText(
                context,
                "Voice search unavailable — type to search",
                Toast.LENGTH_SHORT
            ).show()
            fallbackFocusView?.requestFocus()
            return
        }
        try {
            launcher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(
                context,
                "Voice search unavailable — type to search",
                Toast.LENGTH_SHORT
            ).show()
            fallbackFocusView?.requestFocus()
        }
    }

    fun extractQuery(result: ActivityResult): String? {
        if (result.resultCode != Activity.RESULT_OK) return null
        val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
        return matches?.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
    }
}
