package com.frank.cleantvplayer.dvr

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.widget.Toast
import com.frank.cleantvplayer.data.AuthRepository
import com.frank.cleantvplayer.data.Channel
import com.frank.cleantvplayer.data.DvrRecording
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.ImportedChannel
import com.frank.cleantvplayer.data.MediaItem
import com.frank.cleantvplayer.ui.PlaybackActivity
import java.io.File
import java.util.Locale

object DvrUiDialogs {

    fun formatBytes(bytes: Long): String = when {
        bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes.toDouble() / (1024.0 * 1024.0 * 1024.0))
        bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes.toDouble() / (1024.0 * 1024.0))
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }

    fun confirmDeleteRecording(
        activity: Activity,
        recording: DvrRecording,
        onDeleted: () -> Unit
    ) {
        val file = File(recording.filePath)
        val sizeStr = if (file.exists()) formatBytes(file.length()) else "0 B"
        val typeLabel = when {
            recording.source == "DOWNLOADED" -> "Downloaded"
            recording.isLive || recording.mediaType.equals("LIVE", ignoreCase = true) -> "Live TV"
            recording.mediaType.equals("SERIES", ignoreCase = true) -> "Show"
            else -> "Movie"
        }
        val activeMatch = DvrServiceState.findMatchingActive(recording.title, -1)
        val confirmLabel = if (activeMatch != null) "Stop & Delete" else "Delete Recording"

        AlertDialog.Builder(activity)
            .setTitle("Remove DVR Recording?")
            .setMessage("${recording.title}\nType: $typeLabel • Size: $sizeStr")
            .setPositiveButton(confirmLabel) { _, _ ->
                if (activeMatch != null) {
                    DvrScheduler.stopActiveRecording(activity, activeMatch.recordingKey, keepPartial = false)
                }
                val deleted = DvrManager.deleteRecording(recording, activity)
                Toast.makeText(
                    activity,
                    if (deleted) "Deleted ${recording.title}" else "Could not remove recording",
                    Toast.LENGTH_SHORT
                ).show()
                onDeleted()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    fun showMediaDvrContextDialog(
        activity: Activity,
        title: String,
        streamUrl: String?,
        streamId: Int,
        isLive: Boolean,
        mediaType: String,
        channelName: String? = null,
        channelId: String? = null,
        extraOptions: List<Pair<String, () -> Unit>> = emptyList(),
        onDvrChanged: () -> Unit
    ) {
        val recordings = DvrManager.getRecordings(activity)
        val matchingRec = DvrScheduler.findMatchingRecording(recordings, title, streamId)
        val activeMatch = DvrServiceState.findMatchingActive(title, streamId)
        val scheduledMatch = DvrScheduler.findMatchingScheduledJob(activity, title, streamId)

        val options = mutableListOf<Pair<String, () -> Unit>>()

        if (matchingRec != null) {
            options.add("Delete DVR Recording" to {
                confirmDeleteRecording(activity, matchingRec, onDvrChanged)
            })
        }
        if (activeMatch != null) {
            options.add("Stop Active Recording" to {
                DvrScheduler.stopActiveRecording(activity, activeMatch.recordingKey, keepPartial = true)
                Toast.makeText(activity, "Stopping recording: ${activeMatch.title}", Toast.LENGTH_SHORT).show()
                onDvrChanged()
            })
        }
        if (scheduledMatch != null) {
            options.add("Cancel Scheduled Recording" to {
                DvrScheduler.cancelScheduledJob(activity, scheduledMatch.recordingKey)
                Toast.makeText(activity, "Cancelled timer: ${scheduledMatch.title}", Toast.LENGTH_SHORT).show()
                onDvrChanged()
            })
        }

        options.add("Schedule / Record DVR" to {
            DvrScheduler.showScheduleDialog(
                activity = activity,
                title = title,
                streamUrl = streamUrl,
                streamId = streamId,
                isLive = isLive,
                channelName = channelName,
                channelId = channelId,
                mediaType = mediaType
            )
        })

        options.addAll(extraOptions)

        AlertDialog.Builder(activity)
            .setTitle(title)
            .setItems(options.map { it.first }.toTypedArray()) { _, idx ->
                options[idx].second.invoke()
            }
            .show()
    }

    fun showChannelContextDialog(
        activity: Activity,
        channel: Channel,
        onPlay: () -> Unit,
        onDvrChanged: () -> Unit
    ) {
        val favRepo = FavoritesRepository.getInstance(activity)
        val isFav = favRepo.isFavorite("LIVE", channel.id)
        val extras = listOf(
            "Play ${channel.name}" to onPlay,
            "Watch with another channel (Split Screen)" to {
                val intent = Intent(activity, PlaybackActivity::class.java).apply {
                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                    putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, channel.streamId)
                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                    putExtra(PlaybackActivity.EXTRA_START_MULTIVIEW, true)
                }
                activity.startActivity(intent)
            },
            (if (isFav) "Remove from Favorites" else "Add to Favorites") to {
                val nowFav = favRepo.toggleFavoriteChannel(channel, AuthRepository(activity).token)
                Toast.makeText(
                    activity,
                    if (nowFav) "Added ${channel.name} to Favorites" else "Removed ${channel.name} from Favorites",
                    Toast.LENGTH_SHORT
                ).show()
                onDvrChanged()
            }
        )
        showMediaDvrContextDialog(
            activity = activity,
            title = channel.name,
            streamUrl = channel.streamUrl,
            streamId = channel.streamId,
            isLive = true,
            mediaType = "LIVE",
            channelName = channel.name,
            channelId = channel.id.toString(),
            extraOptions = extras,
            onDvrChanged = onDvrChanged
        )
    }

    fun showImportedChannelContextDialog(
        activity: Activity,
        channel: ImportedChannel,
        onPlay: () -> Unit,
        onDvrChanged: () -> Unit
    ) {
        val extras = listOf(
            "Play ${channel.name}" to onPlay,
            "Watch with another channel (Split Screen)" to {
                val intent = Intent(activity, PlaybackActivity::class.java).apply {
                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, channel.streamUrl)
                    putExtra(PlaybackActivity.EXTRA_TITLE, channel.name)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, -1)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_ID, channel.id)
                    putExtra(PlaybackActivity.EXTRA_IS_LIVE, true)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, "LIVE")
                    putExtra(PlaybackActivity.EXTRA_POSTER_URL, channel.logoUrl)
                    putExtra(PlaybackActivity.EXTRA_IS_IMPORTED, true)
                    putExtra(PlaybackActivity.EXTRA_USER_AGENT, channel.userAgent)
                    putExtra(PlaybackActivity.EXTRA_REFERRER, channel.httpReferrer)
                    putExtra(PlaybackActivity.EXTRA_START_MULTIVIEW, true)
                }
                activity.startActivity(intent)
            }
        )
        showMediaDvrContextDialog(
            activity = activity,
            title = channel.name,
            streamUrl = channel.streamUrl,
            streamId = -1,
            isLive = true,
            mediaType = "LIVE",
            channelName = channel.name,
            channelId = channel.id.toString(),
            extraOptions = extras,
            onDvrChanged = onDvrChanged
        )
    }

    fun showMediaItemContextDialog(
        activity: Activity,
        item: MediaItem,
        extraOptions: List<Pair<String, () -> Unit>> = emptyList(),
        onDvrChanged: () -> Unit
    ) {
        showMediaDvrContextDialog(
            activity = activity,
            title = item.title,
            streamUrl = item.streamUrl,
            streamId = item.streamId ?: item.id.toIntOrNull() ?: -1,
            isLive = false,
            mediaType = item.type.ifBlank { "MOVIE" },
            extraOptions = extraOptions,
            onDvrChanged = onDvrChanged
        )
    }
}
