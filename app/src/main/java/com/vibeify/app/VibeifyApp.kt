package com.vibeify.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache

/**
 * App-wide Coil image loader with on-phone caching, so song artwork is
 * downloaded once and then served from the phone (faster, less data).
 *  - Memory cache: 25% of available app memory
 *  - Disk cache: 128 MB in cacheDir/image_cache (cleared by Android if space is low)
 */
class VibeifyApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        // Local-only diagnostics (capped on-device log, nothing uploaded).
        // Guarded: diagnostics must never be why the app fails to open.
        try { Diagnostics.install(this) } catch (e: Throwable) { }
    }

    override fun newImageLoader(): ImageLoader = try {
        ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    // Data saver: 32 MB artwork cache instead of 128 MB
                    // (read at app start; applies from the next reopen).
                    .maxSizeBytes(
                        if (prefBool(this@VibeifyApp, "dataSaver", false))
                            32L * 1024 * 1024 else 128L * 1024 * 1024)
                    .build()
            }
            // Artwork URLs are stable; keep them cached even if the CDN
            // sends short/no cache headers.
            .respectCacheHeaders(false)
            .crossfade(true)
            .build()
    } catch (e: Throwable) {
        // Coil asks for this loader while the first artwork row is
        // composing; a cache-directory failure here must degrade to
        // Coil's default loader, never crash the app on open.
        ImageLoader.Builder(this).crossfade(true).build()
    }
}
