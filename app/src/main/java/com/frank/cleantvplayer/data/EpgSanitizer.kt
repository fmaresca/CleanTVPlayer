package com.frank.cleantvplayer.data

import android.util.Log
import com.frank.cleantvplayer.BuildConfig

/**
 * Sanitizes provider EPG channel labels and program lists so channel identity,
 * logo, EPG programs, and live stream always agree, and missing/dummy guide data
 * falls back honestly to "No guide information".
 */
object EpgSanitizer {

    const val NO_GUIDE_TEXT = "No guide information"
    private const val TAG = "EpgSanitizer"

    /**
     * Explicit documented display-name clarifications keyed by stable channel ID / channelId,
     * preserving Channel.id and Channel.streamId untouched so favorites and DVR rules never orphan.
     */
    fun displayChannelName(channel: Channel): String {
        val rawName = channel.name.trim()
        val cid = channel.channelId?.trim().orEmpty()
        if ((channel.streamId == 800 || rawName.equals("The CW New York", ignoreCase = true)) &&
            cid.contains("WPIX", ignoreCase = true)
        ) {
            return "The CW New York (PIX11)"
        }
        return channel.name
    }

    /**
     * Detects upstream provider channel_id collisions where an unrelated station's EPG
     * (e.g., Pittsburgh WPNT or Minneapolis KSTC) was attached to another channel.
     */
    fun hasMismatchedEpgSource(channel: Channel): Boolean {
        val cid = channel.channelId?.trim()?.uppercase().orEmpty()
        if (cid.isEmpty()) return false
        val nameUpper = channel.name.trim().uppercase()

        val mismatch = when {
            cid == "22 THE POINT PITTSBURGH PA WPNT" ->
                !nameUpper.contains("PITTSBURGH") && !nameUpper.contains("WPNT") && !nameUpper.contains("22 THE POINT")
            cid == "45TV MINNEAPOLIS MN KSTC" ->
                !nameUpper.contains("MINNEAPOLIS") && !nameUpper.contains("KSTC") && !nameUpper.contains("45TV")
            cid == "CW WICHITA KS KSCW" && nameUpper.startsWith("CBS ") ->
                true
            else -> false
        }

        if (mismatch && BuildConfig.DEBUG) {
            runCatching {
                Log.w(TAG, "EPG mismatch suppressed: id=${channel.streamId} name='${channel.name}' channel_id='${channel.channelId}'")
            }
        }
        return mismatch
    }

    /**
     * Returns only honest, non-dummy EPG programs for [channel].
     * Suppresses mismatched EPG sources and ALL placeholder slots whose title
     * repeats the channel name or display channel name (regardless of slot count).
     */
    fun effectivePrograms(channel: Channel): List<EpgProgram> {
        if (hasMismatchedEpgSource(channel)) return emptyList()
        val rawName = channel.name.trim()
        val displayName = displayChannelName(channel).trim()
        return channel.allRawPrograms().filter { prog ->
            val t = prog.title.trim()
            t.isNotEmpty() &&
                !t.equals(rawName, ignoreCase = true) &&
                !t.equals(displayName, ignoreCase = true) &&
                !(prog.startEpochMs > 0L && prog.endEpochMs > 0L && prog.endEpochMs <= prog.startEpochMs)
        }.sortedBy { it.startEpochMs }
    }

    fun currentProgram(channel: Channel, nowMs: Long = System.currentTimeMillis()): EpgProgram? {
        val progs = effectivePrograms(channel)
        if (progs.isEmpty()) return null
        return progs.firstOrNull { it.startEpochMs in 1L..nowMs && nowMs < it.endEpochMs }
    }

    fun nextProgram(channel: Channel, nowMs: Long = System.currentTimeMillis()): EpgProgram? {
        val progs = effectivePrograms(channel)
        if (progs.isEmpty()) return null
        val cur = progs.firstOrNull { it.startEpochMs in 1L..nowMs && nowMs < it.endEpochMs }
        val afterMs = cur?.endEpochMs ?: nowMs
        return progs.firstOrNull { it.startEpochMs >= afterMs }
    }

    fun sanitizeChannels(channels: List<Channel>): List<Channel> {
        return channels.map { ch ->
            val cleanProgs = effectivePrograms(ch)
            val rawCount = ch.allRawPrograms().size
            if (cleanProgs.size == rawCount && ch.schedules.isEmpty()) ch else ch.copy(programs = cleanProgs, schedules = emptyList())
        }
    }
}
