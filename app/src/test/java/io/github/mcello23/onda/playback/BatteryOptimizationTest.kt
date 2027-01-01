package io.github.mcello23.onda.playback

import android.app.Application
import android.content.ComponentName
import android.os.Binder
import android.os.Looper
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.core.app.ApplicationProvider
import io.github.mcello23.onda.R
import io.github.mcello23.onda.data.AppSettingsStore
import io.github.mcello23.onda.data.BufferProfile
import io.github.mcello23.onda.data.PodcastRepo
import io.github.mcello23.onda.data.StationRepo
import io.github.mcello23.onda.ui.AnimatedEqualizerBars
import io.github.mcello23.onda.ui.MainViewModel
import io.github.mcello23.onda.ui.OndaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser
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
class BatteryOptimizationTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).setComponentNameAndServiceForBindService(
            ComponentName(app, PlaybackService::class.java),
            Binder(),
        )
        PodcastRepo.resetForTest(app)
        StationRepo.resetForTest(app)
    }

    @Test
    fun liveRadioPauseSeversHlsPollingAndHttpSocketsImmediatelyWhileKeepingMediaItemForOneTapResume() {
        // Podcasts keep buffered state on pause; live radio immediately transitions to STATE_IDLE
        assertFalse(PlaybackService.shouldStopLiveStreamOnPause(isPodcast = true, playWhenReady = false, playbackState = Player.STATE_READY))
        assertFalse(PlaybackService.shouldStopLiveStreamOnPause(isPodcast = false, playWhenReady = true, playbackState = Player.STATE_READY))
        assertFalse(PlaybackService.shouldStopLiveStreamOnPause(isPodcast = false, playWhenReady = false, playbackState = Player.STATE_IDLE))
        assertTrue(PlaybackService.shouldStopLiveStreamOnPause(isPodcast = false, playWhenReady = false, playbackState = Player.STATE_READY))
        assertTrue(PlaybackService.shouldStopLiveStreamOnPause(isPodcast = false, playWhenReady = false, playbackState = Player.STATE_BUFFERING))

        val playlistHits = AtomicInteger(0)
        val wavPayload = buildSilentWavBytes(durationMs = 2_000)

        val serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val pool = Executors.newCachedThreadPool()
        val port = serverSocket.localPort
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
                        val reqLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                        }
                        val path = reqLine.split(' ').getOrNull(1).orEmpty()
                        val out = sock.getOutputStream()
                        if (path.startsWith("/live.m3u8")) {
                            val seq = playlistHits.incrementAndGet()
                            val m3u8 = """
                                #EXTM3U
                                #EXT-X-VERSION:3
                                #EXT-X-TARGETDURATION:2
                                #EXT-X-MEDIA-SEQUENCE:$seq
                                #EXTINF:2.0,
                                http://127.0.0.1:$port/seg.wav
                            """.trimIndent() + "\n"
                            val body = m3u8.toByteArray(Charsets.UTF_8)
                            val hdr = "HTTP/1.1 200 OK\r\nContent-Type: application/vnd.apple.mpegurl\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n"
                            out.write(hdr.toByteArray(Charsets.ISO_8859_1))
                            out.write(body)
                            out.flush()
                        } else {
                            val hdr = "HTTP/1.1 200 OK\r\nContent-Type: audio/wav\r\nContent-Length: ${wavPayload.size}\r\nConnection: close\r\n\r\n"
                            out.write(hdr.toByteArray(Charsets.ISO_8859_1))
                            out.write(wavPayload)
                            out.flush()
                        }
                    }
                }
            }
        }

        val http = DefaultHttpDataSource.Factory().setConnectTimeoutMs(2_000).setReadTimeoutMs(2_000)
        val player = ExoPlayer.Builder(app)
            .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(app, http)))
            .setLoadControl(PlaybackService.createLoadControl(BufferProfile.FAST))
            .build()

        try {
            player.addListener(object : Player.Listener {
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    if (PlaybackService.shouldStopLiveStreamOnPause(isPodcast = false, playWhenReady, player.playbackState)) {
                        player.stop()
                    }
                }
            })

            player.setMediaItem(MediaItem.fromUri("http://127.0.0.1:$port/live.m3u8"))
            player.prepare()
            player.play()
            pumpPlayer(player) { playlistHits.get() >= 1 }

            // Simulate user pressing Stop ("Parar") or Spotify stealing audio focus
            player.pause()
            pumpOnce(player)
            assertEquals(Player.STATE_IDLE, player.playbackState)
            assertFalse(player.playWhenReady)
            assertNotNull("currentMediaItem must remain intact for 1-tap resume", player.currentMediaItem)

            val hitsAtPause = playlistHits.get()
            // Advance 10 virtual seconds while paused in background -> zero background HLS manifest polls!
            repeat(10) {
                shadowOf(player.playbackLooper).idleFor(Duration.ofSeconds(1))
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
                Thread.sleep(10)
            }
            assertEquals("Paused live radio must make 0 background HLS polls", hitsAtPause, playlistHits.get())

            // One-tap resume reconnects cleanly
            player.prepare()
            player.play()
            pumpPlayer(player) { playlistHits.get() > hitsAtPause }
            assertTrue(playlistHits.get() > hitsAtPause)
        } finally {
            player.release()
            shadowOf(Looper.getMainLooper()).idle()
            running.set(false)
            runCatching { serverSocket.close() }
            pool.shutdownNow()
        }
    }

    @Test
    fun audioFxManagerHoldsZeroHardwareDspEffectsWhenPausedOrDisabled() {
        val fx = AudioFxManager()
        fx.attach(audioSessionId = 42)
        // Attached while idle/paused -> zero active hardware DSP handles in audioserver
        assertFalse(fx.hasActiveHardwareEffects)

        AppSettingsStore.update { it.copy(normalizeVolume = false, eqEnabled = false) }
        fx.setPlaybackActive(true)
        assertFalse(fx.hasActiveHardwareEffects)

        fx.setPlaybackActive(false)
        assertFalse(fx.hasActiveHardwareEffects)

        fx.release()
        assertFalse(fx.hasActiveHardwareEffects)
    }

    @Test
    fun mainViewModelUnbindsMediaControllerOnBackgroundStopAndRebindsOnForegroundStart() {
        val vm = MainViewModel(app)
        try {
            // Lazy before ON_START so PlaybackService never spins up until UI enters foreground
            assertFalse("Controller must not bind before ON_START", vm.isControllerBound)

            vm.onAppStarted()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Expected controller bound on ON_START", vm.isControllerBound)

            // App moves to background (e.g. user switches to Spotify or locks screen)
            vm.onAppStopped()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("MediaController must unbind on ON_STOP so idle PlaybackService can stopSelf()", vm.isControllerBound)

            // App returns to foreground
            vm.onAppStarted()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("MediaController must rebind immediately on ON_START", vm.isControllerBound)
        } finally {
            vm.onAppStopped()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @Test
    fun homeScreenWidgetsHaveZeroPeriodicAlarmWakeups() {
        listOf(R.xml.onda_widget_info, R.xml.onda_widget_compact_info).forEach { xmlRes ->
            var foundUpdatePeriod: Int? = null
            app.resources.getXml(xmlRes).use { parser ->
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && parser.name == "appwidget-provider") {
                        for (i in 0 until parser.attributeCount) {
                            if (parser.getAttributeName(i) == "updatePeriodMillis") {
                                foundUpdatePeriod = parser.getAttributeIntValue(i, -1)
                            }
                        }
                    }
                    event = parser.next()
                }
            }
            assertEquals(
                "Widget resource $xmlRes must set updatePeriodMillis=0 so AlarmManager never wakes Onda every 30m in background",
                0,
                foundUpdatePeriod,
            )
        }
    }

    @Test
    fun animatedEqualizerBarsRunsStrictlyInCanvasDrawPhaseWithZeroPerFrameRecompositions() {
        composeRule.mainClock.autoAdvance = false
        var parentRecompositions = 0

        composeRule.setContent {
            OndaTheme(settings = AppSettingsStore.current) {
                SideEffect { parentRecompositions++ }
                AnimatedEqualizerBars(playing = true)
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        val baselineRecompositions = parentRecompositions

        // Advance 30 animation frames (3 full seconds) -> Canvas draw-only phase must cause 0 recompositions!
        repeat(30) {
            composeRule.mainClock.advanceTimeBy(100L)
        }
        assertEquals(
            "AnimatedEqualizerBars must animate in Canvas draw phase without triggering Compose recompositions",
            baselineRecompositions,
            parentRecompositions,
        )
    }

    private fun pumpOnce(player: ExoPlayer) {
        shadowOf(player.playbackLooper).idle()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun pumpPlayer(player: ExoPlayer, maxWaitMs: Long = 3_000L, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + maxWaitMs
        val mainLooper = shadowOf(Looper.getMainLooper())
        val playbackLooper = shadowOf(player.playbackLooper)
        while (System.currentTimeMillis() < deadline && !condition()) {
            playbackLooper.idleFor(Duration.ofMillis(200))
            mainLooper.idleFor(Duration.ofMillis(200))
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
            putShort(1)
            putShort(1)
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
