package com.frank.cleantvplayer.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import com.frank.cleantvplayer.data.PlaybackPosition
import com.frank.cleantvplayer.ui.PlaybackActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

object TvHomeChannelsHelper {
    private val scope = CoroutineScope(Dispatchers.IO)

    fun updateWatchNext(context: Context, position: PlaybackPosition) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!DeviceModeManager.isTv(context)) return
        if (position.type.equals("LIVE", ignoreCase = true) || position.isWatched) return

        scope.launch {
            try {
                val intent = Intent(context, PlaybackActivity::class.java).apply {
                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, position.streamUrl)
                    putExtra(PlaybackActivity.EXTRA_TITLE, position.title)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, position.streamId)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_ID, position.id)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, position.type)
                    putExtra(PlaybackActivity.EXTRA_POSTER_URL, position.posterUrl)
                }

                val builder = WatchNextProgram.Builder()
                    .setType(TvContractCompat.WatchNextPrograms.TYPE_MOVIE)
                    .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                    .setTitle(position.title)
                    .setDescription("Resume watching")
                    .setLastPlaybackPositionMillis(position.positionMs.toInt())
                    .setDurationMillis(position.durationMs.toInt())
                    .setIntent(intent)

                if (!position.posterUrl.isNullOrBlank()) {
                    builder.setPosterArtUri(Uri.parse(position.posterUrl))
                }

                val program = builder.build()
                context.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, program.toContentValues())
            } catch (e: Exception) {
                // Fail gracefully on devices without TvProvider
                e.printStackTrace()
            }
        }
    }
}
