package io.github.mcello23.onda.ui

import android.app.Application
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.memory.MemoryCache
import io.github.mcello23.onda.OndaApp
import io.github.mcello23.onda.data.Station
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = OndaApp::class)
class ArtworkResilienceTest {

    @Test
    fun stationAndPodcastCandidateUrlsAlwaysPreserveOriginalUrlBehindUpgraded600pxUrl() {
        val st = Station(
            uuid = "rb-tunein-1",
            name = "Radio Example",
            urlResolved = "https://stream.example.com/live.aac",
            favicon = "https://cdn-profiles.tunein.com/s12345/images/logoq.png",
            homepage = "https://radioexample.com",
        )
        val stationCandidates = buildArtworkCandidateUrls(
            primaryUpgraded = st.primaryLogoUrl,
            originalUrl = st.favicon,
            secondaryFallback = st.fallbackLogoUrl,
        )
        // Tries 600px logog.png first, then automatically falls back to original 145px logoq.png if logog 404s!
        assertEquals(
            listOf(
                "https://cdn-profiles.tunein.com/s12345/images/logog.png",
                "https://cdn-profiles.tunein.com/s12345/images/logoq.png",
                "https://www.google.com/s2/favicons?domain=radioexample.com&sz=256",
            ),
            stationCandidates,
        )

        val rawPodcastArt = "https://is1-ssl.mzstatic.com/image/thumb/Podcasts/v4/a/b/cover.png/100x100bb.jpg"
        val podcastCandidates = buildArtworkCandidateUrls(
            primaryUpgraded = Station.upgradeLogoUrl(rawPodcastArt),
            originalUrl = rawPodcastArt,
        )
        assertEquals(
            listOf(
                "https://is1-ssl.mzstatic.com/image/thumb/Podcasts/v4/a/b/cover.png/600x600bb.jpg",
                rawPodcastArt,
            ),
            podcastCandidates,
        )
    }

    @Test
    @Suppress("DEPRECATION")
    fun foregroundTrimMemoryDoesNotWipeActiveCoilThumbnailMemoryCache() {
        val app = ApplicationProvider.getApplicationContext<OndaApp>()
        val loader = Coil.imageLoader(app)
        val memCache = requireNotNull(loader.memoryCache)
        val key = MemoryCache.Key("test-radio-thumb")
        val bmp = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.CYAN) }
        memCache[key] = MemoryCache.Value(bmp)

        // Foreground TRIM_MEMORY_RUNNING_LOW and UI_HIDDEN (e.g. pulling down notification shade)
        // must NOT wipe loaded radio/podcast thumbnails out of memory!
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertNotNull("Thumbnail was wiped during TRIM_MEMORY_RUNNING_LOW", memCache[key])

        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertNotNull("Thumbnail was wiped during TRIM_MEMORY_UI_HIDDEN", memCache[key])
    }
}
