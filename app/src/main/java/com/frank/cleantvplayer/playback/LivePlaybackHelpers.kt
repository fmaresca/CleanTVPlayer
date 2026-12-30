package com.frank.cleantvplayer.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionParameters
import java.util.UUID

/**
 * Step 1 (v1.52.0-vc117): Zero-bloat pure-Kotlin helpers for Live TV recall, ABR caps,
 * provider-authorized backup-feed circuit-breaker failover, error taxonomy, CMCD (default OFF),
 * and counts-only HUD diagnostics. Zero buffering/LoadControl changes.
 */

data class LiveChannelEntry(
    val streamUrl: String,
    val title: String,
    val streamId: Int,
    val logoUrl: String? = null,
    val userAgent: String? = null,
    val httpReferrer: String? = null,
    val isImported: Boolean = false
)

/** 2-channel ring buffer for instant Previous-Channel toggle in Live TV (with repeat debounce). */
class LiveChannelRingBuffer {
    private var current: LiveChannelEntry? = null
    private var previous: LiveChannelEntry? = null
    private var lastFlipMs: Long = 0L

    fun record(entry: LiveChannelEntry) {
        val cur = current
        if (cur != null && cur.streamId == entry.streamId && cur.streamUrl == entry.streamUrl) return
        if (cur != null) previous = cur
        current = entry
    }

    fun seedIfEmpty(entry: LiveChannelEntry) {
        if (current == null) {
            current = entry
            previous = null
        }
    }

    /**
     * Atomically records a channel tune from [oldEntry] to [newEntry] so
     * A -> B -> C always recalls B (never A) and preserves headers.
     */
    fun transition(oldEntry: LiveChannelEntry?, newEntry: LiveChannelEntry) {
        if (oldEntry != null && !(oldEntry.streamId == newEntry.streamId && oldEntry.streamUrl == newEntry.streamUrl)) {
            previous = oldEntry
        } else if (current != null && !(current!!.streamId == newEntry.streamId && current!!.streamUrl == newEntry.streamUrl)) {
            previous = current
        }
        current = newEntry
    }

    fun peekPrevious(): LiveChannelEntry? = previous

    fun flip(): LiveChannelEntry? {
        val prev = previous ?: return null
        val cur = current
        current = prev
        previous = cur
        return prev
    }

    fun flipDebounced(nowMs: Long, minIntervalMs: Long = 250L): LiveChannelEntry? {
        if (nowMs - lastFlipMs < minIntervalMs) return null
        val flipped = flip() ?: return null
        lastFlipMs = nowMs
        return flipped
    }

    fun clear() {
        current = null
        previous = null
        lastFlipMs = 0L
    }
}

/**
 * Pure-Kotlin helper that builds the active Live TV zap list preserving order,
 * excluding hidden channels, and deduplicating across ALL three pairs:
 * provider-vs-provider, imported-vs-imported, and provider-vs-imported.
 */
object LiveZapListBuilder {
    fun build(
        items: List<LiveChannelEntry>,
        hiddenKeys: Set<String> = emptySet(),
        dedupe: Boolean = true
    ): List<LiveChannelEntry> {
        val seenIds = HashSet<Int>()
        val seenUrls = HashSet<String>()
        val result = ArrayList<LiveChannelEntry>(items.size)
        for (item in items) {
            val normUrl = item.streamUrl.trim().lowercase()
            val idKey = if (item.streamId > 0) "id:${item.streamId}" else null
            val urlKey = if (normUrl.isNotEmpty()) "url:$normUrl" else null
            if ((idKey != null && idKey in hiddenKeys) ||
                (item.streamId > 0 && item.streamId.toString() in hiddenKeys) ||
                (urlKey != null && urlKey in hiddenKeys)
            ) {
                continue
            }
            if (dedupe) {
                val dupId = item.streamId > 0 && item.streamId in seenIds
                val dupUrl = normUrl.isNotEmpty() && normUrl in seenUrls
                if (dupId || dupUrl) continue
                if (item.streamId > 0) seenIds.add(item.streamId)
                if (normUrl.isNotEmpty()) seenUrls.add(normUrl)
            }
            result.add(item)
        }
        return result
    }
}

/** ABR quality cap applied strictly via TrackSelectionParameters (no custom TrackSelector). */
enum class AbrQualityCap(
    val prefKey: String,
    val label: String,
    val maxWidth: Int,
    val maxHeight: Int,
    val maxBitrateBps: Int
) {
    AUTO("auto", "Auto", Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE),
    DATA_SAVER("data_saver", "Data Saver (480p)", 854, 480, 1_500_000),
    HD_720P("720p", "720p HD", 1280, 720, 4_000_000),
    FHD_1080P("1080p", "1080p FHD", 1920, 1080, 8_000_000),
    UHD_4K("4k", "4K UHD", 3840, 2160, 25_000_000);

    fun applyTo(
        params: TrackSelectionParameters,
        isSecondary: Boolean = false,
        tier: com.frank.cleantvplayer.util.DeviceTier = com.frank.cleantvplayer.util.DeviceTier.T2
    ): TrackSelectionParameters {
        val b = params.buildUpon()
        if (isSecondary) {
            val (w, h, br) = resolveSecondaryLimits(tier)
            b.setMaxVideoSize(w, h)
            b.setMaxVideoBitrate(br)
        } else if (this == AUTO) {
            b.clearVideoSizeConstraints()
            b.setMaxVideoBitrate(Int.MAX_VALUE)
        } else {
            b.setMaxVideoSize(maxWidth, maxHeight)
            b.setMaxVideoBitrate(maxBitrateBps)
        }
        return b.build()
    }

    /**
     * Clamps this preset against the Multiview secondary-pane tier ceiling using minOf:
     * - T0 / T1 -> 960x540 / 1,800,000 bps
     * - T2 / T3 -> 1280x720 / 3,000,000 bps
     * Lower manual presets (e.g. DATA_SAVER 854x480 / 1.5 Mbps) are preserved intact.
     */
    fun resolveSecondaryLimits(tier: com.frank.cleantvplayer.util.DeviceTier): Triple<Int, Int, Int> {
        val (ceilW, ceilH, ceilBr) = secondaryCeilingFor(tier)
        return Triple(
            minOf(maxWidth, ceilW),
            minOf(maxHeight, ceilH),
            minOf(maxBitrateBps, ceilBr)
        )
    }

    companion object {
        fun secondaryCeilingFor(tier: com.frank.cleantvplayer.util.DeviceTier): Triple<Int, Int, Int> =
            when (tier) {
                com.frank.cleantvplayer.util.DeviceTier.T0,
                com.frank.cleantvplayer.util.DeviceTier.T1 -> Triple(960, 540, 1_800_000)
                com.frank.cleantvplayer.util.DeviceTier.T2,
                com.frank.cleantvplayer.util.DeviceTier.T3 -> Triple(1280, 720, 3_000_000)
            }

        fun fromPrefKey(key: String?): AbrQualityCap =
            entries.firstOrNull { it.prefKey.equals(key, ignoreCase = true) } ?: AUTO
    }

    /**
     * Returns provider links ordered UHD -> HD -> SD -> url respecting the active ABR cap.
     * When capped below 4K (e.g. Data Saver 480p / 720p / 1080p), lower tiers are prioritized
     * so we avoid wasting bandwidth on UHD when the user explicitly capped resolution.
     */
    fun orderedLinks(
        uhdLink: String?,
        hdLink: String?,
        sdLink: String?,
        fallbackUrl: String?
    ): List<String> {
        val raw = when (this) {
            DATA_SAVER -> listOf(sdLink, hdLink, fallbackUrl, uhdLink)
            HD_720P, FHD_1080P -> listOf(hdLink, sdLink, fallbackUrl, uhdLink)
            AUTO, UHD_4K -> listOf(uhdLink, hdLink, sdLink, fallbackUrl)
        }
        return raw.mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }.distinct()
    }
}

/**
 * Bounded circuit-breaker failover over provider-authorized alternate URLs only.
 * Never synthesizes hosts or strips auth tokens.
 */
class BackupFeedFailover(
    private val cooldownMs: Long = 60_000L,
    private val maxFailuresPerUrl: Int = 2
) {
    private data class UrlState(var failures: Int = 0, var trippedUntilMs: Long = 0L)

    private val states = HashMap<String, UrlState>()
    var totalFailovers: Int = 0
        private set

    fun selectNextUrl(
        candidates: List<String>,
        currentUrl: String,
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        if (candidates.size < 2) return null
        val distinct = candidates.filter { it.isNotBlank() }.distinct()
        if (distinct.size < 2) return null

        val curState = states.getOrPut(currentUrl) { UrlState() }
        curState.failures++
        if (curState.failures >= maxFailuresPerUrl) {
            curState.trippedUntilMs = nowMs + cooldownMs
        }

        val startIdx = distinct.indexOf(currentUrl).let { if (it < 0) 0 else it }
        for (offset in 1 until distinct.size) {
            val next = distinct[(startIdx + offset) % distinct.size]
            val s = states[next]
            if (s == null || nowMs >= s.trippedUntilMs) {
                totalFailovers++
                return next
            }
        }
        return null
    }

    fun diagnosticsSummary(): String =
        "failovers=$totalFailovers trackedFeeds=${states.size}"
}

/** Playback error taxonomy with bounded transient-network re-prepare budget (max 1). */
object PlaybackErrorClassifier {
    enum class Category(val label: String) {
        NETWORK("Network error"),
        DECODER("Decoder error"),
        DRM("DRM / license error"),
        MANIFEST("Stream manifest error"),
        OTHER("Playback error")
    }

    fun classify(errorCode: Int): Category = when (errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
        PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> Category.NETWORK

        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> Category.DECODER

        PlaybackException.ERROR_CODE_DRM_UNSPECIFIED,
        PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
        PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
        PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
        PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
        PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
        PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
        PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED,
        PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED -> Category.DRM

        PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
        PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
        PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> Category.MANIFEST

        else -> Category.OTHER
    }

    fun shouldRetryOnce(category: Category, retriesUsed: Int): Boolean =
        category == Category.NETWORK && retriesUsed < 1

    fun userMessage(category: Category, errorCode: Int): String = when (category) {
        Category.NETWORK -> "Connection interrupted (code $errorCode). Tap Retry or Next Channel."
        Category.DECODER -> "Device decoder could not play this format (code $errorCode). Try Next Channel."
        Category.DRM -> "Protected stream license unavailable (code $errorCode)."
        Category.MANIFEST -> "Stream playlist could not be read (code $errorCode). Try Next Channel."
        Category.OTHER -> "Playback stopped (code $errorCode). Tap Retry or Next Channel."
    }
}

/**
 * Opt-in CMCD (CTA-5004) header helper (default OFF).
 * Allow-listed keys only, random session ID, never emits URL-derived content ID.
 */
object CmcdHeaderHelper {
    val ALLOWED_OBJECT_KEYS = setOf("br", "bl", "d", "dl", "mtp", "ot", "sf", "sid", "st", "su")

    fun newSessionId(): String = UUID.randomUUID().toString()

    fun buildHeaders(
        enabled: Boolean,
        sessionId: String,
        bufferLengthMs: Long? = null,
        bitrateKbps: Int? = null,
        streamingFormat: String? = null,
        isLive: Boolean = true
    ): Map<String, String> {
        if (!enabled) return emptyMap()
        val sessionParts = mutableListOf("sid=\"${sessionId.take(64)}\"")
        streamingFormat?.takeIf { it in setOf("h", "d", "s", "o") }?.let { sessionParts.add("sf=$it") }
        sessionParts.add("st=${if (isLive) "l" else "v"}")

        val reqParts = mutableListOf<String>()
        bufferLengthMs?.takeIf { it >= 0L }?.let { reqParts.add("bl=${(it / 100L) * 100L}") }

        val objParts = mutableListOf<String>()
        bitrateKbps?.takeIf { it > 0 }?.let { objParts.add("br=$it") }

        val out = LinkedHashMap<String, String>()
        out["CMCD-Session"] = sessionParts.joinToString(",")
        if (reqParts.isNotEmpty()) out["CMCD-Request"] = reqParts.joinToString(",")
        if (objParts.isNotEmpty()) out["CMCD-Object"] = objParts.joinToString(",")
        return out
    }
}

/** Counts- and values-only technical HUD formatter (never includes URLs or tokens). */
object HudDiagnosticsFormatter {
    fun formatBadge(
        liveOffsetMs: Long?,
        decoderName: String?,
        width: Int,
        height: Int,
        bitrateBps: Int,
        audioCodec: String?,
        rebufferCount: Int,
        abrCapLabel: String
    ): String {
        val parts = mutableListOf<String>()
        if (width > 0 && height > 0) parts.add("${width}x${height}")
        if (bitrateBps > 0) parts.add("${bitrateBps / 1000} kbps")
        audioCodec?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        decoderName?.takeIf { it.isNotBlank() }?.let { parts.add("dec=${it.substringAfterLast('.')}") }
        liveOffsetMs?.takeIf { it >= 0L }?.let { parts.add("edge=${it / 1000}s") }
        parts.add("rebuf=$rebufferCount")
        parts.add("cap=$abrCapLabel")
        return parts.joinToString(" • ")
    }
}
