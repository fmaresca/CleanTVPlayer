package com.frank.cleantvplayer.dvr

import android.content.Context

object RetentionCleaner {
    fun purgeExpiredFiles(context: Context) {
        RetentionWorker.purgeExpiredFiles(context)
    }
}
