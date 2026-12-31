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
import io.github.mcello23.onda.data.PodcastRepo
import io.github.mcello23.onda.data.RadioBrowserApi
import io.github.mcello23.onda.data.StationRepo
import io.github.mcello23.onda.playback.ArtworkProvider
import io.github.mcello23.onda.widget.WidgetUpdater
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

class OndaApp : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        AppSettingsStore.init(this)
        ArtworkProvider.init(this)
        StationRepo.init(this)
        PodcastRepo.init(this)
        AppUpdater.init(this)
    }

    override fun newImageLoader(): ImageLoader {
        val okHttp = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", RadioBrowserApi.USER_AGENT)
                    .header("Accept", "image/webp,image/png,image/jpeg,image/svg+xml,image/*,*/*;q=0.8")
                    .build()
                chain.proceed(req)
            }
            .build()

        val maxCacheBytes = (Runtime.getRuntime().maxMemory() * 0.08).toLong()
            .coerceIn(8L * 1024 * 1024, 24L * 1024 * 1024)
            .toInt()

        return ImageLoader.Builder(this)
            .okHttpClient(okHttp)
            .components { add(SvgDecoder.Factory()) }
            .allowRgb565(true)
            .bitmapFactoryMaxParallelism(3)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizeBytes(maxCacheBytes)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("coil_art_cache"))
                    .maxSizeBytes(32L * 1024 * 1024)
                    .build()
            }
            .crossfade(180)
            .build()
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val lowRunning = level in ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW..ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        val backgrounded = level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
        if (lowRunning || backgrounded) {
            runCatching { Coil.imageLoader(this).memoryCache?.clear() }
            WidgetUpdater.trimMemory()
        }
        if (lowRunning || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            StationRepo.trimMemory()
            PodcastRepo.trimMemory()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        runCatching { Coil.imageLoader(this).memoryCache?.clear() }
        StationRepo.trimMemory()
        PodcastRepo.trimMemory()
        WidgetUpdater.trimMemory()
    }
}
