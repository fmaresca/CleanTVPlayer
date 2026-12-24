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
                val isSeries = position.type.equals("SERIES", ignoreCase = true)
                val canonicalId = if (isSeries && position.streamId > 0 && position.season != null && position.episode != null &&
                    position.season >= 0 && position.episode >= 0
                ) {
                    com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.canonicalEpisodeMediaId(
                        position.streamId, position.season, position.episode
                    )
                } else {
                    position.id
                }
                val intent = Intent(context, PlaybackActivity::class.java).apply {
                    putExtra(PlaybackActivity.EXTRA_STREAM_URL, position.streamUrl)
                    putExtra(PlaybackActivity.EXTRA_TITLE, position.title)
                    putExtra(PlaybackActivity.EXTRA_STREAM_ID, position.streamId)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_ID, canonicalId)
                    putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, position.type)
                    putExtra(PlaybackActivity.EXTRA_POSTER_URL, position.posterUrl)
                    com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                        this, position.type, position.title, position.season, position.episode
                    )
                }

                // Dedupe existing WatchNext entry by canonical internal provider ID (series/episode key)
                val dedupeKey = if (isSeries && position.streamId > 0) {
                    "series_${position.streamId}"
                } else {
                    canonicalId
                }
                val builder = WatchNextProgram.Builder()
                    .setType(
                        if (isSeries) TvContractCompat.WatchNextPrograms.TYPE_TV_EPISODE
                        else TvContractCompat.WatchNextPrograms.TYPE_MOVIE
                    )
                    .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
                    .setInternalProviderId(dedupeKey)
                    .setTitle(position.title)
                    .setDescription("Resume watching")
                    .setLastPlaybackPositionMillis(position.positionMs.toInt())
                    .setDurationMillis(position.durationMs.toInt())
                    .setIntent(intent)

                if (!position.posterUrl.isNullOrBlank()) {
                    builder.setPosterArtUri(Uri.parse(position.posterUrl))
                }

                val program = builder.build()
                runCatching {
                    context.contentResolver.delete(
                        TvContractCompat.WatchNextPrograms.CONTENT_URI,
                        "${TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID} = ?",
                        arrayOf(dedupeKey)
                    )
                }
                context.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, program.toContentValues())
            } catch (e: Exception) {
                // Fail gracefully on devices without TvProvider
                e.printStackTrace()
            }
        }
    }
}
