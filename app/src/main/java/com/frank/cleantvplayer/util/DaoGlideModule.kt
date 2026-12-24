package com.frank.cleantvplayer.util

import android.content.Context
import com.bumptech.glide.Glide
import com.bumptech.glide.GlideBuilder
import com.bumptech.glide.Registry
import com.bumptech.glide.annotation.GlideModule
import com.bumptech.glide.integration.okhttp3.OkHttpUrlLoader
import com.bumptech.glide.load.engine.cache.InternalCacheDiskCacheFactory
import com.bumptech.glide.load.engine.cache.LruResourceCache
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.module.AppGlideModule
import com.frank.cleantvplayer.data.MediaApiClient
import java.io.InputStream

/**
 * Stage 2 (v1.50.0-vc111): Registered AppGlideModule via KSP.
 * - TV RAM/Disk cap: 16 MB memory / 50 MB disk
 * - Phone RAM/Disk cap: 32 MB memory / 100 MB disk
 * - Shares MediaApiClient's uncached OkHttp HTTP/2 connection pool for artwork loads.
 */
@GlideModule
class DaoGlideModule : AppGlideModule() {
    override fun applyOptions(context: Context, builder: GlideBuilder) {
        val caps = DeviceCapabilities.get(context)
        builder.setMemoryCache(LruResourceCache(caps.glideMemoryBytes))
        builder.setDiskCache(InternalCacheDiskCacheFactory(context, "glide_cache", caps.glideDiskBytes))
    }

    override fun registerComponents(context: Context, glide: Glide, registry: Registry) {
        val sharedClient = MediaApiClient.getInstance(context).streamingOkHttpClient
        registry.replace(
            GlideUrl::class.java,
            InputStream::class.java,
            OkHttpUrlLoader.Factory(sharedClient)
        )
    }

    override fun isManifestParsingEnabled(): Boolean = false
}
