package io.github.mcello23.onda.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

/**
 * Resolves 600x600 HD album artwork for live radio songs broadcast via ICY or HLS ID3 metadata
 * using the public iTunes Search API, with strict noise filtering and bounded LRU caching.
 */
object SongArtworkResolver {
    private const val MAX_CACHE_ENTRIES = 100
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    private val NOISE_MARKERS = listOf(
        "commercial", "adwtag", "advert", "publicidad", "intervalo",
        "en directo", "ao vivo", "live stream", "www.", "http://", "https://",
        "tunein", "streamtheworld", "flumotion", "zeno.fm",
    )
    private val LEADING_PREFIX_REGEX = Regex(
        "^(?:now playing|playing|on air|no ar|tocando|en antena)[:\\s-]+",
        RegexOption.IGNORE_CASE,
    )
    private val BRACKET_NOISE_REGEX = Regex("\\s*(?:\\[[^]]*]|\\((?:official|radio edit|remaster|live|hd|lyric|audio)[^)]*\\))", RegexOption.IGNORE_CASE)
    private val SEPARATOR_REGEX = Regex("\\s+(?:-|–|—|/|\\|)\\s+")

    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val _liveArtwork = MutableStateFlow<Map<String, String>>(emptyMap())
    val liveArtwork: StateFlow<Map<String, String>> = _liveArtwork.asStateFlow()

    @Serializable
    private data class TrackSearchResponse(
        val results: List<TrackItem> = emptyList(),
    )

    @Serializable
    private data class TrackItem(
        val artistName: String = "",
        val trackName: String = "",
        val artworkUrl100: String = "",
        val artworkUrl60: String = "",
    )

    fun cached(rawSongTitle: String): String? {
        val key = cacheKey(rawSongTitle)
        if (key.isEmpty()) return null
        val hit = synchronized(cache) { cache[key] }
        return hit?.takeIf { it.isNotEmpty() }
    }

    fun trimMemory() {
        synchronized(cache) { cache.clear() }
        _liveArtwork.value = emptyMap()
    }

    suspend fun resolve(rawSongTitle: String, stationName: String = ""): String? = withContext(Dispatchers.IO) {
        val parsed = extractArtistAndTrack(rawSongTitle, stationName) ?: return@withContext null
        val key = cacheKey(rawSongTitle)
        synchronized(cache) { cache[key] }?.let { cachedVal ->
            return@withContext cachedVal.ifEmpty { null }
        }

        val query = "${parsed.first} ${parsed.second}".trim()
        val url = "https://itunes.apple.com/search?media=music&entity=song&limit=4&term=${URLEncoder.encode(query, "UTF-8")}"
        val resolved = runCatching {
            val body = NetworkClient.getText(url, connectTimeoutMs = 5_000L, readTimeoutMs = 6_000L)
            pickMatchingArtwork(body, parsed.first, parsed.second)
        }.getOrNull().orEmpty()

        synchronized(cache) {
            cache[key] = resolved
            _liveArtwork.value = cache.filterValues { it.isNotEmpty() }.toMap()
        }
        resolved.ifEmpty { null }
    }

    internal fun extractArtistAndTrack(rawSongTitle: String, stationName: String = ""): Pair<String, String>? {
        var cleaned = rawSongTitle.trim()
        if (cleaned.length < 5 || cleaned.length > 160) return null
        val lower = cleaned.lowercase(Locale.ROOT)
        if (stationName.isNotBlank() && lower == stationName.trim().lowercase(Locale.ROOT)) return null
        if (NOISE_MARKERS.any { lower.contains(it) }) return null

        cleaned = LEADING_PREFIX_REGEX.replace(cleaned, "").trim()
        cleaned = BRACKET_NOISE_REGEX.replace(cleaned, "").trim()

        val parts = SEPARATOR_REGEX.split(cleaned, limit = 2).map { it.trim().trim('"', '\'') }
        if (parts.size < 2) return null
        val artist = parts[0]
        val track = parts[1].substringBefore(" - ").trim()
        if (artist.length < 2 || track.length < 2) return null
        if (stationName.isNotBlank()) {
            val stNorm = normalizeTokens(stationName)
            if (stNorm.isNotEmpty() && (normalizeTokens(artist) == stNorm || normalizeTokens(track) == stNorm)) {
                return null
            }
        }
        return artist to track
    }

    internal fun pickMatchingArtwork(rawJson: String, expectedArtist: String, expectedTrack: String): String? {
        val resp = runCatching { json.decodeFromString<TrackSearchResponse>(rawJson) }.getOrNull() ?: return null
        val artistTokens = tokenSet(expectedArtist)
        val trackTokens = tokenSet(expectedTrack)
        if (artistTokens.isEmpty() || trackTokens.isEmpty()) return null

        val match = resp.results.firstOrNull { item ->
            val resArtist = tokenSet(item.artistName)
            val resTrack = tokenSet(item.trackName)
            val artistMatch = artistTokens.any { it in resArtist } ||
                normalizeTokens(item.artistName).contains(normalizeTokens(expectedArtist))
            val trackMatch = trackTokens.any { it in resTrack } ||
                normalizeTokens(item.trackName).contains(normalizeTokens(expectedTrack))
            artistMatch && trackMatch && (item.artworkUrl100.isNotBlank() || item.artworkUrl60.isNotBlank())
        } ?: return null

        val rawArt = match.artworkUrl100.ifBlank { match.artworkUrl60 }
        return Station.upgradeLogoUrl(rawArt).takeIf { it.startsWith("https://", ignoreCase = true) }
    }

    private fun cacheKey(raw: String): String = normalizeTokens(raw)

    private fun normalizeTokens(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()

    private fun tokenSet(s: String): Set<String> =
        normalizeTokens(s)
            .split(' ')
            .filter { it.length >= 2 }
            .toSet()
}
