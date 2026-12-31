package io.github.mcello23.onda.playback

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.caverock.androidsvg.SVG
import io.github.mcello23.onda.BuildConfig
import io.github.mcello23.onda.data.Monogram
import io.github.mcello23.onda.data.RadioBrowserApi
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class ArtworkProvider : ContentProvider() {

    companion object {
        private const val MAX_BYTES = 2 * 1024 * 1024
        private const val MAX_SIZE = 768
        private const val PERMANENT_TTL_MS = 24 * 3600_000L
        private const val TRANSIENT_TTL_MS = 60_000L
        private const val MIN_LOGO_SHORT_SIDE = 96
        private const val MIN_LOGO_LONG_SIDE = 160
        private const val MAX_RASTER_UPSCALE = 2.2f
        private const val MAX_CACHE_BYTES = 28L * 1024 * 1024
        private const val VERSION = "v6"
        private const val PARAM_SIG = "sig"
        private const val KEY_FILE_NAME = "art_uri_hmac.key"

        // Cap concurrent network/decode work so Android Auto grid prefetch cannot exhaust
        // the app's 16-thread Binder pool or trigger multi-bitmap heap spikes.
        private val downloadPermits = Semaphore(4)
        private val keyLocks = ConcurrentHashMap<String, Any>()
        private val pruneScheduled = AtomicBoolean(false)
        private val maintenanceExecutor = Executors.newSingleThreadExecutor()

        // Persisted per-install HMAC key (falls back to random key in JVM unit tests) so external
        // callers (Android Auto, SystemUI) can only fetch URIs minted by Onda, without breaking
        // cached car/notification URIs when the app process restarts.
        @Volatile
        private var uriMacKey: ByteArray = ByteArray(32).also { SecureRandom().nextBytes(it) }

        @Volatile
        private var keyInitialized = false

        fun init(context: Context) {
            if (keyInitialized) return
            synchronized(this) {
                if (keyInitialized) return
                runCatching {
                    val dir = context.applicationContext?.noBackupFilesDir ?: context.filesDir
                    val keyFile = File(dir, KEY_FILE_NAME)
                    val loaded = if (keyFile.exists()) keyFile.readBytes() else null
                    if (loaded != null && loaded.size == 32) {
                        uriMacKey = loaded
                    } else {
                        val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
                        keyFile.parentFile?.mkdirs()
                        keyFile.writeBytes(fresh)
                        uriMacKey = fresh
                    }
                    keyInitialized = true
                }
            }
            scheduleCachePrune(context)
        }

        private fun scheduleCachePrune(context: Context) {
            if (!pruneScheduled.compareAndSet(false, true)) return
            val cacheRoot = runCatching { File(context.applicationContext.cacheDir, "art") }.getOrNull() ?: return
            maintenanceExecutor.execute {
                runCatching {
                    val files = cacheRoot.listFiles() ?: return@execute
                    // Remove legacy v5 artifacts and cap total disk usage
                    var total = 0L
                    val active = mutableListOf<File>()
                    for (f in files) {
                        if (f.name.endsWith(".tmp")) {
                            f.delete()
                        } else {
                            total += f.length()
                            active += f
                        }
                    }
                    if (total > MAX_CACHE_BYTES) {
                        active.sortBy { it.lastModified() }
                        for (f in active) {
                            if (total <= MAX_CACHE_BYTES * 3 / 4) break
                            val len = f.length()
                            if (f.delete()) total -= len
                        }
                    }
                }
            }
        }

        fun uriFor(favicon: String, name: String, fallbackUrl: String = ""): Uri {
            val src = favicon.trim()
            val fb = fallbackUrl.trim()
            val u = src.takeIf(::isHttp).orEmpty()
            val f = fb.takeIf { isHttp(it) && it != src }.orEmpty()
            val builder = Uri.Builder()
                .scheme("content")
                .authority("${BuildConfig.APPLICATION_ID}.art")
                .appendPath("img")
                .appendQueryParameter("n", name)
            if (u.isNotEmpty()) builder.appendQueryParameter("u", u)
            if (f.isNotEmpty()) builder.appendQueryParameter("f", f)
            builder.appendQueryParameter(PARAM_SIG, computeSignature("img|$name|$u|$f"))
            return builder.build()
        }

        /**
         * Generates a crisp 768x768 vector-sharp gradient category tile for Android Auto folders
         * (e.g. Spain, Brazil, World Rock, Jazz, etc.).
         */
        fun categoryUri(badge: String, title: String, colorStart: Int, colorEnd: Int): Uri {
            val s = colorStart.toString()
            val e = colorEnd.toString()
            return Uri.Builder()
                .scheme("content")
                .authority("${BuildConfig.APPLICATION_ID}.art")
                .appendPath("cat")
                .appendQueryParameter("b", badge)
                .appendQueryParameter("t", title)
                .appendQueryParameter("s", s)
                .appendQueryParameter("e", e)
                .appendQueryParameter(PARAM_SIG, computeSignature("cat|$badge|$title|$s|$e"))
                .build()
        }

        internal fun hasValidSignature(uri: Uri): Boolean {
            val provided = uri.getQueryParameter(PARAM_SIG)?.takeIf { it.isNotEmpty() } ?: return false
            val payload = when (uri.pathSegments.firstOrNull()) {
                "cat" -> {
                    val b = uri.getQueryParameter("b").orEmpty()
                    val t = uri.getQueryParameter("t").orEmpty()
                    val s = uri.getQueryParameter("s").orEmpty()
                    val e = uri.getQueryParameter("e").orEmpty()
                    "cat|$b|$t|$s|$e"
                }
                "img" -> {
                    val n = uri.getQueryParameter("n").orEmpty()
                    val u = uri.getQueryParameter("u")?.takeIf(::isHttp).orEmpty()
                    val f = uri.getQueryParameter("f")?.takeIf(::isHttp).orEmpty()
                    "img|$n|$u|$f"
                }
                else -> return false
            }
            val expected = computeSignature(payload)
            return MessageDigest.isEqual(expected.toByteArray(), provided.toByteArray())
        }

        internal fun isAcceptableLogoSize(width: Int, height: Int): Boolean {
            if (width <= 0 || height <= 0) return false
            val shortSide = minOf(width, height)
            val longSide = maxOf(width, height)
            return (width >= 128 && height >= 128) ||
                (shortSide >= MIN_LOGO_SHORT_SIDE && longSide >= MIN_LOGO_LONG_SIDE)
        }

        internal fun computeSampleSize(width: Int, height: Int, maxDim: Int = MAX_SIZE): Int {
            var sample = 1
            val longest = maxOf(width, height)
            while (longest / (sample * 2) >= maxDim) {
                sample *= 2
            }
            return sample
        }

        internal fun isPublicAddress(address: InetAddress): Boolean {
            if (address.isLoopbackAddress ||
                address.isAnyLocalAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
            ) {
                return false
            }
            val bytes = address.address
            if (bytes.size == 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                // Block 0.0.0.0/8 and CGNAT 100.64.0.0/10
                if (b0 == 0 || (b0 == 100 && (b1 and 0xC0) == 64)) return false
            } else if (bytes.size == 16) {
                // Block IPv6 Unique Local Addresses (fc00::/7)
                if ((bytes[0].toInt() and 0xFE) == 0xFC) return false
            }
            return true
        }

        internal fun isSafePublicUrl(url: URL): Boolean {
            if (url.protocol != "http" && url.protocol != "https") return false
            val host = url.host?.trim().orEmpty()
            if (host.isEmpty() || host.equals("localhost", ignoreCase = true)) return false
            val addresses = runCatching { InetAddress.getAllByName(host) }.getOrNull()
            if (addresses.isNullOrEmpty()) return false
            return addresses.all(::isPublicAddress)
        }

        private fun computeSignature(payload: String): String {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(uriMacKey, "HmacSHA256"))
            return mac.doFinal(payload.toByteArray(Charsets.UTF_8))
                .take(12)
                .joinToString("") { "%02x".format(it) }
        }

        fun resourceUri(context: Context, drawableResId: Int): Uri =
            Uri.parse("android.resource://${context.packageName}/$drawableResId")

        /**
         * Decodes a rounded-square bitmap from ArtworkProvider for Home Screen Widgets,
         * kept small (~128px) to stay well within RemoteViews Binder limits.
         */
        fun loadWidgetBitmap(context: Context, uri: Uri, sizePx: Int = 128, cornerPx: Float = 26f): Bitmap? =
            runCatching {
                val raw = context.contentResolver.openInputStream(uri)?.use { input ->
                    val opts = BitmapFactory.Options().apply { inSampleSize = (MAX_SIZE / sizePx).coerceAtLeast(1) }
                    BitmapFactory.decodeStream(input, null, opts)
                } ?: return@runCatching null
                val scaled = Bitmap.createScaledBitmap(raw, sizePx, sizePx, true)
                if (scaled !== raw) raw.recycle()
                val out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                val paint = Paint(Paint.ANTI_ALIAS_FLAG)
                val rect = Rect(0, 0, sizePx, sizePx)
                val rectF = RectF(rect)
                canvas.drawRoundRect(rectF, cornerPx, cornerPx, paint)
                paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
                canvas.drawBitmap(scaled, rect, rect, paint)
                scaled.recycle()
                out
            }.getOrNull()

        private fun isHttp(s: String) =
            (s.startsWith("http://") || s.startsWith("https://")) && s.none { it.isWhitespace() }
    }

    override fun onCreate(): Boolean {
        context?.let(::init)
        return true
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw IOException("Context unavailable")
        init(ctx)
        if (mode != "r") throw SecurityException("ArtworkProvider is read-only")
        val sameUid = Binder.getCallingUid() == Process.myUid()
        if (!sameUid && !hasValidSignature(uri)) {
            throw SecurityException("Unauthorized artwork URI")
        }
        val dir = File(ctx.cacheDir, "art").apply { mkdirs() }
        if (uri.pathSegments.firstOrNull() == "cat") {
            val badge = uri.getQueryParameter("b").orEmpty()
            val title = uri.getQueryParameter("t").orEmpty()
            val start = uri.getQueryParameter("s")?.toIntOrNull() ?: 0xFF006399.toInt()
            val end = uri.getQueryParameter("e")?.toIntOrNull() ?: 0xFF001D32.toInt()
            val file = categoryTile(dir, badge, title, start, end)
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val name = uri.getQueryParameter("n").orEmpty()
        val src = uri.getQueryParameter("u")?.takeIf(::isHttp)
        val fallback = uri.getQueryParameter("f")?.takeIf(::isHttp)
        val file = src?.let { logo(dir, it) }
            ?: fallback?.let { logo(dir, it) }
            ?: monogram(dir, name)
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun categoryTile(dir: File, badge: String, title: String, startColor: Int, endColor: Int): File {
        val key = sha1("$VERSION:cat:$badge:$title:$startColor:$endColor")
        val file = File(dir, "$key.png")
        if (file.exists()) return file
        return withKeyLock(key) {
            if (file.exists()) return@withKeyLock file
            val size = MAX_SIZE.toFloat()
            val bitmap = Bitmap.createBitmap(MAX_SIZE, MAX_SIZE, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, size, size, startColor, endColor, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, size, size, bgPaint)

            // Crisp vector-drawn ambient geometry (renders razor-sharp at any car display DPI)
            val decorLight = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(36, 255, 255, 255) }
            val decorDark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(52, 0, 0, 0) }
            canvas.drawCircle(size * 0.85f, size * 0.15f, size * 0.36f, decorLight)
            canvas.drawCircle(size * 0.14f, size * 0.86f, size * 0.30f, decorDark)

            // Elevated glass emblem pill behind the vector-crisp typographic badge
            val pillFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(44, 255, 255, 255) }
            val pillStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = size * 0.008f
                color = Color.argb(82, 255, 255, 255)
            }
            val cleanBadge = badge.trim().ifBlank { Monogram.label(title) }
            val codePoints = cleanBadge.codePointCount(0, cleanBadge.length)
            val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                letterSpacing = 0.04f
                textSize = size * when {
                    codePoints <= 2 -> 0.24f
                    codePoints <= 4 -> 0.19f
                    else -> 0.15f
                }
            }
            val bw = badgePaint.measureText(cleanBadge)
            if (bw > size * 0.68f) badgePaint.textSize *= (size * 0.68f) / bw
            val measuredW = badgePaint.measureText(cleanBadge)
            val pillW = (measuredW + size * 0.20f).coerceAtLeast(size * 0.36f)
            val pillH = size * 0.30f
            val pillCenterY = if (title.isNotBlank()) size * 0.41f else size * 0.50f
            val pillRect = RectF(
                (size - pillW) / 2f,
                pillCenterY - pillH / 2f,
                (size + pillW) / 2f,
                pillCenterY + pillH / 2f,
            )
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillFill)
            canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pillStroke)

            val badgeY = pillCenterY - (badgePaint.descent() + badgePaint.ascent()) / 2f
            canvas.drawText(cleanBadge, size / 2f, badgeY, badgePaint)

            if (title.isNotBlank()) {
                val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.argb(245, 255, 255, 255)
                    typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
                    textAlign = Paint.Align.CENTER
                    letterSpacing = 0.03f
                    textSize = size * 0.105f
                }
                val tw = titlePaint.measureText(title)
                if (tw > size * 0.84f) titlePaint.textSize *= (size * 0.84f) / tw
                canvas.drawText(title, size / 2f, size * 0.77f, titlePaint)
            }
            write(dir, key, file, encode(bitmap))
        }
    }

    private fun logo(dir: File, src: String): File? {
        val key = sha1("$VERSION:$src")
        val file = File(dir, "$key.png")
        if (file.exists()) return file
        val bad = File(dir, "$key.bad")
        if (isFreshBadMarker(bad)) return null

        return withKeyLock(key) {
            if (file.exists()) return@withKeyLock file
            if (isFreshBadMarker(bad)) return@withKeyLock null

            downloadPermits.acquire()
            try {
                val png = toPng(download(src)) ?: throw PermanentFailure("Undecodable or low-res image")
                write(dir, key, file, png)
            } catch (_: PermanentFailure) {
                runCatching { bad.writeText("p") }
                null
            } catch (_: IOException) {
                runCatching { bad.writeText("t") }
                null
            } catch (_: OutOfMemoryError) {
                System.gc()
                runCatching { bad.writeText("p") }
                null
            } catch (_: Throwable) {
                runCatching { bad.writeText("p") }
                null
            } finally {
                downloadPermits.release()
            }
        }
    }

    private fun isFreshBadMarker(bad: File): Boolean {
        if (!bad.exists()) return false
        val ttl = if (runCatching { bad.readText() }.getOrNull() == "p") PERMANENT_TTL_MS else TRANSIENT_TTL_MS
        return System.currentTimeMillis() - bad.lastModified() < ttl
    }

    private fun monogram(dir: File, name: String): File {
        val key = sha1("$VERSION:tile:$name")
        val file = File(dir, "$key.png")
        if (file.exists()) return file
        return withKeyLock(key) {
            if (file.exists()) return@withKeyLock file
            val size = MAX_SIZE.toFloat()
            val bitmap = Bitmap.createBitmap(MAX_SIZE, MAX_SIZE, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val (startColor, endColor) = Monogram.gradient(name)
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(0f, 0f, size, size, startColor, endColor, Shader.TileMode.CLAMP)
            }
            canvas.drawRect(0f, 0f, size, size, bgPaint)

            val decorLight = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(32, 255, 255, 255) }
            val decorDark = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(48, 0, 0, 0) }
            canvas.drawCircle(size * 0.84f, size * 0.16f, size * 0.34f, decorLight)
            canvas.drawCircle(size * 0.14f, size * 0.88f, size * 0.28f, decorDark)

            val label = Monogram.label(name)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                typeface = Typeface.create("sans-serif-black", Typeface.BOLD)
                textAlign = Paint.Align.CENTER
                textSize = size * if (label.length <= 2) 0.40f else 0.28f
            }
            val width = paint.measureText(label)
            val maxWidth = size * 0.80f
            if (width > maxWidth) paint.textSize *= maxWidth / width
            val y = size / 2f - (paint.descent() + paint.ascent()) / 2f
            canvas.drawText(label, size / 2f, y, paint)
            write(dir, key, file, encode(bitmap))
        }
    }

    private inline fun <T> withKeyLock(key: String, block: () -> T): T {
        val lock = keyLocks.computeIfAbsent(key) { Any() }
        return try {
            synchronized(lock) { block() }
        } finally {
            keyLocks.remove(key, lock)
        }
    }

    private fun write(dir: File, key: String, file: File, png: ByteArray): File {
        val tmp = File.createTempFile(key, ".tmp", dir)
        tmp.writeBytes(png)
        if (!tmp.renameTo(file)) {
            tmp.delete()
            if (!file.exists()) file.writeBytes(png)
        }
        return file
    }

    private fun download(src: String): ByteArray {
        var url = URL(src)
        repeat(5) {
            if (!isSafePublicUrl(url)) throw PermanentFailure("Blocked non-public artwork URL")
            val conn = url.openConnection() as HttpURLConnection
            try {
                conn.connectTimeout = 4_000
                conn.readTimeout = 5_500
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("User-Agent", RadioBrowserApi.USER_AGENT)
                conn.setRequestProperty("Accept", "image/webp,image/png,image/jpeg,image/svg+xml,image/*,*/*;q=0.8")
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: throw PermanentFailure("Redirect without location")
                    url = URL(url, location)
                    if (!isSafePublicUrl(url)) throw PermanentFailure("Blocked redirect to non-public URL")
                    return@repeat
                }
                if (code in 400..499 && code != 408 && code != 429) throw PermanentFailure("HTTP $code")
                if (code !in 200..299) throw IOException("HTTP $code")
                conn.inputStream.use { input ->
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > MAX_BYTES) throw PermanentFailure("Image too large")
                    }
                    return out.toByteArray()
                }
            } finally {
                conn.disconnect()
            }
        }
        throw PermanentFailure("Too many redirects")
    }

    private fun toPng(bytes: ByteArray): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return svgToPng(bytes)
        if (!isAcceptableLogoSize(bounds.outWidth, bounds.outHeight)) return null
        val sample = computeSampleSize(bounds.outWidth, bounds.outHeight, MAX_SIZE)
        val bitmap = BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        ) ?: return null
        return encode(onTile(bitmap, isVector = false))
    }

    private fun onTile(logo: Bitmap, isVector: Boolean): Bitmap {
        val size = MAX_SIZE.toFloat()
        val tile = Bitmap.createBitmap(MAX_SIZE, MAX_SIZE, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(tile)
        val inner = size * 0.86f
        val idealScale = minOf(inner / logo.width, inner / logo.height)
        val scale = if (isVector) idealScale else minOf(idealScale, MAX_RASTER_UPSCALE)
        val w = logo.width * scale
        val h = logo.height * scale
        val left = (size - w) / 2f
        val top = (size - h) / 2f

        if (maxOf(w, h) < inner * 0.82f) {
            // Medium-res touch icon (e.g. 180-256px): frame cleanly on a crisp card without over-stretching pixels
            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    0f, 0f, size, size,
                    Color.rgb(241, 245, 249),
                    Color.rgb(226, 232, 240),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawRect(0f, 0f, size, size, bgPaint)
            val pad = size * 0.055f
            val cardSide = (maxOf(w, h) + pad * 2f).coerceAtMost(size * 0.88f)
            val cardLeft = (size - cardSide) / 2f
            val cardRect = RectF(cardLeft, cardLeft, cardLeft + cardSide, cardLeft + cardSide)
            val corner = cardSide * 0.18f
            val cardFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
            val cardStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = size * 0.004f
                color = Color.argb(26, 15, 23, 42)
            }
            canvas.drawRoundRect(cardRect, corner, corner, cardFill)
            canvas.drawRoundRect(cardRect, corner, corner, cardStroke)
        } else {
            canvas.drawColor(Color.WHITE)
        }

        val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        canvas.drawBitmap(logo, null, RectF(left, top, left + w, top + h), drawPaint)
        logo.recycle()
        return tile
    }

    private fun encode(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream(64 * 1024)
        try {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        } finally {
            bitmap.recycle()
        }
        return out.toByteArray()
    }

    private fun svgToPng(bytes: ByteArray): ByteArray? {
        var bitmap: Bitmap? = null
        return try {
            val svg = SVG.getFromInputStream(bytes.inputStream())
            if (svg.documentViewBox == null && svg.documentWidth > 0 && svg.documentHeight > 0) {
                svg.setDocumentViewBox(0f, 0f, svg.documentWidth, svg.documentHeight)
            }
            svg.setDocumentWidth("100%")
            svg.setDocumentHeight("100%")
            val bmp = Bitmap.createBitmap(MAX_SIZE, MAX_SIZE, Bitmap.Config.ARGB_8888)
            bitmap = bmp
            svg.renderToCanvas(Canvas(bmp))
            bitmap = null
            encode(onTile(bmp, isVector = true))
        } catch (_: OutOfMemoryError) {
            bitmap?.recycle()
            System.gc()
            null
        } catch (_: Throwable) {
            bitmap?.recycle()
            null
        }
    }

    private class PermanentFailure(message: String) : IOException(message)

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    override fun getType(uri: Uri) = "image/png"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
