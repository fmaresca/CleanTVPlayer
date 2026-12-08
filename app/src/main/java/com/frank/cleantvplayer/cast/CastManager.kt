package com.frank.cleantvplayer.cast

import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import com.frank.cleantvplayer.data.ProviderSubtitle
import com.frank.cleantvplayer.util.DeviceModeManager
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage

object CastManager {
    private const val TAG = "DaoTV_CastManager"

    interface CastListener {
        fun onCastSessionStarted(session: CastSession)
        fun onCastSessionEnded(lastPositionMs: Long)
        fun onRemotePlaybackStateChanged(isPlaying: Boolean)
    }

    private var castContext: CastContext? = null
    private var activeSession: CastSession? = null
    private var lastCastTitle: String? = null
    private val listeners = mutableListOf<CastListener>()

    private val sessionManagerListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) {
            activeSession = session
            setupRemoteMediaClientCallbacks(session)
            notifySessionStarted(session)
        }

        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) {
            activeSession = session
            setupRemoteMediaClientCallbacks(session)
            notifySessionStarted(session)
        }

        override fun onSessionEnded(session: CastSession, error: Int) {
            val lastPos = getApproximateStreamPosition()
            activeSession = null
            lastCastTitle = null
            notifySessionEnded(lastPos)
        }

        override fun onSessionSuspended(session: CastSession, reason: Int) {
            activeSession = null
        }

        override fun onSessionStarting(session: CastSession) {}
        override fun onSessionEnding(session: CastSession) {}
        override fun onSessionResuming(session: CastSession, sessionId: String) {}
        override fun onSessionResumeFailed(session: CastSession, error: Int) {}
        override fun onSessionStartFailed(session: CastSession, error: Int) {}
    }

    fun init(context: Context) {
        // Iron Rule R1: Never run Cast on TV / Leanback mode
        if (DeviceModeManager.isTv(context)) return

        try {
            castContext = CastContext.getSharedInstance(context)
            castContext?.sessionManager?.addSessionManagerListener(
                sessionManagerListener,
                CastSession::class.java
            )
            activeSession = castContext?.sessionManager?.currentCastSession
        } catch (e: Exception) {
            // Non-blocking fallback if Google Play Services is missing
            Log.w(TAG, "CastContext init failed (Play Services might be absent): ${e.message}")
        }
    }

    fun isCastAvailable(): Boolean = castContext != null
    fun isConnected(): Boolean = activeSession?.isConnected == true
    fun getConnectedDeviceName(): String? = activeSession?.castDevice?.friendlyName

    fun getRemoteMediaClient(): RemoteMediaClient? = activeSession?.remoteMediaClient

    fun addListener(listener: CastListener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: CastListener) {
        listeners.remove(listener)
    }

    private fun notifySessionStarted(session: CastSession) {
        listeners.forEach { it.onCastSessionStarted(session) }
    }

    private fun notifySessionEnded(lastPos: Long) {
        listeners.forEach { it.onCastSessionEnded(lastPos) }
    }

    private fun setupRemoteMediaClientCallbacks(session: CastSession) {
        session.remoteMediaClient?.registerCallback(object : RemoteMediaClient.Callback() {
            override fun onStatusUpdated() {
                val isPlaying = session.remoteMediaClient?.isPlaying == true
                listeners.forEach { it.onRemotePlaybackStateChanged(isPlaying) }
            }
        })
    }

    /**
     * Loads clear HLS media URL directly to Default Media Receiver (CC1AD845).
     * Iron Rule R2: Uses exact same media URL as local player.
     * Iron Rule R3: Never transmits session token to receiver.
     */
    fun detectContentType(streamUrl: String, isLive: Boolean): String {
        val clean = streamUrl.substringBefore('?').substringBefore('#').lowercase()
        return when {
            clean.endsWith(".m3u8") -> "application/x-mpegURL"
            clean.endsWith(".mpd") -> "application/dash+xml"
            clean.endsWith(".mp4") || clean.endsWith(".m4v") -> "video/mp4"
            clean.endsWith(".mkv") -> "video/x-matroska"
            clean.endsWith(".webm") -> "video/webm"
            clean.endsWith(".ts") -> "video/mp2t"
            else -> if (isLive) "application/x-mpegURL" else "video/mp4"
        }
    }

    fun loadMedia(
        streamUrl: String,
        title: String,
        isLive: Boolean,
        posterUrl: String?,
        startPositionMs: Long = 0L,
        subtitles: List<ProviderSubtitle> = emptyList()
    ): Boolean {
        val client = getRemoteMediaClient() ?: return false
        lastCastTitle = title

        val metadata = MediaMetadata(
            if (isLive) MediaMetadata.MEDIA_TYPE_TV_SHOW else MediaMetadata.MEDIA_TYPE_MOVIE
        ).apply {
            putString(MediaMetadata.KEY_TITLE, title)
            putString(MediaMetadata.KEY_SUBTITLE, if (isLive) "DaoTV Live Broadcast" else "DaoTV VOD")
            if (!posterUrl.isNullOrBlank()) {
                try {
                    addImage(WebImage(Uri.parse(posterUrl)))
                } catch (_: Exception) {}
            }
        }

        // HARD PAUSE (d)(i): Pass provider subtitles if available
        val mediaTracks = mutableListOf<MediaTrack>()
        var trackId = 1
        subtitles.forEach { sub ->
            if (sub.URL.isNotBlank()) {
                try {
                    val cleanSubUrl = sub.URL.substringBefore('?').substringBefore('#').lowercase()
                    val subMime = when {
                        cleanSubUrl.endsWith(".vtt") -> "text/vtt"
                        cleanSubUrl.endsWith(".ass") || cleanSubUrl.endsWith(".ssa") -> "text/x-ssa"
                        else -> "application/x-subrip"
                    }
                    val track = MediaTrack.Builder(trackId.toLong(), MediaTrack.TYPE_TEXT)
                        .setName(sub.display_language.ifBlank { "Subtitle $trackId" })
                        .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                        .setContentId(sub.URL)
                        .setContentType(subMime)
                        .setLanguage(sub.iso_lang.ifBlank { "en" })
                        .build()
                    mediaTracks.add(track)
                    trackId++
                } catch (_: Exception) {}
            }
        }

        val mediaInfo = MediaInfo.Builder(streamUrl)
            .setStreamType(if (isLive) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(detectContentType(streamUrl, isLive))
            .setMetadata(metadata)
            .apply {
                if (mediaTracks.isNotEmpty()) {
                    setMediaTracks(mediaTracks)
                }
            }
            .build()

        val requestData = MediaLoadRequestData.Builder()
            .setMediaInfo(mediaInfo)
            .setCurrentTime(if (isLive) 0L else startPositionMs)
            .setAutoplay(true)
            .build()

        client.load(requestData)
        return true
    }

    fun stopRemotePlayback() {
        try {
            getRemoteMediaClient()?.stop()
        } catch (_: Exception) {}
    }

    fun getApproximateStreamPosition(): Long {
        val client = getRemoteMediaClient() ?: return 0L
        return client.approximateStreamPosition
    }

    /**
     * Diagnostic report string for 1F
     */
    fun getDiagnosticsString(): String {
        val session = activeSession
        val device = getConnectedDeviceName()
        return when {
            session == null || !session.isConnected -> "Not connected"
            lastCastTitle != null -> "Casting '$lastCastTitle' to $device"
            device != null -> "Connected to $device (idle)"
            else -> "Not connected"
        }
    }
}
