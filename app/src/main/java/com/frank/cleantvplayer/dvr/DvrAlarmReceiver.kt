package com.frank.cleantvplayer.dvr

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class DvrAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val serviceIntent = Intent(context, DvrRecorderService::class.java).apply {
            action = DvrRecorderService.ACTION_START_RECORDING
            putExtra(DvrRecorderService.EXTRA_TITLE, intent.getStringExtra(DvrRecorderService.EXTRA_TITLE))
            putExtra(DvrRecorderService.EXTRA_STREAM_URL, intent.getStringExtra(DvrRecorderService.EXTRA_STREAM_URL))
            putExtra(DvrRecorderService.EXTRA_STREAM_ID, intent.getIntExtra(DvrRecorderService.EXTRA_STREAM_ID, -1))
            putExtra(DvrRecorderService.EXTRA_IS_LIVE, intent.getBooleanExtra(DvrRecorderService.EXTRA_IS_LIVE, false))
            putExtra(DvrRecorderService.EXTRA_DURATION_MS, intent.getLongExtra(DvrRecorderService.EXTRA_DURATION_MS, 3600000L))
            putExtra(DvrRecorderService.EXTRA_TOKEN, intent.getStringExtra(DvrRecorderService.EXTRA_TOKEN))
        }
        ContextCompat.startForegroundService(context, serviceIntent)
    }
}
