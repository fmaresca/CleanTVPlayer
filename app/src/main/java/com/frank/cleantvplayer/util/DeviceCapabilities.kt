package com.frank.cleantvplayer.util

import com.frank.cleantvplayer.BuildConfig
import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Paint
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaDrm
import android.os.Build
import android.os.StatFs
import android.speech.SpeechRecognizer
import android.view.WindowManager
import java.io.File
import java.util.UUID

enum class DeviceTier(val prefKey: String, val label: String) {
    T0("t0", "T0 Constrained (1 GB / 720p)"),
    T1("t1", "T1 Low (1.5 GB / 4K)"),
    T2("t2", "T2 Standard (≥2 GB TV)"),
    T3("t3", "T3 Phone / Tablet");

    companion object {
        fun fromPrefKey(key: String?): DeviceTier? =
            entries.firstOrNull { it.prefKey.equals(key, ignoreCase = true) }
    }
}

data class DeviceCapabilitiesSnapshot(
    val tier: DeviceTier,
    val autoDetectedTier: DeviceTier,
    val isTv: Boolean,
    val isFireTv: Boolean,
    val isLowRam: Boolean,
    val memoryClassMb: Int,
    val totalRamMb: Long = 0L,
    val sdkInt: Int,
    val uiWidthPx: Int,
    val uiHeightPx: Int,
    val hasSpeechRecognizer: Boolean,
    val hasPip: Boolean,
    val supportsHevc: Boolean,
    val supportsVp9: Boolean,
    val supportsAv1: Boolean,
    val supportsTunneledPlayback: Boolean,
    val supportedHdrTypes: List<Int>,
    val widevineSecurityLevel: String,
    val hasThaiGlyphs: Boolean
) {
    val glideMemoryBytes: Long
        get() = when (tier) {
            DeviceTier.T0 -> 16L * 1024L * 1024L // 16 MiB (1 GB lowRam)
            DeviceTier.T1 -> 24L * 1024L * 1024L // 24 MiB (1.5 GB lowRam)
            DeviceTier.T2 -> 32L * 1024L * 1024L // 32 MiB (>= 2 GB TV, e.g. ONN 4K Pro)
            DeviceTier.T3 -> 48L * 1024L * 1024L // 48 MiB (Phone / high-spec)
        }

    val glideDiskBytes: Long
        get() = when (tier) {
            DeviceTier.T0 -> 32L * 1024L * 1024L // 32 MiB
            DeviceTier.T1 -> 48L * 1024L * 1024L // 48 MiB
            DeviceTier.T2 -> 64L * 1024L * 1024L // 64 MiB
            DeviceTier.T3 -> 100L * 1024L * 1024L // 100 MiB
        }

    val cacheBudgetBytes: Long
        get() = when (tier) {
            DeviceTier.T0 -> 150L * 1024L * 1024L
            DeviceTier.T1 -> 250L * 1024L * 1024L
            DeviceTier.T2, DeviceTier.T3 -> 512L * 1024L * 1024L
        }

    val allowsMultiview: Boolean
        get() = tier != DeviceTier.T0

    val defaultAbrCapKey: String
        get() = when (tier) {
            DeviceTier.T0 -> "720p"
            DeviceTier.T1 -> "1080p"
            DeviceTier.T2, DeviceTier.T3 -> "auto"
        }

    val epgPreviewMaxHeightPx: Int
        get() = when (tier) {
            DeviceTier.T0 -> 0 // poster-only
            DeviceTier.T1 -> 480
            DeviceTier.T2, DeviceTier.T3 -> Int.MAX_VALUE
        }

    val isOverridden: Boolean
        get() = tier != autoDetectedTier

    /**
     * Copyable diagnostics summary — ZERO API keys, tokens, URLs, or stream titles.
     */
    fun formatDiagnosticsSummary(lastErrorClass: String = "none"): String {
        val overrideBadge = if (isOverridden) " [OVERRIDE]" else ""
        return buildString {
            append("DaoTV ${BuildConfig.VERSION_NAME} (vc${BuildConfig.VERSION_CODE})")
            append(" | tier=${tier.name}$overrideBadge (detected=${autoDetectedTier.name})")
            append(" | model=${Build.MANUFACTURER} ${Build.MODEL}")
            append(" | sdk=$sdkInt")
            append(" | fireTv=$isFireTv")
            append(" | ram=${memoryClassMb}MB total=${totalRamMb}MB lowRam=$isLowRam")
            append(" | ui=${uiWidthPx}x${uiHeightPx}")
            append(" | thaiGlyph=$hasThaiGlyphs")
            append(" | wv=$widevineSecurityLevel")
            append(" | codecs=avc,")
            if (supportsHevc) append("hevc,")
            if (supportsVp9) append("vp9,")
            if (supportsAv1) append("av1,")
            if (supportsTunneledPlayback) append("tunnel")
            append(" | speech=$hasSpeechRecognizer pip=$hasPip")
            append(" | lastErr=$lastErrorClass")
        }
    }
}

object DeviceCapabilities {
    private val WIDEVINE_UUID = UUID(-0x121074568629b532L, -0x5c37d8232ae2de13L)

    @Volatile
    private var cached: DeviceCapabilitiesSnapshot? = null

    @Volatile
    var lastErrorClass: String = "none"

    /**
     * Pure-Kotlin tier classification (directly JVM unit-testable).
     * Manual override (t0/t1/t2/t3) always wins; "auto" uses probed hardware signals.
     */
    fun classifyTier(
        isTv: Boolean,
        isLowRam: Boolean,
        memoryClassMb: Int,
        uiWidthPx: Int,
        manualOverrideKey: String? = null,
        totalRamMb: Long = 0L
    ): DeviceTier {
        DeviceTier.fromPrefKey(manualOverrideKey)?.let { return it }
        if (!isTv) return DeviceTier.T3
        // Evaluate totalRamMb <= 1200 MB for ALL TV devices (even if ro.config.low_ram is omitted).
        if (totalRamMb in 1..1200L) {
            return DeviceTier.T0
        }
        if (isLowRam && (uiWidthPx in 1..1366 || memoryClassMb <= 128)) {
            return DeviceTier.T0
        }
        if (isLowRam) {
            return DeviceTier.T1
        }
        if (memoryClassMb >= 192) {
            return DeviceTier.T2
        }
        return DeviceTier.T2
    }

    /**
     * Returns true if directory has at least [requiredBytes] free space.
     */
    fun hasFreeSpace(dir: File, requiredBytes: Long): Boolean {
        return runCatching {
            val stats = StatFs(dir.absolutePath)
            stats.availableBytes >= requiredBytes
        }.getOrDefault(true)
    }

    /**
     * Returns a distinct, named user-facing error classification for common Fire TV
     * codec, HDR, audio, TLS, cleartext, and DRM failures.
     */
    fun classifyNamedPlaybackError(errorCode: Int, message: String?): String? {
        val m = message.orEmpty().lowercase()
        return when {
            "cleartext" in m || "not permitted" in m -> "Cleartext HTTP"
            "ssl" in m || "tls" in m || "cert" in m || "trust anchor" in m || "handshake" in m -> "TLS"
            "dolby vision" in m || "dvhe" in m || "dvh1" in m -> "Dolby Vision"
            "hdr" in m -> "HDR"
            "av1" in m || "av01" in m -> "AV1"
            "vp9" in m || "vp09" in m -> "VP9"
            "hevc" in m || "h265" in m || "h.265" in m || "10-bit" in m || "main10" in m -> "HEVC 10-bit"
            "dts" in m || "truehd" in m -> "DTS"
            "drm" in m || "widevine" in m || "license" in m -> "DRM"
            errorCode in 6000..6999 -> "DRM"
            else -> null
        }
    }

    fun get(context: Context): DeviceCapabilitiesSnapshot {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val snap = probe(context.applicationContext)
            cached = snap
            return snap
        }
    }

    fun invalidate() {
        cached = null
    }

    private fun probe(context: Context): DeviceCapabilitiesSnapshot {
        val isTv = runCatching { DeviceModeManager.isTv(context) }.getOrDefault(true)
        val fallbackTier = if (isTv) DeviceTier.T2 else DeviceTier.T3
        return runCatching {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val isLowRam = runCatching { am?.isLowRamDevice ?: false }.getOrDefault(false)
            val memoryClassMb = runCatching { am?.memoryClass ?: 256 }.getOrDefault(256)
            val totalRamMb = runCatching {
                val mi = ActivityManager.MemoryInfo()
                am?.getMemoryInfo(mi)
                mi.totalMem / (1024L * 1024L)
            }.getOrDefault(0L)
            val pm = context.packageManager
            val isFireTv = runCatching { pm.hasSystemFeature("amazon.hardware.fire_tv") }.getOrDefault(false)
            val hasPip = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                runCatching { pm.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }.getOrDefault(false)
            val hasSpeech = runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)

            val (uiW, uiH) = runCatching {
                val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wm != null) {
                    val b = wm.currentWindowMetrics.bounds
                    b.width() to b.height()
                } else {
                    val dm = context.resources.displayMetrics
                    dm.widthPixels to dm.heightPixels
                }
            }.getOrDefault(1920 to 1080)

            val manualOverride = runCatching {
                FallbackPreferences.getDeviceTierOverride(context)
            }.getOrDefault("auto")
            val autoTier = classifyTier(isTv, isLowRam, memoryClassMb, uiW, "auto", totalRamMb)
            val effectiveTier = classifyTier(isTv, isLowRam, memoryClassMb, uiW, manualOverride, totalRamMb)

            var hevc = false
            var vp9 = false
            var av1 = false
            var tunnel = false
            runCatching {
                val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                for (info in list) {
                    if (info.isEncoder) continue
                    for (t in info.supportedTypes) {
                        val lower = t.lowercase()
                        if (lower == "video/hevc") hevc = true
                        if (lower == "video/x-vnd.on2.vp9") vp9 = true
                        if (lower == "video/av01") av1 = true
                        if (!tunnel && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            runCatching {
                                val caps = info.getCapabilitiesForType(t)
                                if (caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_TunneledPlayback)) {
                                    tunnel = true
                                }
                            }
                        }
                    }
                }
            }

            val hdrTypes = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                    @Suppress("DEPRECATION")
                    wm?.defaultDisplay?.hdrCapabilities?.supportedHdrTypes?.toList() ?: emptyList()
                } else {
                    emptyList()
                }
            }.getOrDefault(emptyList())

            val widevineLevel = runCatching {
                if (!MediaDrm.isCryptoSchemeSupported(WIDEVINE_UUID)) {
                    "none"
                } else {
                    val drm = MediaDrm(WIDEVINE_UUID)
                    try {
                        drm.getPropertyString("securityLevel").ifBlank { "unknown" }
                    } finally {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            drm.close()
                        } else {
                            @Suppress("DEPRECATION")
                            drm.release()
                        }
                    }
                }
            }.getOrDefault("unknown")

            val hasThai = runCatching {
                val paint = Paint()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    paint.hasGlyph("\u0E01\u0E49")
                } else {
                    true
                }
            }.getOrDefault(true)

            DeviceCapabilitiesSnapshot(
                tier = effectiveTier,
                autoDetectedTier = autoTier,
                isTv = isTv,
                isFireTv = isFireTv,
                isLowRam = isLowRam,
                memoryClassMb = memoryClassMb,
                totalRamMb = totalRamMb,
                sdkInt = Build.VERSION.SDK_INT,
                uiWidthPx = uiW,
                uiHeightPx = uiH,
                hasSpeechRecognizer = hasSpeech,
                hasPip = hasPip,
                supportsHevc = hevc,
                supportsVp9 = vp9,
                supportsAv1 = av1,
                supportsTunneledPlayback = tunnel,
                supportedHdrTypes = hdrTypes,
                widevineSecurityLevel = widevineLevel,
                hasThaiGlyphs = hasThai
            )
        }.getOrElse {
            DeviceCapabilitiesSnapshot(
                tier = fallbackTier,
                autoDetectedTier = fallbackTier,
                isTv = isTv,
                isFireTv = false,
                isLowRam = false,
                memoryClassMb = 256,
                sdkInt = Build.VERSION.SDK_INT,
                uiWidthPx = 1920,
                uiHeightPx = 1080,
                hasSpeechRecognizer = false,
                hasPip = false,
                supportsHevc = true,
                supportsVp9 = true,
                supportsAv1 = false,
                supportsTunneledPlayback = false,
                supportedHdrTypes = emptyList(),
                widevineSecurityLevel = "unknown",
                hasThaiGlyphs = true
            )
        }
    }
}
