package com.frank.cleantvplayer.cloud

import android.content.Context

object CloudPreferences {
    private const val PREFS_NAME = "daotv_cloud_prefs"

    private const val KEY_AUTO_UPLOAD = "auto_upload_enabled"
    private const val KEY_WIFI_ONLY = "wifi_only_upload"
    private const val KEY_BANDWIDTH_CAP_KBPS = "bandwidth_cap_kbps"
    private const val KEY_DELETE_LOCAL_AFTER_UPLOAD = "delete_local_after_verified_upload"
    private const val KEY_AUTO_BACKUP_ENABLED = "auto_backup_enabled"
    private const val KEY_AUTO_BACKUP_INTERVAL_DAYS = "auto_backup_interval_days"
    private const val KEY_LAST_BACKUP_MS = "last_backup_ms"
    private const val KEY_LAST_BACKUP_STATUS = "last_backup_status"
    private const val KEY_DVR_FOLDER_ID = "gdrive_dvr_folder_id"
    private const val KEY_BACKUP_FOLDER_ID = "gdrive_backup_folder_id"
    private const val KEY_QUOTA_LIMIT = "gdrive_quota_limit"
    private const val KEY_QUOTA_USAGE = "gdrive_quota_usage"
    private const val KEY_QUOTA_UPDATED_MS = "gdrive_quota_updated_ms"
    private const val KEY_LAST_ERROR = "cloud_last_error"
    private const val KEY_ACCOUNT_EPOCH = "cloud_account_epoch"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Default strictly OFF (explicit user opt-in required). */
    fun isAutoUploadEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTO_UPLOAD, false)
    fun setAutoUploadEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean(KEY_AUTO_UPLOAD, enabled).apply()

    fun isWifiOnly(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_WIFI_ONLY, true)
    fun setWifiOnly(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean(KEY_WIFI_ONLY, enabled).apply()

    /** 0 = unlimited. Otherwise cap upload speed in KiB/s (e.g., 512, 1024, 2048). */
    fun getBandwidthCapKbps(ctx: Context): Int = prefs(ctx).getInt(KEY_BANDWIDTH_CAP_KBPS, 0).coerceAtLeast(0)
    fun setBandwidthCapKbps(ctx: Context, kbps: Int) = prefs(ctx).edit().putInt(KEY_BANDWIDTH_CAP_KBPS, kbps.coerceAtLeast(0)).apply()

    /** Default strictly OFF per Phase 1 spec. */
    fun isDeleteLocalAfterVerifiedUpload(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_DELETE_LOCAL_AFTER_UPLOAD, false)
    fun setDeleteLocalAfterVerifiedUpload(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean(KEY_DELETE_LOCAL_AFTER_UPLOAD, enabled).apply()

    /** Default strictly OFF (explicit user opt-in required). */
    fun isAutoBackupEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(KEY_AUTO_BACKUP_ENABLED, false)
    fun setAutoBackupEnabled(ctx: Context, enabled: Boolean) = prefs(ctx).edit().putBoolean(KEY_AUTO_BACKUP_ENABLED, enabled).apply()

    fun getAutoBackupIntervalDays(ctx: Context): Int = prefs(ctx).getInt(KEY_AUTO_BACKUP_INTERVAL_DAYS, 1).coerceIn(1, 7)
    fun setAutoBackupIntervalDays(ctx: Context, days: Int) = prefs(ctx).edit().putInt(KEY_AUTO_BACKUP_INTERVAL_DAYS, days.coerceIn(1, 7)).apply()

    fun getLastBackupMs(ctx: Context): Long = prefs(ctx).getLong(KEY_LAST_BACKUP_MS, 0L)
    fun getLastBackupStatus(ctx: Context): String? = prefs(ctx).getString(KEY_LAST_BACKUP_STATUS, null)
    fun setLastBackup(ctx: Context, timestampMs: Long, status: String) {
        prefs(ctx).edit()
            .putLong(KEY_LAST_BACKUP_MS, timestampMs)
            .putString(KEY_LAST_BACKUP_STATUS, status)
            .apply()
    }

    fun getDvrFolderId(ctx: Context): String? = prefs(ctx).getString(KEY_DVR_FOLDER_ID, null)?.takeIf { it.isNotBlank() }
    fun setDvrFolderId(ctx: Context, id: String?) = prefs(ctx).edit().putString(KEY_DVR_FOLDER_ID, id).apply()

    fun getBackupFolderId(ctx: Context): String? = prefs(ctx).getString(KEY_BACKUP_FOLDER_ID, null)?.takeIf { it.isNotBlank() }
    fun setBackupFolderId(ctx: Context, id: String?) = prefs(ctx).edit().putString(KEY_BACKUP_FOLDER_ID, id).apply()

    fun saveQuota(ctx: Context, quota: CloudQuota) {
        prefs(ctx).edit()
            .putLong(KEY_QUOTA_LIMIT, quota.limitBytes)
            .putLong(KEY_QUOTA_USAGE, quota.usageBytes)
            .putLong(KEY_QUOTA_UPDATED_MS, System.currentTimeMillis())
            .apply()
    }

    fun getCachedQuota(ctx: Context): CloudQuota? {
        val p = prefs(ctx)
        val updated = p.getLong(KEY_QUOTA_UPDATED_MS, 0L)
        if (updated <= 0L) return null
        return CloudQuota(
            limitBytes = p.getLong(KEY_QUOTA_LIMIT, 0L),
            usageBytes = p.getLong(KEY_QUOTA_USAGE, 0L),
            usageInDriveBytes = p.getLong(KEY_QUOTA_USAGE, 0L)
        )
    }

    fun getLastError(ctx: Context): String? = prefs(ctx).getString(KEY_LAST_ERROR, null)?.takeIf { it.isNotBlank() }
    fun setLastError(ctx: Context, error: String?) = prefs(ctx).edit().putString(KEY_LAST_ERROR, error).apply()

    /** Monotonic account/sign-out generation epoch to abort stale in-flight writes after sign-out. */
    fun getAccountEpoch(ctx: Context): Long = prefs(ctx).getLong(KEY_ACCOUNT_EPOCH, 0L)

    fun incrementAccountEpoch(ctx: Context): Long {
        val next = getAccountEpoch(ctx) + 1L
        prefs(ctx).edit().putLong(KEY_ACCOUNT_EPOCH, next).commit()
        return next
    }

    fun clearAccountState(ctx: Context) {
        prefs(ctx).edit()
            .remove(KEY_DVR_FOLDER_ID)
            .remove(KEY_BACKUP_FOLDER_ID)
            .remove(KEY_QUOTA_LIMIT)
            .remove(KEY_QUOTA_USAGE)
            .remove(KEY_QUOTA_UPDATED_MS)
            .remove(KEY_LAST_BACKUP_MS)
            .remove(KEY_LAST_BACKUP_STATUS)
            .remove(KEY_LAST_ERROR)
            .apply()
    }
}
