package io.github.mcello23.onda.data

import android.content.Context
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp HTTP/2 clients with dedicated connection pools and dispatchers for API calls vs.
 * high-concurrency Coil artwork loading so bursts of radio/podcast thumbnails never queue behind
 * RSS/JSON requests or get throttled by CDN bot filters.
 */
object NetworkClient {
    private const val IMAGE_USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private val apiPool = ConnectionPool(6, 2, TimeUnit.MINUTES)
    private val imagePool = ConnectionPool(10, 3, TimeUnit.MINUTES)
    private val imageDispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 16
    }

    @Volatile
    var apiClient: OkHttpClient = buildBaseApiClient(cache = null)
        private set

    val imageClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dispatcher(imageDispatcher)
            .connectionPool(imagePool)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", IMAGE_USER_AGENT)
                    .header("Accept", "image/webp,image/png,image/jpeg,image/svg+xml,image/*,*/*;q=0.8")
                    .build()
                chain.proceed(req)
            }
            .build()
    }

    fun init(context: Context) {
        runCatching {
            val cacheDir = File(context.applicationContext.cacheDir, "http_api_cache")
            val cache = Cache(cacheDir, 10L * 1024 * 1024)
            apiClient = buildBaseApiClient(cache)
        }
    }

    fun newImageClient(): OkHttpClient = imageClient

    fun getText(url: String, connectTimeoutMs: Long = 8_000L, readTimeoutMs: Long = 10_000L): String {
        val client = if (connectTimeoutMs == 8_000L && readTimeoutMs == 10_000L) {
            apiClient
        } else {
            apiClient.newBuilder()
                .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
                .build()
        }
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", RadioBrowserApi.USER_AGENT)
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} for $url")
            return resp.body?.string() ?: throw IOException("Empty body for $url")
        }
    }

    fun <T> stream(
        url: String,
        connectTimeoutMs: Long = 10_000L,
        readTimeoutMs: Long = 15_000L,
        block: (InputStream) -> T,
    ): T {
        val client = apiClient.newBuilder()
            .connectTimeout(connectTimeoutMs, TimeUnit.MILLISECONDS)
            .readTimeout(readTimeoutMs, TimeUnit.MILLISECONDS)
            .build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", RadioBrowserApi.USER_AGENT)
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} for $url")
            val body = resp.body ?: throw IOException("Empty stream for $url")
            return body.byteStream().buffered(16 * 1024).use(block)
        }
    }

    fun trimMemory() {
        // Only evict idle API connections on critical background pressure; never tear down imagePool sockets mid-load.
        runCatching { apiPool.evictAll() }
    }

    private fun buildBaseApiClient(cache: Cache?): OkHttpClient = OkHttpClient.Builder()
        .connectionPool(apiPool)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .apply { if (cache != null) cache(cache) }
        .build()
}
