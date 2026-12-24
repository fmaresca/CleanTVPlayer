package com.frank.cleantvplayer.data

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Step 3 (vc106/vc107): Single unified station guide info resolver over cached merged EPG groups.
 * Eliminates bypass getEpgV3(today) fetches in Player Info and Favorites panels.
 * Uses ThreadLocal<SimpleDateFormat>, sorts upcoming programmes, and surfaces description.
 */
object StationInfoResolver {

    private val timeFormatThreadLocal = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    }

    data class StationInfo(
        val channel: Channel,
        val nowProgram: EpgProgram?,
        val nextProgram: EpgProgram?,
        val nextNextProgram: EpgProgram?,
        val description: String,
        val source: String,
        val ageMinutes: Long
    ) {
        fun formatBannerLines(channelTitle: String, starPrefix: String = "", includeDescription: Boolean = true): String {
            val now = nowProgram
            val next = nextProgram
            val descSuffix = if (includeDescription && description.isNotBlank()) {
                "\n${description.trim().take(140)}"
            } else ""
            return when {
                now != null && next != null -> {
                    val range = if (now.startEpochMs > 0L && now.endEpochMs > now.startEpochMs) {
                        " (${formatTime(now.startEpochMs)}–${formatTime(now.endEpochMs)})"
                    } else ""
                    "$starPrefix$channelTitle\nNow: ${now.title}$range\nNext: ${next.title} (${formatTime(next.startEpochMs)})$descSuffix"
                }
                now != null -> {
                    val range = if (now.startEpochMs > 0L && now.endEpochMs > now.startEpochMs) {
                        " (${formatTime(now.startEpochMs)}–${formatTime(now.endEpochMs)})"
                    } else ""
                    "$starPrefix$channelTitle\nNow: ${now.title}$range$descSuffix"
                }
                next != null -> "$starPrefix$channelTitle\nNext: ${next.title} (${formatTime(next.startEpochMs)})$descSuffix"
                else -> "$starPrefix$channelTitle\nGuide unavailable"
            }
        }

        private fun formatTime(epochMs: Long): String {
            if (epochMs <= 0L) return ""
            return timeFormatThreadLocal.get()?.format(Date(epochMs)).orEmpty()
        }
    }

    private val hitCount = AtomicLong(0L)
    private val missCount = AtomicLong(0L)

    fun diagnosticsSummary(): String = "resolverHits=${hitCount.get()} resolverMisses=${missCount.get()}"

    fun resolve(
        channel: Channel,
        cachedPool: List<Channel> = EpgCategoryHelper.getCachedFlatChannels(),
        nowMs: Long = System.currentTimeMillis()
    ): StationInfo {
        val enriched = EpgCategoryHelper.enrichChannelsWithCachedEpg(listOf(channel), cachedPool).first()
        val effective = EpgSanitizer.effectivePrograms(enriched)
        val nowProg = effective.firstOrNull { it.startEpochMs in 1L..nowMs && nowMs < it.endEpochMs }
        val afterMs = nowProg?.endEpochMs ?: nowMs
        val upcoming = effective
            .filter { it.startEpochMs >= afterMs && it !== nowProg }
            .sortedBy { it.startEpochMs }
        val nextProg = upcoming.getOrNull(0)
        val nextNextProg = upcoming.getOrNull(1)
        val desc = nowProg?.description?.takeIf { it.isNotBlank() }
            ?: nextProg?.description?.takeIf { it.isNotBlank() }
            ?: ""

        if (nowProg != null || nextProg != null) {
            hitCount.incrementAndGet()
        } else {
            missCount.incrementAndGet()
        }

        val loadMs = EpgCategoryHelper.lastEpgLoadMs
        val ageMin = if (loadMs > 0L) ((nowMs - loadMs).coerceAtLeast(0L) / 60_000L) else -1L
        return StationInfo(
            channel = enriched,
            nowProgram = nowProg,
            nextProgram = nextProg,
            nextNextProgram = nextNextProg,
            description = desc,
            source = EpgCategoryHelper.lastLoadSource,
            ageMinutes = ageMin
        )
    }
}
