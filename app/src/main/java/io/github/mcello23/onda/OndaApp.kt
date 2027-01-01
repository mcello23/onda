package io.github.mcello23.onda

import android.app.Application
import android.content.ComponentCallbacks2
import coil.Coil
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.SvgDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import io.github.mcello23.onda.data.AppSettingsStore
import io.github.mcello23.onda.data.AppUpdater
import io.github.mcello23.onda.data.NetworkClient
import io.github.mcello23.onda.data.PodcastRepo
import io.github.mcello23.onda.data.SongArtworkResolver
import io.github.mcello23.onda.data.StationRepo
import io.github.mcello23.onda.playback.ArtworkProvider
import io.github.mcello23.onda.widget.WidgetUpdater

class OndaApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        NetworkClient.init(this)
        AppSettingsStore.init(this)
        ArtworkProvider.init(this)
        StationRepo.init(this)
        PodcastRepo.init(this)
        AppUpdater.init(this)
    }

    override fun newImageLoader(): ImageLoader {
        val maxCacheBytes = (Runtime.getRuntime().maxMemory() * 0.15).toLong()
            .coerceIn(16L * 1024 * 1024, 48L * 1024 * 1024)
            .toInt()

        return ImageLoader.Builder(this)
            .okHttpClient { NetworkClient.imageClient }
            .components { add(SvgDecoder.Factory()) }
            // Persist all radio/podcast thumbnails to disk even when origin servers send no-store / max-age=0 headers
            .respectCacheHeaders(false)
            .allowRgb565(true)
            .bitmapFactoryMaxParallelism(4)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizeBytes(maxCacheBytes)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil_art_cache"))
                    .maxSizeBytes(48L * 1024 * 1024)
                    .build()
            }
            .crossfade(160)
            .build()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Never wipe Coil's memory cache or active station/podcast catalogs while the user is in the UI
        // (e.g. TRIM_MEMORY_RUNNING_LOW or pulling down notifications on TRIM_MEMORY_UI_HIDDEN).
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            runCatching { Coil.imageLoader(this).memoryCache?.trimMemory(level) }
            WidgetUpdater.trimMemory()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE) {
            StationRepo.trimMemory()
            PodcastRepo.trimMemory()
            SongArtworkResolver.trimMemory()
            NetworkClient.trimMemory()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { Coil.imageLoader(this).memoryCache?.clear() }
        StationRepo.trimMemory()
        PodcastRepo.trimMemory()
        SongArtworkResolver.trimMemory()
        WidgetUpdater.trimMemory()
        NetworkClient.trimMemory()
    }
}
