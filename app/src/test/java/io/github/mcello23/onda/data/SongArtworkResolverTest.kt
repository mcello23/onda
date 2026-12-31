package io.github.mcello23.onda.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SongArtworkResolverTest {

    @Test
    fun extractArtistAndTrackParsesCleanMetadataAndFiltersRadioNoise() {
        assertEquals(
            "Queen" to "Bohemian Rhapsody",
            SongArtworkResolver.extractArtistAndTrack("NOW PLAYING: Queen - Bohemian Rhapsody (Remastered 2011) [HD]", "Rock FM"),
        )
        assertEquals(
            "Coldplay" to "Yellow",
            SongArtworkResolver.extractArtistAndTrack("Coldplay – Yellow", "LOS40"),
        )

        // Filters station name, commercials, URLs, and non-song announcements
        assertNull(SongArtworkResolver.extractArtistAndTrack("Rock FM", "Rock FM"))
        assertNull(SongArtworkResolver.extractArtistAndTrack("Rock FM - La mejor música", "Rock FM"))
        assertNull(SongArtworkResolver.extractArtistAndTrack("ADWTAG - Commercial Break", "LOS40"))
        assertNull(SongArtworkResolver.extractArtistAndTrack("Listen live at www.rockfm.fm", "Rock FM"))
        assertNull(SongArtworkResolver.extractArtistAndTrack("Noticias de las 14h", "Cadena SER"))
    }

    @Test
    fun pickMatchingArtworkUpgradesTo600PxAndRejectsMismatchedResults() {
        val sampleJson = """
            {
              "resultCount": 2,
              "results": [
                {
                  "artistName": "Unrelated Artist",
                  "trackName": "Different Song",
                  "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/Music115/v4/aa/bb/cc/wrong.jpg/100x100bb.jpg"
                },
                {
                  "artistName": "Queen",
                  "trackName": "Bohemian Rhapsody",
                  "artworkUrl100": "https://is1-ssl.mzstatic.com/image/thumb/Music115/v4/11/22/33/queen.jpg/100x100bb.jpg"
                }
              ]
            }
        """.trimIndent()

        assertEquals(
            "https://is1-ssl.mzstatic.com/image/thumb/Music115/v4/11/22/33/queen.jpg/600x600bb.jpg",
            SongArtworkResolver.pickMatchingArtwork(sampleJson, "Queen", "Bohemian Rhapsody"),
        )

        // Returns null rather than wrong cover when track is not among results
        assertNull(
            SongArtworkResolver.pickMatchingArtwork(sampleJson, "Pink Floyd", "Comfortably Numb"),
        )
    }
}
