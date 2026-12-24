package com.frank.cleantvplayer.tv

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.tvprovider.media.tv.Channel
import androidx.tvprovider.media.tv.ChannelLogoUtils
import androidx.tvprovider.media.tv.TvContractCompat
import com.frank.cleantvplayer.data.ChannelPreferencesRepository
import com.frank.cleantvplayer.data.ChannelSortMode
import com.frank.cleantvplayer.data.FavoritesRepository
import com.frank.cleantvplayer.data.MediaApiClient
import com.frank.cleantvplayer.ui.PlaybackActivity
import com.frank.cleantvplayer.util.DeviceModeManager
import com.frank.cleantvplayer.util.FallbackPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL

object HomeScreenChannelPublisher {
    private const val TAG = "DaoTV_HomeChannels"

    private val CHANNELS_PROJECTION = arrayOf(
        TvContractCompat.Channels._ID,
        TvContractCompat.Channels.COLUMN_INTERNAL_PROVIDER_ID,
        TvContractCompat.Channels.COLUMN_DISPLAY_NAME
    )

    suspend fun publishChannels(
        context: Context,
        channels: List<com.frank.cleantvplayer.data.Channel>
    ): Pair<Int, Map<Int, Long>> = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return@withContext Pair(0, emptyMap())
        if (!DeviceModeManager.isTv(context)) return@withContext Pair(0, emptyMap())
        if (!FallbackPreferences.isHomeScreenChannelsEnabled(context)) {
            deleteAllPublishedChannels(context)
            return@withContext Pair(0, emptyMap())
        }

        try {
            val channelPrefs = ChannelPreferencesRepository.getInstance(context)
            val favRepo = FavoritesRepository.getInstance(context)

            // Filter out hidden channels (R3)
            val visibleChannels = channels.filter { !channelPrefs.isChannelHidden(it.streamId.toString()) }

            // Sort channels (R3)
            val sortedChannels = when (channelPrefs.getSortMode()) {
                ChannelSortMode.A_TO_Z -> visibleChannels.sortedBy { it.name.lowercase() }
                ChannelSortMode.FAVORITES_FIRST -> visibleChannels.sortedWith(
                    compareByDescending<com.frank.cleantvplayer.data.Channel> { favRepo.isFavorite("LIVE", it.streamId.toString()) }
                        .thenBy { it.name.lowercase() }
                )
                ChannelSortMode.CATEGORY -> visibleChannels.sortedWith(
                    compareBy<com.frank.cleantvplayer.data.Channel> { it.streamType ?: "General" }
                        .thenBy { it.name.lowercase() }
                )
                ChannelSortMode.HEALTHY_FIRST -> com.frank.cleantvplayer.data.StreamHealthAndAlternateHelper.sortChannelsHealthyFirst(visibleChannels)
                ChannelSortMode.DEFAULT -> visibleChannels
            }

            // Query existing channels
            val existingMap = mutableMapOf<Int, Long>() // streamId -> rowId
            val existingRowsToDelete = mutableListOf<Long>()

            val resolver = context.contentResolver
            val cursor = resolver.query(
                TvContractCompat.Channels.CONTENT_URI,
                CHANNELS_PROJECTION,
                "${TvContractCompat.Channels.COLUMN_PACKAGE_NAME} = ?",
                arrayOf(context.packageName),
                null
            )

            cursor?.use { c ->
                val idIdx = c.getColumnIndex(TvContractCompat.Channels._ID)
                val provIdIdx = c.getColumnIndex(TvContractCompat.Channels.COLUMN_INTERNAL_PROVIDER_ID)
                while (c.moveToNext()) {
                    val rowId = c.getLong(idIdx)
                    val provId = c.getString(provIdIdx)?.toIntOrNull()
                    if (provId != null) {
                        existingMap[provId] = rowId
                    } else {
                        existingRowsToDelete.add(rowId)
                    }
                }
            }

            val targetStreamIds = sortedChannels.map { it.streamId }.toSet()

            // Delete removed or newly hidden channels (R6)
            for ((existingStreamId, rowId) in existingMap) {
                if (!targetStreamIds.contains(existingStreamId)) {
                    resolver.delete(TvContractCompat.buildChannelUri(rowId), null, null)
                }
            }
            for (orphanRowId in existingRowsToDelete) {
                resolver.delete(TvContractCompat.buildChannelUri(orphanRowId), null, null)
            }

            val streamToChannelRowMap = mutableMapOf<Int, Long>()
            var publishedCount = 0

            // Insert or update each channel
            for ((index, ch) in sortedChannels.withIndex()) {
                val displayNumber = (index + 1).toString()
                val deepLinkUri = buildPlaybackUri(context, ch)

                val channelBuilder = Channel.Builder()
                    .setType(TvContractCompat.Channels.TYPE_PREVIEW)
                    .setDisplayName(ch.name)
                    .setDisplayNumber(displayNumber)
                    .setDescription("DaoTV Live Broadcast")
                    .setInternalProviderId(ch.streamId.toString())
                    .setAppLinkIntentUri(deepLinkUri)

                val existingRowId = existingMap[ch.streamId]
                val channelRowId: Long

                if (existingRowId != null && targetStreamIds.contains(ch.streamId)) {
                    // Update
                    val values = channelBuilder.build().toContentValues()
                    resolver.update(TvContractCompat.buildChannelUri(existingRowId), values, null, null)
                    channelRowId = existingRowId
                } else {
                    // Insert
                    val values = channelBuilder.build().toContentValues()
                    val insertedUri = resolver.insert(TvContractCompat.Channels.CONTENT_URI, values)
                    if (insertedUri != null) {
                        channelRowId = ContentUris.parseId(insertedUri)
                        TvContractCompat.requestChannelBrowsable(context, channelRowId)
                    } else {
                        continue
                    }
                }

                streamToChannelRowMap[ch.streamId] = channelRowId
                publishedCount++

                // Store channel logo if provided
                if (!ch.logoUrl.isNullOrBlank()) {
                    tryDownloadAndSetLogo(context, channelRowId, ch.logoUrl)
                }
            }

            Pair(publishedCount, streamToChannelRowMap)
        } catch (e: Exception) {
            Log.e(TAG, "Error publishing home-screen channels: ${e.message}", e)
            Pair(0, emptyMap())
        }
    }

    fun deleteAllPublishedChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            val resolver = context.contentResolver
            resolver.delete(
                TvContractCompat.Channels.CONTENT_URI,
                "${TvContractCompat.Channels.COLUMN_PACKAGE_NAME} = ?",
                arrayOf(context.packageName)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error deleting home-screen channels: ${e.message}", e)
        }
    }

    private fun buildPlaybackUri(context: Context, channel: com.frank.cleantvplayer.data.Channel): Uri {
        val rawUrl = channel.streamUrl?.trim()
        val safeStreamUrl = rawUrl?.takeIf {
            it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true)
        }
        val builder = Uri.parse("daotv://playback").buildUpon()
            .appendQueryParameter("streamId", channel.streamId.toString())
            .appendQueryParameter("title", channel.name)
            .appendQueryParameter("isLive", "true")
            .appendQueryParameter("mediaType", "LIVE")
            .appendQueryParameter("streamUrl", rawUrl ?: "")
        com.frank.cleantvplayer.util.DeepLinkSecurityHelper.signPlaybackUriBuilder(
            context = context,
            builder = builder,
            streamUrl = safeStreamUrl,
            mediaType = "LIVE",
            title = channel.name,
            streamId = channel.streamId,
            isLive = true
        )
        return builder.build()
    }

    private const val MAX_LOGO_BYTES = 2 * 1024 * 1024 // 2 MB
    private const val MAX_LOGO_DIM_PX = 512

    private fun tryDownloadAndSetLogo(context: Context, channelId: Long, logoUrl: String) {
        var connection: HttpURLConnection? = null
        var bitmap: android.graphics.Bitmap? = null
        try {
            val url = URL(logoUrl)
            connection = url.openConnection() as? HttpURLConnection ?: return
            connection.connectTimeout = 3000
            connection.readTimeout = 3000
            connection.instanceFollowRedirects = true
            val contentLength = connection.contentLengthLong
            if (contentLength > MAX_LOGO_BYTES) return

            val bytes = connection.inputStream.use { input ->
                val baos = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val read = input.read(buf)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_LOGO_BYTES) {
                        return
                    }
                    baos.write(buf, 0, read)
                }
                baos.toByteArray()
            }
            if (bytes.isEmpty()) return

            val boundsOpts = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, boundsOpts)
            if (boundsOpts.outWidth <= 0 || boundsOpts.outHeight <= 0) return

            var sampleSize = 1
            while ((boundsOpts.outWidth / sampleSize) > MAX_LOGO_DIM_PX ||
                (boundsOpts.outHeight / sampleSize) > MAX_LOGO_DIM_PX
            ) {
                sampleSize *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
            }
            bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            if (bitmap != null) {
                ChannelLogoUtils.storeChannelLogo(context, channelId, bitmap)
            }
        } catch (_: Exception) {
            // Logo download failures are non-blocking
        } finally {
            bitmap?.let { if (!it.isRecycled) it.recycle() }
            runCatching { connection?.disconnect() }
        }
    }
}
