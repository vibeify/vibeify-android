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
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(128L * 1024 * 1024)
                    .build()
            }
            // Artwork URLs are stable; keep them cached even if the CDN
            // sends short/no cache headers.
            .respectCacheHeaders(false)
            .crossfade(true)
            .build()
}
