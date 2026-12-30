package com.frank.cleantvplayer

import android.app.Application
import android.content.ComponentCallbacks2
import com.bumptech.glide.Glide

/**
 * Global Application subclass (v1.57.2-vc139).
 * Forwards system memory pressure callbacks to Glide's memory cache so low-RAM
 * Fire OS 6 sticks and TV boxes shed non-essential bitmap caches cleanly.
 */
class DaoTvApplication : Application() {

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        ) {
            runCatching { Glide.get(this).trimMemory(level) }
        }
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        ) {
            runCatching { Glide.get(this).clearMemory() }
            if (level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
                runCatching { com.frank.cleantvplayer.data.EpgCategoryHelper.trimInMemoryCaches() }
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { Glide.get(this).clearMemory() }
        runCatching { com.frank.cleantvplayer.data.EpgCategoryHelper.trimInMemoryCaches() }
    }
}
