package com.frank.cleantvplayer.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.frank.cleantvplayer.data.ProviderConfig
import com.frank.cleantvplayer.tv.HomeScreenSyncManager
import com.frank.cleantvplayer.util.DeepLinkSecurityHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/**
 * Exported trampoline for external `daotv://playback` deep links (including Android TV Home Screen
 * channels). Validates and sanitizes query parameters before launching non-exported [PlaybackActivity].
 */
class PlaybackDeepLinkActivity : Activity() {

    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    data class SanitizedDeepLink(
        val streamId: Int,
        val title: String,
        val isLive: Boolean,
        val mediaType: String,
        val season: Int?,
        val episode: Int?,
        val streamUrl: String?
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uri = if (intent?.action == Intent.ACTION_VIEW) intent?.data else null
        val sanitized = parseAndValidateUri(uri)
        if (sanitized == null) {
            finish()
            return
        }

        val sig = uri?.getQueryParameter(DeepLinkSecurityHelper.QUERY_PARAM_SIG)
        val hasValidHmac = DeepLinkSecurityHelper.verifyPlaybackDeepLink(this, sanitized, sig)
        val config = ProviderConfig.load(this)
        val importedUrls = runCatching {
            com.frank.cleantvplayer.data.ImportedChannelRepository.getInstance(this)
                .getChannels()
                .mapNotNull { it.streamUrl.takeIf(String::isNotBlank) }
        }.getOrDefault(emptyList())
        val launchMode = classifyDeepLinkTrust(
            sanitized = sanitized,
            hasValidHmac = hasValidHmac,
            configuredProviderBaseUrls = listOf(config.baseUrl, config.epgUrl, config.epgTagsUrl),
            importedChannelUrls = importedUrls
        )

        when (launchMode) {
            DeepLinkLaunchMode.DIRECT_SIGNED -> {
                launchPlayback(sanitized, isUntrustedExternal = false)
                finish()
            }
            DeepLinkLaunchMode.CONFIRM_PROVIDER_OR_INTERNAL -> {
                showDeepLinkConfirmation(sanitized, isUntrustedExternal = false, sig = sig)
            }
            DeepLinkLaunchMode.CONFIRM_UNTRUSTED_EXTERNAL -> {
                showDeepLinkConfirmation(sanitized, isUntrustedExternal = true, sig = sig)
            }
            DeepLinkLaunchMode.REJECT -> {
                Toast.makeText(this, "Unable to open playback link", Toast.LENGTH_SHORT).show()
                finish()
            }
        }
    }

    private fun launchPlayback(sanitized: SanitizedDeepLink, isUntrustedExternal: Boolean) {
        val internalIntent = Intent(this, PlaybackActivity::class.java).apply {
            putExtra(PlaybackActivity.EXTRA_TITLE, sanitized.title)
            putExtra(PlaybackActivity.EXTRA_STREAM_ID, sanitized.streamId)
            putExtra(PlaybackActivity.EXTRA_IS_LIVE, sanitized.isLive)
            putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, sanitized.mediaType)
            putExtra(PlaybackActivity.EXTRA_UNTRUSTED_EXTERNAL, isUntrustedExternal)
            com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                this, sanitized.mediaType, sanitized.title, sanitized.season, sanitized.episode
            )
            if (sanitized.mediaType.equals("SERIES", ignoreCase = true) && sanitized.streamId > 0 &&
                sanitized.season != null && sanitized.episode != null &&
                sanitized.season >= 0 && sanitized.episode >= 0 &&
                !com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.isSuspectDefaultS1E1(
                    sanitized.title, sanitized.season, sanitized.episode
                )
            ) {
                putExtra(
                    PlaybackActivity.EXTRA_MEDIA_ID,
                    com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                        sanitized.streamId, sanitized.season, sanitized.episode
                    )
                )
            }
            sanitized.streamUrl?.let { putExtra(PlaybackActivity.EXTRA_STREAM_URL, it) }
        }
        startActivity(internalIntent)
    }

    private fun showDeepLinkConfirmation(
        sanitized: SanitizedDeepLink,
        isUntrustedExternal: Boolean,
        sig: String?
    ) {
        val parsed = sanitized.streamUrl?.toHttpUrlOrNull()
        val targetLabel = if (parsed != null) {
            "${parsed.scheme}://${parsed.host}"
        } else {
            "DaoTV channel #${sanitized.streamId}"
        }
        if (parsed != null && com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.isBlockedHostLiteral(parsed.host)) {
            finish()
            return
        }
        val needsHmacUpgrade = HomeScreenSyncManager.isHmacUpgradePending(this)
        val syncApplicable = HomeScreenSyncManager.isSyncApplicable(this)
        val blockPreSync = shouldBlockPreSyncConfirm(
            hasValidHmac = false,
            needsHmacUpgrade = needsHmacUpgrade,
            syncApplicable = syncApplicable
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle(if (isUntrustedExternal) "External Stream" else "Confirm Playback")
            .setMessage(
                if (blockPreSync) {
                    "Syncing Home Screen channels for \"$targetLabel\"…"
                } else {
                    "Play \"${sanitized.title}\" from $targetLabel?"
                }
            )
            .setPositiveButton(if (blockPreSync) "Syncing channels…" else "Play") { _, _ ->
                val stillBlocked = shouldBlockPreSyncConfirm(
                    hasValidHmac = DeepLinkSecurityHelper.verifyPlaybackDeepLink(this, sanitized, sig),
                    needsHmacUpgrade = HomeScreenSyncManager.isHmacUpgradePending(this),
                    syncApplicable = HomeScreenSyncManager.isSyncApplicable(this)
                )
                if (!stillBlocked) {
                    launchPlayback(sanitized, isUntrustedExternal = isUntrustedExternal)
                }
                finish()
            }
            .setNegativeButton("Cancel") { _, _ ->
                finish()
            }
            .setOnCancelListener {
                finish()
            }
            .create()
        dialog.show()
        val positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        val negativeBtn = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
        if (blockPreSync) {
            positiveBtn?.isEnabled = false
        }
        negativeBtn?.requestFocus()

        if (blockPreSync) {
            activityScope.launch {
                val syncResult = withTimeoutOrNull(10_000L) {
                    withContext(Dispatchers.IO) {
                        HomeScreenSyncManager.syncNow(applicationContext, "HMAC v2 pre-playback")
                    }
                }
                if (isFinishing || isDestroyed || !dialog.isShowing) return@launch

                val reVerified = DeepLinkSecurityHelper.verifyPlaybackDeepLink(
                    this@PlaybackDeepLinkActivity,
                    sanitized,
                    sig
                )
                val nowApplicable = HomeScreenSyncManager.isSyncApplicable(this@PlaybackDeepLinkActivity)
                val stillNeedsUpgrade = HomeScreenSyncManager.isHmacUpgradePending(this@PlaybackDeepLinkActivity)

                if (canConfirmAfterSync(reVerified, stillNeedsUpgrade, nowApplicable)) {
                    dialog.setMessage("Play \"${sanitized.title}\" from $targetLabel?")
                    positiveBtn?.text = "Play"
                    positiveBtn?.isEnabled = true
                } else if (syncResult == HomeScreenSyncManager.SyncResult.SUCCESS && !stillNeedsUpgrade) {
                    dialog.setMessage("Channel links were refreshed. Please re-open \"${sanitized.title}\" from the Home Screen.")
                    positiveBtn?.text = "Play"
                    positiveBtn?.isEnabled = false
                    negativeBtn?.requestFocus()
                } else {
                    dialog.setMessage("Unable to sync channels (offline or timed out). Cancel and retry when online.")
                    positiveBtn?.text = "Play"
                    positiveBtn?.isEnabled = false
                    negativeBtn?.requestFocus()
                }
            }
        }
    }

    override fun onDestroy() {
        activityScope.cancel()
        super.onDestroy()
    }

    enum class DeepLinkLaunchMode {
        DIRECT_SIGNED,
        CONFIRM_PROVIDER_OR_INTERNAL,
        CONFIRM_UNTRUSTED_EXTERNAL,
        REJECT
    }

    companion object {
        private val ALLOWED_MEDIA_TYPES = setOf("LIVE", "MOVIE", "SERIES", "RECORDING", "TRAILER")

        internal fun canConfirmAfterSync(
            tokenValid: Boolean,
            needsSync: Boolean,
            applicable: Boolean = true
        ): Boolean {
            return (tokenValid && !needsSync) || !applicable
        }

        internal fun shouldBlockPreSyncConfirm(
            hasValidHmac: Boolean,
            needsHmacUpgrade: Boolean,
            syncApplicable: Boolean = true
        ): Boolean {
            return !hasValidHmac && needsHmacUpgrade && syncApplicable
        }

        internal fun classifyDeepLinkTrust(
            sanitized: SanitizedDeepLink,
            hasValidHmac: Boolean,
            configuredProviderBaseUrls: List<String>,
            importedChannelUrls: List<String> = emptyList()
        ): DeepLinkLaunchMode {
            if (hasValidHmac) return DeepLinkLaunchMode.DIRECT_SIGNED

            val streamUrl = sanitized.streamUrl ?: return DeepLinkLaunchMode.CONFIRM_PROVIDER_OR_INTERNAL
            val parsedUrl = streamUrl.toHttpUrlOrNull() ?: return DeepLinkLaunchMode.REJECT

            val configuredUrls = configuredProviderBaseUrls.mapNotNull { it.trim().toHttpUrlOrNull() }
            val configuredHosts = configuredUrls
                .map { it.host.lowercase(Locale.US).trimEnd('.') }
                .toSet()

            if (DeepLinkSecurityHelper.isHostMatchingProvider(streamUrl, configuredHosts)) {
                val targetHost = parsedUrl.host.lowercase(Locale.US).trimEnd('.')
                val allowedSchemes = configuredUrls
                    .filter {
                        val h = it.host.lowercase(Locale.US).trimEnd('.')
                        targetHost == h || targetHost.endsWith(".$h")
                    }
                    .map { it.scheme.lowercase(Locale.US) }
                    .toSet()
                if (parsedUrl.scheme.equals("http", ignoreCase = true) && "http" !in allowedSchemes) {
                    return DeepLinkLaunchMode.REJECT
                }
                return DeepLinkLaunchMode.CONFIRM_PROVIDER_OR_INTERNAL
            }

            // Imported M3U hosts require explicit confirmation dialog when unsigned
            val importedHosts = importedChannelUrls.mapNotNull { it.trim().toHttpUrlOrNull()?.host?.lowercase(Locale.US)?.trimEnd('.') }.toSet()
            if (importedHosts.isNotEmpty() && DeepLinkSecurityHelper.isHostMatchingProvider(streamUrl, importedHosts)) {
                return DeepLinkLaunchMode.CONFIRM_UNTRUSTED_EXTERNAL
            }

            // Fail-closed (v1.57.6/v1.57.8): reject unknown external streamUrls on exported activity.
            return DeepLinkLaunchMode.REJECT
        }

        fun parseAndValidateUri(uri: Uri?): SanitizedDeepLink? {
            if (uri == null) return null
            val params = mutableMapOf<String, String?>()
            for (name in uri.queryParameterNames) {
                params[name] = uri.getQueryParameter(name)
            }
            return parseDeepLinkParams(uri.scheme, uri.host, params)
        }

        fun parseDeepLinkParams(
            scheme: String?,
            host: String?,
            params: Map<String, String?>
        ): SanitizedDeepLink? {
            if (!scheme.equals("daotv", ignoreCase = true) || !host.equals("playback", ignoreCase = true)) {
                return null
            }

            val streamId = params["streamId"]?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: -1
            val isLive = params["isLive"]?.trim()?.equals("true", ignoreCase = true) == true
            val rawType = params["mediaType"]?.trim()?.uppercase()
            val mediaType = if (rawType != null && rawType in ALLOWED_MEDIA_TYPES) {
                rawType
            } else {
                if (isLive) "LIVE" else "MOVIE"
            }

            val title = params["title"]?.trim()
                ?.replace(Regex("[\\r\\n]+"), " ")
                ?.take(160)
                ?.takeIf { it.isNotEmpty() }
                ?: "Video"

            val season = params["season"]?.trim()?.toIntOrNull()?.takeIf { it >= 0 }
            val episode = params["episode"]?.trim()?.toIntOrNull()?.takeIf { it >= 0 }

            val rawUrl = params["streamUrl"]?.trim()
            val safeStreamUrl = rawUrl?.takeIf {
                it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
            }

            // Reject empty/malformed deep links that have neither a valid streamId nor an http(s) streamUrl
            if (streamId <= 0 && safeStreamUrl == null) {
                return null
            }

            return SanitizedDeepLink(
                streamId = streamId,
                title = title,
                isLive = isLive,
                mediaType = mediaType,
                season = season,
                episode = episode,
                streamUrl = safeStreamUrl
            )
        }
    }
}
