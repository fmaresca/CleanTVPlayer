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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object TvHomeChannelsHelper {
    private val scope = CoroutineScope(Dispatchers.IO)
    private val watchNextMutex = Mutex()

    fun updateWatchNext(context: Context, rawPosition: PlaybackPosition) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!DeviceModeManager.isTv(context)) return
        val position = com.frank.cleantvplayer.data.PlaybackPositionRepository
            .getInstance(context)
            .healPoisonedEntryIfNeeded(rawPosition)
        if (position.type.equals("LIVE", ignoreCase = true)) return

        scope.launch {
            watchNextMutex.withLock {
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
                    val dedupeKey = if (isSeries && position.streamId > 0) {
                        "series_${position.streamId}"
                    } else {
                        canonicalId
                    }

                    // Helper: delete canonical + legacy provider IDs with 1 retry; return false if delete fails.
                    fun deleteExisting(): Boolean {
                        repeat(2) { attempt ->
                            val ok = runCatching {
                                context.contentResolver.delete(
                                    TvContractCompat.WatchNextPrograms.CONTENT_URI,
                                    "${TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID} = ?",
                                    arrayOf(dedupeKey)
                                )
                                if (isSeries && position.id != dedupeKey) {
                                    context.contentResolver.delete(
                                        TvContractCompat.WatchNextPrograms.CONTENT_URI,
                                        "${TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID} = ?",
                                        arrayOf(position.id)
                                    )
                                }
                                if (isSeries && rawPosition.id != dedupeKey && rawPosition.id != position.id) {
                                    context.contentResolver.delete(
                                        TvContractCompat.WatchNextPrograms.CONTENT_URI,
                                        "${TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID} = ?",
                                        arrayOf(rawPosition.id)
                                    )
                                }
                                true
                            }.getOrDefault(false)
                            if (ok) return true
                            if (attempt == 0) Thread.sleep(50L)
                        }
                        return false
                    }

                    // Remove existing Watch Next card when marked watched/finale
                    if (position.isWatched) {
                        deleteExisting()
                        return@withLock
                    }

                    if (!deleteExisting()) return@withLock

                    val intent = Intent(context, PlaybackActivity::class.java).apply {
                        // m7: omit stale EXTRA_STREAM_URL on SERIES Watch Next cards so fresh links resolve
                        if (!isSeries && !position.streamUrl.isNullOrBlank()) {
                            putExtra(PlaybackActivity.EXTRA_STREAM_URL, position.streamUrl)
                        }
                        putExtra(PlaybackActivity.EXTRA_TITLE, position.title)
                        putExtra(PlaybackActivity.EXTRA_STREAM_ID, position.streamId)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_ID, canonicalId)
                        putExtra(PlaybackActivity.EXTRA_MEDIA_TYPE, position.type)
                        putExtra(PlaybackActivity.EXTRA_POSTER_URL, position.posterUrl)
                        com.frank.cleantvplayer.playback.SeriesPlaybackSequencer.putEpisodeExtras(
                            this, position.type, position.title, position.season, position.episode
                        )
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

                    context.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, builder.build().toContentValues())
                } catch (e: Exception) {
                    // Fail gracefully on devices without TvProvider
                    e.printStackTrace()
                }
            }
        }
    }

    /**
     * Removes any stale Android TV Watch Next card for [streamId] (e.g. on confirmed series finale).
     */
    fun removeSeriesWatchNext(context: Context, streamId: Int) {
        if (streamId <= 0) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!DeviceModeManager.isTv(context)) return
        val dedupeKey = "series_$streamId"
        scope.launch {
            watchNextMutex.withLock {
                repeat(2) { attempt ->
                    val ok = runCatching {
                        context.contentResolver.delete(
                            TvContractCompat.WatchNextPrograms.CONTENT_URI,
                            "${TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID} = ?",
                            arrayOf(dedupeKey)
                        )
                        true
                    }.getOrDefault(false)
                    if (ok) return@withLock
                    if (attempt == 0) Thread.sleep(50L)
                }
            }
        }
    }
}
