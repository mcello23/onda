package io.github.mcello23.onda.data

import android.content.Context
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * Shared OkHttp HTTP/2 client & connection pool reused across API clients and Coil image loading
 * to avoid repeated DNS/TCP/TLS handshakes and reduce socket/memory overhead.
 */
object NetworkClient {
    private val pool = ConnectionPool(6, 2, TimeUnit.MINUTES)

    @Volatile
    var apiClient: OkHttpClient = buildBaseClient(cache = null)
        private set

    fun init(context: Context) {
        runCatching {
            val cacheDir = File(context.applicationContext.cacheDir, "http_api_cache")
            val cache = Cache(cacheDir, 10L * 1024 * 1024)
            apiClient = buildBaseClient(cache)
        }
    }

    fun newImageClient(): OkHttpClient = apiClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .cache(null) // Coil manages its own dedicated disk cache
        .addInterceptor { chain ->
            val req = chain.request().newBuilder()
                .header("User-Agent", RadioBrowserApi.USER_AGENT)
                .header("Accept", "image/webp,image/png,image/jpeg,image/svg+xml,image/*,*/*;q=0.8")
                .build()
            chain.proceed(req)
        }
        .build()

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
        runCatching { pool.evictAll() }
    }

    private fun buildBaseClient(cache: Cache?): OkHttpClient = OkHttpClient.Builder()
        .connectionPool(pool)
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .apply { if (cache != null) cache(cache) }
        .build()
}
