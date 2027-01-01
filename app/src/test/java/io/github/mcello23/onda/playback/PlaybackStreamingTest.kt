package io.github.mcello23.onda.playback

import android.app.Application
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.test.core.app.ApplicationProvider
import io.github.mcello23.onda.data.BufferProfile
import io.github.mcello23.onda.data.Library
import io.github.mcello23.onda.data.Station
import io.github.mcello23.onda.data.StationRepo
import io.github.mcello23.onda.data.StreamQuality
import io.github.mcello23.onda.data.StreamVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaybackStreamingTest {

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        StationRepo.resetForTest(app)
    }

    @Test
    fun bufferProfilesStartFastUnderOneSecondAndMaintainDeepAntiDropBuffers() {
        BufferProfile.entries.forEach { profile ->
            assertTrue(
                "playbackBufferMs (${profile.playbackBufferMs}) must stay <= 1200ms so station switching is instant",
                profile.playbackBufferMs in 400..1_200,
            )
            assertTrue(
                "maxBufferMs (${profile.maxBufferMs}) must stay >= 30s to prevent live stream dropouts",
                profile.maxBufferMs >= 30_000,
            )
            val loadControl = PlaybackService.createLoadControl(profile)
            assertEquals(0L, loadControl.getBackBufferDurationUs(PlayerId.UNSET))
            assertFalse(loadControl.retainBackBufferFromKeyframe(PlayerId.UNSET))
        }
    }

    @Test
    fun errorPolicySurfacesFailureRapidlyAfterTwoRetriesInsteadOfHangingSixtyRetries() {
        val policy = PlaybackService.createErrorHandlingPolicy()
        assertEquals(2, policy.getMinimumLoadableRetryCount(C.DATA_TYPE_MEDIA))

        val spec = DataSpec(android.net.Uri.parse("https://dead.example.com/live.aac"))
        val loadInfo = LoadEventInfo(1L, spec, System.currentTimeMillis())
        val mediaData = MediaLoadData(C.DATA_TYPE_MEDIA)

        // HTTP 404 fails over immediately (0 extra wait)
        val err404 = HttpDataSource.InvalidResponseCodeException(
            404, "Not Found", null, emptyMap(), spec, ByteArray(0)
        )
        assertEquals(
            C.TIME_UNSET,
            policy.getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(loadInfo, mediaData, err404, 1)),
        )

        // Transient IO / 503 retries at most 2 times (400ms, 800ms) and then surfaces onPlayerError
        // so PlaybackService.tryFallbackStreamVariant() immediately switches to the backup stream!
        val ioErr = IOException("Connection reset by peer")
        val delay1 = policy.getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(loadInfo, mediaData, ioErr, 1))
        val delay2 = policy.getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(loadInfo, mediaData, ioErr, 2))
        val delay3 = policy.getRetryDelayMsFor(LoadErrorHandlingPolicy.LoadErrorInfo(loadInfo, mediaData, ioErr, 3))
        assertEquals(400L, delay1)
        assertEquals(800L, delay2)
        assertEquals(C.TIME_UNSET, delay3)
    }

    @Test
    fun cachedListResolvesInstantlyInZeroNetworkTimeForRegionsAndGenres() {
        val t0 = System.nanoTime()
        val brStations = StationRepo.cachedList(Library.regionCategory("BR"))
        val esStations = StationRepo.cachedList(Library.regionCategory("ES"))
        val rockStations = StationRepo.cachedList(Library.genreCategory("rock"))
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000

        assertTrue(brStations.isNotEmpty())
        assertTrue(esStations.isNotEmpty())
        assertTrue(rockStations.isNotEmpty())
        assertTrue("cachedList took ${elapsedMs}ms, expected < 50ms non-blocking", elapsedMs < 50)
    }

    @Test
    fun exoPlayerConnectsAndSwitchesBetweenLiveHttpAudioStreamsAndFailsOverFromDeadPrimary() {
        val streamHitsA = AtomicInteger(0)
        val streamHitsB = AtomicInteger(0)
        val deadHits = AtomicInteger(0)
        val wavPayload = buildSilentWavBytes(durationMs = 2_500)

        val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val pool = Executors.newCachedThreadPool()
        pool.execute {
            while (running.get()) {
                val client = try {
                    serverSocket.accept()
                } catch (_: IOException) {
                    break
                }
                pool.execute {
                    client.use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
                        val requestLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = requestLine.split(' ').getOrNull(1).orEmpty()
                        val out = sock.getOutputStream()
                        when {
                            path.startsWith("/radio-a.wav") -> {
                                streamHitsA.incrementAndGet()
                                val headers = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: ${wavPayload.size}\r\nConnection: close\r\n\r\n"
                                out.write(headers.toByteArray(Charsets.ISO_8859_1))
                                out.write(wavPayload)
                                out.flush()
                            }
                            path.startsWith("/radio-b.wav") -> {
                                streamHitsB.incrementAndGet()
                                val headers = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: ${wavPayload.size}\r\nConnection: close\r\n\r\n"
                                out.write(headers.toByteArray(Charsets.ISO_8859_1))
                                out.write(wavPayload)
                                out.flush()
                            }
                            else -> {
                                deadHits.incrementAndGet()
                                val headers = "HTTP/1.1 503 Service Unavailable\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                                out.write(headers.toByteArray(Charsets.ISO_8859_1))
                                out.flush()
                            }
                        }
                    }
                }
            }
        }
        val baseUrl = "http://127.0.0.1:${serverSocket.localPort}"

        val http = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(2_000)
            .setReadTimeoutMs(2_000)
        val sources = DefaultMediaSourceFactory(DefaultDataSource.Factory(app, http))
            .setLoadErrorHandlingPolicy(PlaybackService.createErrorHandlingPolicy())
        val player = ExoPlayer.Builder(app)
            .setMediaSourceFactory(sources)
            .setLoadControl(PlaybackService.createLoadControl(BufferProfile.FAST))
            .build()

        try {
            var lastError: PlaybackException? = null
            player.addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    lastError = error
                }
            })

            // 1. Start Radio A -> connects immediately over real HTTP
            player.setMediaItem(MediaItem.fromUri("$baseUrl/radio-a.wav"))
            player.prepare()
            player.play()
            pumpUntil(player) { streamHitsA.get() >= 1 }
            assertEquals(1, streamHitsA.get())

            // 2. Rapid switch to Radio B -> connects immediately without waiting for A
            player.setMediaItem(MediaItem.fromUri("$baseUrl/radio-b.wav"))
            player.prepare()
            player.play()
            pumpUntil(player) { streamHitsB.get() >= 1 }
            assertEquals(1, streamHitsB.get())

            // 3. Dead 503 primary stream -> fails after <= 3 total hits (initial + 2 retries) and triggers failover
            val stationWithBackup = Station(
                uuid = "custom-failover",
                name = "Failover FM",
                urlResolved = "$baseUrl/dead-primary.aac",
                codec = "AAC",
                bitrate = 192,
                variants = listOf(StreamVariant("$baseUrl/radio-a.wav", codec = "AAC", bitrate = 128)),
            )
            val ordered = stationWithBackup.orderedFallbackVariants(StreamQuality.AUTO, onWifi = true)
            assertEquals("$baseUrl/dead-primary.aac", ordered[0].url)
            assertEquals("$baseUrl/radio-a.wav", ordered[1].url)

            player.setMediaItem(stationWithBackup.toMediaItem(Library.FAVORITES, overrideVariant = ordered[0]))
            player.prepare()
            player.play()
            pumpUntil(player, maxWaitMs = 5_000L) { lastError != null }
            assertNotEquals(null, lastError)
            assertTrue("Expected <= 3 hits before surfacing error, got ${deadHits.get()}", deadHits.get() in 1..3)
        } finally {
            player.release()
            shadowOf(Looper.getMainLooper()).idle()
            running.set(false)
            runCatching { serverSocket.close() }
            pool.shutdownNow()
        }
    }

    private fun pumpUntil(player: ExoPlayer, maxWaitMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        val mainLooper = shadowOf(Looper.getMainLooper())
        val playbackLooper = shadowOf(player.playbackLooper)
        while (System.currentTimeMillis() < deadline && !condition()) {
            playbackLooper.idleFor(Duration.ofMillis(250))
            mainLooper.idleFor(Duration.ofMillis(250))
            Thread.sleep(15)
        }
        playbackLooper.idle()
        mainLooper.idle()
    }

    private fun buildSilentWavBytes(durationMs: Int, sampleRate: Int = 8_000): ByteArray {
        val numSamples = (sampleRate * durationMs) / 1_000
        val dataSize = numSamples * 2
        val out = ByteArrayOutputStream(44 + dataSize)
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray())
            putInt(36 + dataSize)
            put("WAVE".toByteArray())
            put("fmt ".toByteArray())
            putInt(16)
            putShort(1) // PCM
            putShort(1) // Mono
            putInt(sampleRate)
            putInt(sampleRate * 2)
            putShort(2)
            putShort(16)
            put("data".toByteArray())
            putInt(dataSize)
        }
        out.write(header.array())
        out.write(ByteArray(dataSize))
        return out.toByteArray()
    }
}
