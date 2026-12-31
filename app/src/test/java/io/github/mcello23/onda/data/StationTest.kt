package io.github.mcello23.onda.data

import android.app.Application
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StationTest {

    @Test
    fun streamVariantDetectsHlsByFlagOrExtension() {
        assertTrue(StreamVariant("https://example.com/live", hls = 1).isHls)
        assertTrue(StreamVariant("https://example.com/live/stream.M3U8?token=1", hls = 0).isHls)
        assertFalse(StreamVariant("https://example.com/live.aac", codec = "AAC", bitrate = 128, hls = 0).isHls)
    }

    @Test
    fun stationComputedPropertiesFormatCleanly() {
        val station = Station(
            uuid = "onda-es-rockfm",
            name = "  Rock FM  ",
            urlResolved = " https://stream.example.com/rock.mp3 ",
            url = "https://fallback.example.com/rock.mp3",
            homepage = "https://www.rockfm.fm/live",
            country = "Spain",
            countrycode = "es",
            tags = " rock , classic rock , guitar ",
            codec = "MP3",
            bitrate = 128,
        )

        assertTrue(station.isCurated)
        assertFalse(station.isCustom)
        assertEquals("https://stream.example.com/rock.mp3", station.streamUrl)
        assertEquals("Rock FM", station.displayName)
        assertEquals("MP3 128k", station.qualityBadge)
        assertEquals("Spain · rock, classic rock · MP3 128k", station.subtitle)
        assertEquals("🇪🇸", station.flag)
        assertEquals("https://www.google.com/s2/favicons?domain=rockfm.fm&sz=256", station.fallbackLogoUrl)
    }

    @Test
    fun stationFallbacksHandleBlankAndUnknownValues() {
        val blank = Station(
            uuid = "custom-12345678",
            name = "   ",
            url = "https://stream.example.com/radio.aac",
            favicon = "https://upload.wikimedia.org/logo.png",
            codec = "UNKNOWN",
            bitrate = 0,
        )

        assertFalse(blank.isCurated)
        assertTrue(blank.isCustom)
        assertEquals("Estação sem nome", blank.displayName)
        assertEquals("https://stream.example.com/radio.aac", blank.streamUrl)
        assertEquals("", blank.qualityBadge)
        assertEquals("🌍", blank.flag)
        // Wikimedia hosts should be excluded from Google S2 favicon fallback
        assertEquals("", blank.fallbackLogoUrl)
    }

    @Test
    fun preferredVariantRespectsQualityAndNetwork() {
        val lowAac = StreamVariant("https://cdn.example.com/low.aac", codec = "AAC+", bitrate = 64)
        val carHdAac = StreamVariant("https://cdn.example.com/car-hd.aac", codec = "AAC", bitrate = 160)
        val highHls = StreamVariant("https://cdn.example.com/high.m3u8", codec = "AAC", bitrate = 320, hls = 1)
        val invalidProtocol = StreamVariant("rtsp://ignored.example.com/live", codec = "MP3", bitrate = 999)
        val invalidPlaylist = StreamVariant("https://cdn.example.com/listen.pls", codec = "MP3", bitrate = 128)

        val station = Station(
            uuid = "onda-test-1",
            name = "Multi Variant FM",
            urlResolved = lowAac.url,
            codec = lowAac.codec,
            bitrate = lowAac.bitrate,
            variants = listOf(lowAac, carHdAac, highHls, invalidProtocol, invalidPlaylist),
        )

        // Filters invalid protocols/legacy playlists and deduplicates URLs
        assertEquals(3, station.allStreamVariants().size)

        // Data Saver picks compact low-bitrate AAC+
        assertEquals(lowAac.url, station.preferredVariant(StreamQuality.DATA_SAVER, onWifi = true).url)
        assertEquals(lowAac.url, station.preferredVariant(StreamQuality.DATA_SAVER, onWifi = false).url)

        // Auto on cellular (car 4G/5G) avoids 64k and picks crisp HD audio (128k-320k)
        val autoCellular = station.preferredVariant(StreamQuality.AUTO, onWifi = false)
        assertTrue("Expected HD >=128k on Auto cellular, got ${autoCellular.bitrate}", autoCellular.bitrate >= 128)
        assertEquals(carHdAac.url, autoCellular.url)

        // Auto on Wi-Fi or High (even on cellular) picks maximum HD quality
        assertEquals(highHls.url, station.preferredVariant(StreamQuality.AUTO, onWifi = true).url)
        assertEquals(highHls.url, station.preferredVariant(StreamQuality.HIGH, onWifi = false).url)

        // When only 64k and 320k exist, Auto on cellular still chooses 320k HD over 64k
        val twoTierStation = station.copy(variants = listOf(lowAac, highHls))
        assertEquals(highHls.url, twoTierStation.preferredVariant(StreamQuality.AUTO, onWifi = false).url)
    }

    @Test
    fun normalizeStreamUrlFiltersLegacyPlaylistsFixesRevmaAndDetectsDash() {
        assertEquals("", Station.normalizeStreamUrl("https://example.com/listen.pls"))
        assertEquals("", Station.normalizeStreamUrl("http://example.com/stream.m3u?sid=1"))
        assertEquals("", Station.normalizeStreamUrl("https://example.com/bad url/stream.mp3"))
        assertEquals(
            "https://stream.rcs.revma.com/bn68enmp81uvv",
            Station.normalizeStreamUrl("https://stream.rcs.revma.com/bn68enmp81uvv.xspf"),
        )
        assertEquals(
            "https://example.com/live/master.m3u8?token=abc",
            Station.normalizeStreamUrl("https://example.com/live/master.m3u8?token=abc"),
        )

        val dashStation = Station(
            uuid = "onda-dash-1",
            name = "DASH HD Radio",
            urlResolved = "https://cdn.example.com/live/manifest.mpd",
            codec = "AAC",
            bitrate = 320,
        )
        val dashItem = dashStation.toMediaItem(Library.EXPLORE, StreamQuality.HIGH, onWifi = true)
        assertEquals(MimeTypes.APPLICATION_MPD, dashItem.localConfiguration?.mimeType)

        assertEquals(
            "https://cdn-profiles.tunein.com/s310300/images/logog.jpg?t=1",
            Station.upgradeLogoUrl("https://cdn-profiles.tunein.com/s310300/images/logoq.jpg?t=1"),
        )
        assertEquals(
            "https://cdn-radiotime-logos.tunein.com/s29699g.png",
            Station.upgradeLogoUrl("https://cdn-radiotime-logos.tunein.com/s29699q.png"),
        )
        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music/v4/a/b/cover.jpg/600x600bb.jpg",
            Station.upgradeLogoUrl("https://is1-ssl.mzstatic.com/image/thumb/Music/v4/a/b/cover.jpg/100x100bb.jpg"),
        )
        assertEquals(
            "https://www.google.com/s2/favicons?domain=onda.fm&sz=256",
            Station.upgradeLogoUrl("https://www.google.com/s2/favicons?domain=onda.fm&sz=64"),
        )
    }

    @Test
    fun toMediaItemPopulatesMetadataMimeTypeAndGroupTitle() {
        val station = Station(
            uuid = "onda-uk-bbc6",
            name = "BBC Radio 6 Music",
            urlResolved = "https://a.files.bbci.co.uk/media/live/manifesto/audio/simulcast/hls/uk/sbr_high/ak/bbc_6music.m3u8",
            country = "United Kingdom",
            countrycode = "GB",
            codec = "AAC",
            bitrate = 320,
            hls = 1,
        )

        val item = station.toMediaItem(
            category = Library.FAVORITES,
            quality = StreamQuality.HIGH,
            onWifi = true,
            groupTitle = "Favorites",
        )

        assertEquals("fav/onda-uk-bbc6", item.mediaId)
        assertEquals(MimeTypes.APPLICATION_M3U8, item.localConfiguration?.mimeType)
        assertEquals("BBC Radio 6 Music", item.mediaMetadata.title.toString())
        assertEquals(MediaMetadata.MEDIA_TYPE_RADIO_STATION, item.mediaMetadata.mediaType)
        assertEquals(true, item.mediaMetadata.isPlayable)
        assertEquals(false, item.mediaMetadata.isBrowsable)
        assertEquals(
            "Favorites",
            item.mediaMetadata.extras?.getString("android.media.browse.CONTENT_STYLE_GROUP_TITLE"),
        )
    }

    @Test
    fun countryFlagProducesRegionalIndicatorsOrGlobe() {
        assertEquals("🇧🇷", countryFlag("BR"))
        assertEquals("🇪🇸", countryFlag("es"))
        assertEquals("🇺🇸", countryFlag(" US "))
        assertEquals("🌍", countryFlag(""))
        assertEquals("🌍", countryFlag("USA"))
        assertEquals("🌍", countryFlag("12"))
    }

    @Test
    fun libraryIdHelpersRoundTripAndValidate() {
        val regionCat = Library.regionCategory("ES", "BR")
        assertEquals("cc:ES+BR", regionCat)
        assertEquals(listOf("ES", "BR"), Library.regionCodes(regionCat))

        assertEquals("genre:rock", Library.genreCategory("rock"))
        assertNotNull(Library.genreById("rock"))
        assertNull(Library.genreById("nonexistent"))

        val epMediaId = Library.podcastEpisodeMediaId("abc123")
        assertEquals("ep:abc123", epMediaId)
        assertTrue(Library.isPodcastEpisode(epMediaId))
        assertEquals("abc123", Library.parsePodcastEpisodeId(epMediaId))
        assertNull(Library.parse(epMediaId))

        val stationMediaId = Library.mediaId(Library.FAVORITES, "onda-br-89fm")
        assertEquals("fav/onda-br-89fm", stationMediaId)
        assertEquals(Library.FAVORITES to "onda-br-89fm", Library.parse(stationMediaId))

        assertNull(Library.parse("noslash"))
        assertNull(Library.parse("/leading"))
        assertNull(Library.parse("trailing/"))
    }
}
