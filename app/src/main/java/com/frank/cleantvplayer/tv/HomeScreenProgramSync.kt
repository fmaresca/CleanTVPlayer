package com.frank.cleantvplayer.tv

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.tvprovider.media.tv.PreviewProgram
import androidx.tvprovider.media.tv.TvContractCompat
import com.frank.cleantvplayer.data.Schedule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

object HomeScreenProgramSync {
    private const val TAG = "DaoTV_ProgramSync"

    suspend fun syncProgramsForChannel(
        context: Context,
        channelRowId: Long,
        streamId: Int,
        channelName: String,
        schedules: List<Schedule>
    ): Int = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return@withContext 0

        val now = System.currentTimeMillis()
        val windowEnd = now + (24L * 60L * 60L * 1000L) // now + 24h (HARD PAUSE b-i)
        val resolver = context.contentResolver

        try {
            // Delete expired programs from this channel (R6)
            resolver.delete(
                TvContractCompat.PreviewPrograms.CONTENT_URI,
                "${TvContractCompat.PreviewPrograms.COLUMN_CHANNEL_ID} = ? AND ${TvContractCompat.PreviewPrograms.COLUMN_END_TIME_UTC_MILLIS} < ?",
                arrayOf(channelRowId.toString(), now.toString())
            )

            // Parse and insert upcoming programs
            var count = 0
            for ((idx, schedule) in schedules.withIndex()) {
                val startUtcMs = parseTimestamp(schedule.timestart, schedule.timezone) ?: continue
                val endUtcMs = parseTimestamp(schedule.timeend, schedule.timezone)
                    ?: (startUtcMs + 3600000L) // fallback 1 hour

                // Check window: must not have ended in the past, and start within windowEnd
                if (endUtcMs < now || startUtcMs > windowEnd) {
                    continue
                }

                val title = schedule.name.ifBlank { "$channelName Live" }
                val desc = schedule.description ?: "Broadcast on $channelName"
                val deepLinkBuilder = Uri.parse("daotv://playback").buildUpon()
                    .appendQueryParameter("streamId", streamId.toString())
                    .appendQueryParameter("title", channelName)
                    .appendQueryParameter("isLive", "true")
                    .appendQueryParameter("mediaType", "LIVE")
                    .appendQueryParameter("programTitle", title)
                com.frank.cleantvplayer.util.DeepLinkSecurityHelper.signPlaybackUriBuilder(
                    context = context,
                    builder = deepLinkBuilder,
                    streamUrl = null,
                    mediaType = "LIVE",
                    title = channelName,
                    streamId = streamId,
                    isLive = true
                )
                val deepLinkUri = deepLinkBuilder.build()

                val programBuilder = PreviewProgram.Builder()
                    .setChannelId(channelRowId)
                    .setTitle(title)
                    .setDescription(desc)
                    .setStartTimeUtcMillis(startUtcMs)
                    .setEndTimeUtcMillis(endUtcMs)
                    .setDurationMillis((endUtcMs - startUtcMs).coerceAtLeast(60000L).toInt())
                    .setIntentUri(deepLinkUri)
                    .setWeight(idx)

                resolver.insert(TvContractCompat.PreviewPrograms.CONTENT_URI, programBuilder.build().toContentValues())
                count++
            }

            count
        } catch (e: Exception) {
            Log.e(TAG, "Error syncing programs for channel $channelRowId: ${e.message}", e)
            0
        }
    }

    internal fun parseTimestamp(raw: String?, tzString: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()

        // 1. Check if raw is already an epoch timestamp (seconds or milliseconds)
        val numeric = trimmed.toLongOrNull()
        if (numeric != null) {
            return if (numeric < 10000000000L) {
                numeric * 1000L // convert seconds to ms
            } else {
                numeric
            }
        }

        // 2. Try date-time format strings
        val patterns = arrayOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyyMMddHHmmss"
        )

        val targetTz = if (!tzString.isNullOrBlank()) {
            try { TimeZone.getTimeZone(tzString) } catch (_: Exception) { TimeZone.getDefault() }
        } else {
            TimeZone.getTimeZone("Asia/Bangkok")
        }

        for (pattern in patterns) {
            try {
                val sdf = SimpleDateFormat(pattern, Locale.US).apply {
                    timeZone = targetTz
                }
                val date = sdf.parse(trimmed)
                if (date != null) {
                    return date.time
                }
            } catch (_: Exception) {
            }
        }

        return null
    }
}
