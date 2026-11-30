package com.frank.cleantvplayer.cast

import android.content.Context
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.NotificationOptions

/**
 * Implements Cast OptionsProvider using Google's Default Media Receiver (CC1AD845).
 * Iron Rule R1: Phone mode only.
 * Iron Rule R2/R3: Receiver plays exact media URL without custom auth or tokens.
 */
class CastOptionsProvider : OptionsProvider {

    companion object {
        const val DEFAULT_MEDIA_RECEIVER_ID = "CC1AD845"
    }

    override fun getCastOptions(context: Context): CastOptions {
        val notificationOptions = NotificationOptions.Builder()
            .setTargetActivityClassName("com.frank.cleantvplayer.ui.PlaybackActivity")
            .build()

        val mediaOptions = CastMediaOptions.Builder()
            .setNotificationOptions(notificationOptions)
            .build()

        return CastOptions.Builder()
            .setReceiverApplicationId(DEFAULT_MEDIA_RECEIVER_ID)
            .setCastMediaOptions(mediaOptions)
            .setStopReceiverApplicationWhenEndingSession(true)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? {
        return null
    }
}
