package com.frank.cleantvplayer.util

import android.content.Context
import android.content.SharedPreferences

object FallbackPreferences {
    private const val PREFS_NAME = "daotv_fallback_preferences"

    private const val KEY_THAI_SUBTITLES = "pref_fallback_thai_subtitles"
    private const val KEY_THAI_VOICE_SEARCH = "pref_fallback_thai_voice_search"
    private const val KEY_AGGRESSIVE_RETRY = "pref_fallback_aggressive_retry"
    private const val KEY_LOCAL_FAVORITES = "pref_fallback_local_favorites"
    private const val KEY_DVR_ENABLED = "pref_fallback_dvr_enabled"
    private const val KEY_PLAYBACK_BUFFER = "pref_fallback_playback_buffer"
    private const val KEY_HOME_SCREEN_CHANNELS = "pref_fallback_home_screen_channels"
    private const val KEY_LIVE_TIMESHIFT_BUFFER = "pref_live_timeshift_buffer"
    private const val KEY_PLAYER_ASPECT_MODE = "pref_player_aspect_mode"
    private const val KEY_AUTO_UPDATE_CHECK = "pref_auto_update_check"
    private const val KEY_LAST_UPDATE_CHECK_MS = "last_update_check_ms"
    private const val KEY_SKIPPED_UPDATE_VC = "skipped_version_code"
    private const val KEY_LAST_KNOWN_UPDATE_VC = "last_known_update_vc"
    private const val KEY_LAST_KNOWN_UPDATE_VN = "last_known_update_vn"
    private const val KEY_LAST_UPDATE_RESULT = "last_update_check_result"
    private const val KEY_PENDING_UPDATE_JSON = "pending_update_manifest_json"
    private const val KEY_DNS_OVER_HTTPS = "pref_dns_over_https"
    private const val KEY_VIDEO_TUNNELING = "pref_video_tunneling"
    private const val KEY_LAST_MANIFEST_ETAG = "last_manifest_etag"
    private const val KEY_THIRD_PARTY_METADATA = "pref_third_party_metadata_enrichment"
    private const val KEY_ABR_CAP_LIVE = "pref_abr_cap_live"
    private const val KEY_ABR_CAP_VOD = "pref_abr_cap_vod"
    private const val KEY_CMCD_ENABLED = "pref_cmcd_enabled"
    private const val KEY_DESCRIPTIVE_AUDIO = "pref_descriptive_audio"
    private const val KEY_VOD_SPEED = "pref_vod_playback_speed"
    private const val KEY_DEVICE_TIER_OVERRIDE = "pref_device_tier_override"
    private const val KEY_AUDIO_DELAY_MS = "pref_audio_delay_ms"
    private const val KEY_PHONE_LEAVE_PLAYER_ACTION = "pref_phone_leave_player_action"

    const val LEAVE_PLAYER_PIP = "pip"
    const val LEAVE_PLAYER_STOP = "stop"

    const val BUFFER_PRESET_STANDARD = "Standard"
    const val BUFFER_PRESET_LARGE = "Large"

    private fun getPrefs(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isThaiSubtitlesEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_THAI_SUBTITLES, true)
    }

    fun setThaiSubtitlesEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_THAI_SUBTITLES, enabled).apply()
    }

    fun isThaiVoiceSearchEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_THAI_VOICE_SEARCH, false)
    }

    fun setThaiVoiceSearchEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_THAI_VOICE_SEARCH, enabled).apply()
    }

    fun isAggressiveRetryEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_AGGRESSIVE_RETRY, false)
    }

    fun setAggressiveRetryEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_AGGRESSIVE_RETRY, enabled).apply()
    }

    fun isLocalFavoritesCacheEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_LOCAL_FAVORITES, false)
    }

    fun setLocalFavoritesCacheEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_LOCAL_FAVORITES, enabled).apply()
    }

    fun isDvrEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_DVR_ENABLED, true)
    }

    fun setDvrEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_DVR_ENABLED, enabled).apply()
    }

    fun isHomeScreenChannelsEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_HOME_SCREEN_CHANNELS, true)
    }

    fun setHomeScreenChannelsEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_HOME_SCREEN_CHANNELS, enabled).apply()
    }

    fun getPlaybackBufferPreset(context: Context): String {
        return getPrefs(context).getString(KEY_PLAYBACK_BUFFER, BUFFER_PRESET_STANDARD) ?: BUFFER_PRESET_STANDARD
    }

    fun setPlaybackBufferPreset(context: Context, preset: String) {
        getPrefs(context).edit().putString(KEY_PLAYBACK_BUFFER, preset).apply()
    }

    fun isLiveTimeshiftBufferEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_LIVE_TIMESHIFT_BUFFER, false)
    }

    fun setLiveTimeshiftBufferEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_LIVE_TIMESHIFT_BUFFER, enabled).apply()
    }

    fun getPlayerAspectMode(context: Context): Int {
        return getPrefs(context).getInt(KEY_PLAYER_ASPECT_MODE, 0).coerceIn(0, 2)
    }

    fun setPlayerAspectMode(context: Context, mode: Int) {
        getPrefs(context).edit().putInt(KEY_PLAYER_ASPECT_MODE, mode.coerceIn(0, 2)).apply()
    }

    fun isAutoUpdateCheckEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_AUTO_UPDATE_CHECK, true)
    }

    fun setAutoUpdateCheckEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_AUTO_UPDATE_CHECK, enabled).apply()
    }

    fun getLastUpdateCheckMs(context: Context): Long {
        return getPrefs(context).getLong(KEY_LAST_UPDATE_CHECK_MS, 0L)
    }

    fun setLastUpdateCheckMs(context: Context, tsMs: Long) {
        getPrefs(context).edit().putLong(KEY_LAST_UPDATE_CHECK_MS, tsMs).apply()
    }

    fun getSkippedUpdateVersionCode(context: Context): Int {
        return getPrefs(context).getInt(KEY_SKIPPED_UPDATE_VC, 0)
    }

    fun setSkippedUpdateVersionCode(context: Context, versionCode: Int) {
        getPrefs(context).edit().putInt(KEY_SKIPPED_UPDATE_VC, versionCode).apply()
    }

    fun setLastKnownUpdateVersion(context: Context, versionCode: Int, versionName: String) {
        getPrefs(context).edit()
            .putInt(KEY_LAST_KNOWN_UPDATE_VC, versionCode)
            .putString(KEY_LAST_KNOWN_UPDATE_VN, versionName)
            .apply()
    }

    fun getLastKnownUpdateVersionCode(context: Context): Int {
        return getPrefs(context).getInt(KEY_LAST_KNOWN_UPDATE_VC, 0)
    }

    fun getLastKnownUpdateVersionName(context: Context): String {
        return getPrefs(context).getString(KEY_LAST_KNOWN_UPDATE_VN, "") ?: ""
    }

    fun setLastUpdateCheckResult(context: Context, result: String) {
        getPrefs(context).edit().putString(KEY_LAST_UPDATE_RESULT, result).apply()
    }

    fun getLastUpdateCheckResult(context: Context): String {
        return getPrefs(context).getString(KEY_LAST_UPDATE_RESULT, "not_checked") ?: "not_checked"
    }

    fun setPendingUpdateManifestJson(context: Context, json: String?) {
        val editor = getPrefs(context).edit()
        if (json.isNullOrBlank()) editor.remove(KEY_PENDING_UPDATE_JSON)
        else editor.putString(KEY_PENDING_UPDATE_JSON, json)
        editor.apply()
    }

    fun getPendingUpdateManifestJson(context: Context): String? {
        return getPrefs(context).getString(KEY_PENDING_UPDATE_JSON, null)?.takeIf { it.isNotBlank() }
    }

    fun isDnsOverHttpsEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_DNS_OVER_HTTPS, false)
    }

    fun setDnsOverHttpsEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_DNS_OVER_HTTPS, enabled).apply()
    }

    fun isTunnelingEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_VIDEO_TUNNELING, false)
    }

    fun setTunnelingEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_VIDEO_TUNNELING, enabled).apply()
    }

    fun getLastManifestEtag(context: Context): String? {
        return getPrefs(context).getString(KEY_LAST_MANIFEST_ETAG, null)?.takeIf { it.isNotBlank() }
    }

    fun setLastManifestEtag(context: Context, etag: String?) {
        val editor = getPrefs(context).edit()
        if (etag.isNullOrBlank()) editor.remove(KEY_LAST_MANIFEST_ETAG)
        else editor.putString(KEY_LAST_MANIFEST_ETAG, etag)
        editor.apply()
    }

    fun isThirdPartyMetadataEnabled(context: Context): Boolean {
        return getPrefs(context).getBoolean(KEY_THIRD_PARTY_METADATA, true)
    }

    fun setThirdPartyMetadataEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_THIRD_PARTY_METADATA, enabled).apply()
    }

    fun getAbrCapLive(context: Context): String =
        getPrefs(context).getString(KEY_ABR_CAP_LIVE, "auto") ?: "auto"

    fun setAbrCapLive(context: Context, capKey: String) {
        getPrefs(context).edit().putString(KEY_ABR_CAP_LIVE, capKey).apply()
    }

    fun getAbrCapVod(context: Context): String =
        getPrefs(context).getString(KEY_ABR_CAP_VOD, "auto") ?: "auto"

    fun setAbrCapVod(context: Context, capKey: String) {
        getPrefs(context).edit().putString(KEY_ABR_CAP_VOD, capKey).apply()
    }

    fun isCmcdEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_CMCD_ENABLED, false)

    fun setCmcdEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_CMCD_ENABLED, enabled).apply()
    }

    fun isDescriptiveAudioEnabled(context: Context): Boolean =
        getPrefs(context).getBoolean(KEY_DESCRIPTIVE_AUDIO, false)

    fun setDescriptiveAudioEnabled(context: Context, enabled: Boolean) {
        getPrefs(context).edit().putBoolean(KEY_DESCRIPTIVE_AUDIO, enabled).apply()
    }

    fun getVodPlaybackSpeed(context: Context): Float =
        getPrefs(context).getFloat(KEY_VOD_SPEED, 1.0f).coerceIn(0.75f, 2.0f)

    fun setVodPlaybackSpeed(context: Context, speed: Float) {
        getPrefs(context).edit().putFloat(KEY_VOD_SPEED, speed.coerceIn(0.75f, 2.0f)).apply()
    }

    fun getDeviceTierOverride(context: Context): String =
        getPrefs(context).getString(KEY_DEVICE_TIER_OVERRIDE, "auto") ?: "auto"

    fun setDeviceTierOverride(context: Context, tierKey: String) {
        getPrefs(context).edit().putString(KEY_DEVICE_TIER_OVERRIDE, tierKey.lowercase()).apply()
        DeviceCapabilities.invalidate()
    }

    fun getAudioDelayMs(context: Context): Int =
        getPrefs(context).getInt(KEY_AUDIO_DELAY_MS, 0).coerceIn(-500, 500)

    fun setAudioDelayMs(context: Context, delayMs: Int) {
        getPrefs(context).edit().putInt(KEY_AUDIO_DELAY_MS, delayMs.coerceIn(-500, 500)).apply()
    }

    fun normalizeLeavePlayerAction(raw: String?): String =
        if (raw.equals(LEAVE_PLAYER_STOP, ignoreCase = true)) LEAVE_PLAYER_STOP else LEAVE_PLAYER_PIP

    fun getPhoneLeavePlayerAction(context: Context): String =
        normalizeLeavePlayerAction(getPrefs(context).getString(KEY_PHONE_LEAVE_PLAYER_ACTION, LEAVE_PLAYER_PIP))

    fun setPhoneLeavePlayerAction(context: Context, action: String) {
        getPrefs(context).edit()
            .putString(KEY_PHONE_LEAVE_PLAYER_ACTION, normalizeLeavePlayerAction(action))
            .apply()
    }
}
