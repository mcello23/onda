package io.github.mcello23.onda.data

import android.net.Uri
import androidx.compose.runtime.Immutable
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import io.github.mcello23.onda.playback.ArtworkProvider
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import java.net.URI
import java.util.Locale

@Immutable
@Serializable
data class StreamVariant(
    val url: String,
    val codec: String = "",
    val bitrate: Int = 0,
    val hls: Int = 0,
) {
    val isHls: Boolean get() = hls == 1 || url.contains(".m3u8", ignoreCase = true)
    val isDash: Boolean get() = url.contains(".mpd", ignoreCase = true)
}

@Immutable
@Serializable
data class Station(
    @SerialName("stationuuid") val uuid: String,
    val name: String,
    @SerialName("url_resolved") val urlResolved: String = "",
    val url: String = "",
    val favicon: String = "",
    val homepage: String = "",
    val country: String = "",
    val countrycode: String = "",
    val tags: String = "",
    val codec: String = "",
    val bitrate: Int = 0,
    val hls: Int = 0,
    val variants: List<StreamVariant> = emptyList(),
) {
    companion object {
        const val CURATED_PREFIX = "onda-"
        const val CUSTOM_PREFIX = "custom-"

        private val UNSUPPORTED_PLAYLIST_REGEX = Regex(
            "\\.(pls|asx|ram|smil|wax|wvx|m3u)(\\?.*)?$",
            RegexOption.IGNORE_CASE,
        )
        private val TUNEIN_PROFILE_SMALL_REGEX = Regex(
            "(cdn-profiles\\.tunein\\.com/s\\d+/images/)logo[qsd](\\.(?:jpg|jpeg|png|webp))",
            RegexOption.IGNORE_CASE,
        )
        private val TUNEIN_RADIOTIME_SMALL_REGEX = Regex(
            "(cdn-radiotime-logos\\.tunein\\.com/s\\d+)[qsd](\\.(?:png|jpg|jpeg))",
            RegexOption.IGNORE_CASE,
        )
        private val MZSTATIC_SMALL_REGEX = Regex(
            "(mzstatic\\.com/image/thumb/.+/)\\d{2,3}x\\d{2,3}bb(\\.(?:jpg|jpeg|png|webp))",
            RegexOption.IGNORE_CASE,
        )
        private val GOOGLE_S2_SZ_REGEX = Regex("([?&]sz=)(?:16|32|48|64|96|128)\\b", RegexOption.IGNORE_CASE)

        fun normalizeStreamUrl(raw: String): String {
            var u = raw.trim()
            if (u.isEmpty() || u.any { it.isWhitespace() }) return ""
            if (!u.startsWith("http://", ignoreCase = true) && !u.startsWith("https://", ignoreCase = true)) {
                return ""
            }
            // Revma streams sometimes expose an .xspf suffix while the base URL is the direct audio stream
            if (u.contains("revma.com/", ignoreCase = true) && u.endsWith(".xspf", ignoreCase = true)) {
                u = u.dropLast(5)
            }
            if (u.endsWith(".xspf", ignoreCase = true) || UNSUPPORTED_PLAYLIST_REGEX.containsMatchIn(u)) {
                return ""
            }
            return u
        }

        /**
         * Upgrades known low-resolution CDN thumbnail URLs (TuneIn 75-145px logoq/logos,
         * Apple mzstatic 100x100bb, Google S2 small favicons) to their 256-600px HD counterparts.
         */
        fun upgradeLogoUrl(raw: String): String {
            var u = raw.trim()
            if (u.isEmpty()) return ""
            u = TUNEIN_PROFILE_SMALL_REGEX.replace(u) { "${it.groupValues[1]}logog${it.groupValues[2]}" }
            u = TUNEIN_RADIOTIME_SMALL_REGEX.replace(u) { "${it.groupValues[1]}g${it.groupValues[2]}" }
            u = MZSTATIC_SMALL_REGEX.replace(u) { "${it.groupValues[1]}600x600bb${it.groupValues[2]}" }
            if (u.contains("google.com/s2/favicons", ignoreCase = true)) {
                u = GOOGLE_S2_SZ_REGEX.replace(u) { "${it.groupValues[1]}256" }
            }
            return u
        }

        internal fun hdScore(v: StreamVariant, onWifi: Boolean): Int {
            val codecBonus = when {
                v.codec.contains("AAC", ignoreCase = true) || v.codec.contains("OPUS", ignoreCase = true) -> 28
                v.codec.contains("FLAC", ignoreCase = true) -> if (onWifi) 32 else -15
                v.codec.contains("OGG", ignoreCase = true) -> 18
                v.codec.contains("MP3", ignoreCase = true) -> 10
                else -> 0
            }
            val hlsBonus = if (v.isHls || v.isDash) 22 else 0
            val httpsBonus = if (v.url.startsWith("https://", ignoreCase = true)) 8 else 0
            val br = v.bitrate
            val bitrateScore = if (onWifi) {
                when {
                    br >= 128 -> 200 + br.coerceAtMost(360)
                    br in 96..127 -> 140 + br
                    br == 0 -> if (v.isHls || v.isDash) 290 else 190
                    br in 65..95 -> 70 + br
                    else -> -160 + br // Strongly avoid <= 64k muffled streams when HD exists
                }
            } else {
                // Driving on 4G/5G cellular: prioritize crisp 128k-256k HD sweet spot, fall back to >256k HD before <128k, and strongly avoid <=64k
                when {
                    br in 128..256 -> 340 + (br / 4)
                    br > 256 -> 280 + (br.coerceAtMost(320) / 8)
                    br == 0 -> if (v.isHls || v.isDash) 300 else 210
                    br in 96..127 -> 190 + (br / 2)
                    br in 65..95 -> 100 + (br / 2)
                    else -> -180 + br
                }
            }
            return bitrateScore + codecBonus + hlsBonus + httpsBonus
        }
    }

    val isCurated: Boolean get() = uuid.startsWith(CURATED_PREFIX)
    val isCustom: Boolean get() = uuid.startsWith(CUSTOM_PREFIX)

    @Transient
    val streamUrl: String = normalizeStreamUrl(urlResolved)
        .ifBlank { normalizeStreamUrl(url) }
        .ifBlank { urlResolved.ifBlank { url }.trim() }

    @Transient
    val displayName: String = name.trim().ifBlank { "Estação sem nome" }

    @Transient
    val qualityBadge: String = run {
        val c = codec.takeIf { it.isNotBlank() && !it.equals("UNKNOWN", ignoreCase = true) }
        val b = bitrate.takeIf { it > 0 }?.let { "${it}k" }
        listOfNotNull(c, b).joinToString(" ")
    }

    @Transient
    val isHdQuality: Boolean = bitrate >= 128 || hls == 1 ||
        codec.contains("FLAC", ignoreCase = true) ||
        variants.any { it.bitrate >= 128 || it.isHls }

    @Transient
    val primaryGenreTag: String = tags.split(',')
        .firstOrNull { it.isNotBlank() }
        ?.trim()
        .orEmpty()

    @Transient
    val subtitle: String = run {
        val genre = tags.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(2).joinToString(", ")
        listOf(country, genre, qualityBadge).filter { it.isNotBlank() }.joinToString(" · ")
    }

    @Transient
    val flag: String = countryFlag(countrycode)

    @Transient
    val primaryLogoUrl: String = upgradeLogoUrl(favicon)

    /**
     * Secondary logo URL derived from the station's homepage (via Google S2 high-res favicon service).
     * ArtworkProvider rejects responses < 128px so tiny 16-64px favicons fall back to crisp Monograms.
     */
    @Transient
    val fallbackLogoUrl: String = run {
        val host = extractHost(homepage).ifBlank { extractHost(favicon) }
        if (host.isBlank() ||
            host.contains("wikimedia.org") ||
            host.contains("streamtheworld") ||
            host.contains("clearbit.com") ||
            host.contains("gstatic.com")
        ) {
            ""
        } else {
            "https://www.google.com/s2/favicons?domain=${Uri.encode(host)}&sz=256"
        }
    }

    fun allStreamVariants(): List<StreamVariant> {
        val primaryUrl = normalizeStreamUrl(urlResolved).ifBlank { normalizeStreamUrl(url) }
        val primary = if (primaryUrl.isNotBlank()) listOf(StreamVariant(primaryUrl, codec, bitrate, hls)) else emptyList()
        val normalizedExtras = variants.mapNotNull { v ->
            val clean = normalizeStreamUrl(v.url)
            if (clean.isBlank()) null else v.copy(url = clean)
        }
        return (primary + normalizedExtras).distinctBy { it.url }
    }

    fun preferredVariant(quality: StreamQuality, onWifi: Boolean): StreamVariant {
        val all = allStreamVariants()
        if (all.size <= 1) return all.firstOrNull() ?: StreamVariant(streamUrl, codec, bitrate, hls)
        return when (quality) {
            StreamQuality.DATA_SAVER -> {
                all.minByOrNull { v ->
                    val aacBonus = if (v.codec.contains("AAC", ignoreCase = true)) -30 else 0
                    val br = if (v.bitrate > 0) v.bitrate else 128
                    br + aacBonus
                } ?: all.first()
            }
            StreamQuality.HIGH -> all.maxByOrNull { hdScore(it, onWifi = true) } ?: all.first()
            StreamQuality.AUTO -> all.maxByOrNull { hdScore(it, onWifi = onWifi) } ?: all.first()
        }
    }

    fun orderedFallbackVariants(quality: StreamQuality, onWifi: Boolean): List<StreamVariant> {
        val all = allStreamVariants()
        if (all.size <= 1) return all
        val preferred = preferredVariant(quality, onWifi)
        val rest = all.filterNot { it.url == preferred.url }
        val sortedRest = when (quality) {
            StreamQuality.DATA_SAVER -> rest.sortedBy { if (it.bitrate > 0) it.bitrate else 128 }
            StreamQuality.HIGH -> rest.sortedByDescending { hdScore(it, onWifi = true) }
            StreamQuality.AUTO -> rest.sortedByDescending { hdScore(it, onWifi = onWifi) }
        }
        return listOf(preferred) + sortedRest
    }

    fun toMediaItem(
        category: String,
        quality: StreamQuality = AppSettingsStore.current.streamQuality,
        onWifi: Boolean = true,
        overrideVariant: StreamVariant? = null,
        groupTitle: String? = null,
    ): MediaItem {
        val variant = overrideVariant ?: preferredVariant(quality, onWifi)
        val uri = variant.url.ifBlank { streamUrl }
        val mimeType = when {
            variant.isHls -> MimeTypes.APPLICATION_M3U8
            variant.isDash -> MimeTypes.APPLICATION_MPD
            else -> null
        }
        val qLabel = listOfNotNull(
            variant.codec.takeIf { it.isNotBlank() && !it.equals("UNKNOWN", ignoreCase = true) },
            variant.bitrate.takeIf { it > 0 }?.let { "${it}k" }
        ).joinToString(" ").ifBlank { qualityBadge }
        val sub = listOf(country, qLabel).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { subtitle }

        val secondaryArt = favicon.trim().takeIf { it.isNotBlank() && it != primaryLogoUrl } ?: fallbackLogoUrl
        val metaBuilder = MediaMetadata.Builder()
            .setTitle(displayName)
            .setArtist(sub)
            .setSubtitle(sub)
            .setStation(displayName)
            .setArtworkUri(ArtworkProvider.uriFor(primaryLogoUrl, displayName, secondaryArt))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
        if (!groupTitle.isNullOrBlank()) {
            metaBuilder.setExtras(android.os.Bundle().apply {
                putString("android.media.browse.CONTENT_STYLE_GROUP_TITLE", groupTitle)
            })
        }

        return MediaItem.Builder()
            .setMediaId(Library.mediaId(category, uuid))
            .setUri(uri)
            .setMimeType(mimeType)
            .setMediaMetadata(metaBuilder.build())
            .build()
    }
}

@Immutable
@Serializable
data class CountryInfo(
    val name: String = "",
    @SerialName("iso_3166_1") val code: String = "",
    val stationcount: Int = 0,
) {
    @Transient
    val flag: String = countryFlag(code)
}

@Immutable
@Serializable
data class SongHistoryEntry(
    val id: String,
    val songTitle: String,
    val stationName: String,
    val stationUuid: String,
    val timestampMs: Long,
    val artworkUrl: String = "",
)

@Immutable
data class Region(val code: String, val labelPt: String, val labelEn: String) {
    val flag: String = countryFlag(code)
    fun label(lang: AppLanguage): String = if (lang == AppLanguage.EN) labelEn else labelPt
}

@Immutable
data class GenreInfo(
    val id: String,
    val tag: String,
    val labelPt: String,
    val labelEn: String,
    val colorStart: Long,
    val colorEnd: Long,
    val matchTerms: List<String> = listOf(tag),
) {
    fun label(lang: AppLanguage): String = if (lang == AppLanguage.EN) labelEn else labelPt
}

fun countryFlag(isoCode: String): String {
    val clean = isoCode.trim().uppercase(Locale.ROOT)
    if (clean.length != 2 || !clean[0].isLetter() || !clean[1].isLetter()) return "🌍"
    val first = Character.toChars(0x1F1E6 + (clean[0] - 'A'))
    val second = Character.toChars(0x1F1E6 + (clean[1] - 'A'))
    return String(first) + String(second)
}

private fun extractHost(raw: String): String {
    if (raw.isBlank()) return ""
    return runCatching { URI(raw.trim()).host?.removePrefix("www.").orEmpty() }.getOrDefault("")
}

object Library {
    const val ROOT = "root"
    const val FAVORITES = "fav"
    const val EXPLORE = "explore"
    const val RECENT = "rec"
    const val SEARCH = "search"
    const val PODCASTS = "pod"
    const val PODCAST_SHOW_PREFIX = "podshow:"
    const val GENRES_ROOT = "genres"
    const val REGION_PREFIX = "cc:"
    const val GENRE_PREFIX = "genre:"
    const val PODCAST_EP_PREFIX = "ep:"

    val REGIONS = listOf(
        Region("ES", "Espanha", "Spain"),
        Region("BR", "Brasil", "Brazil"),
        Region("PT", "Portugal", "Portugal"),
        Region("US", "EUA", "USA"),
        Region("GB", "Reino Unido", "UK"),
        Region("FR", "França", "France"),
        Region("DE", "Alemanha", "Germany"),
        Region("IT", "Itália", "Italy"),
    )

    val GENRES = listOf(
        GenreInfo("rock", "rock", "Rock Mundial", "World Rock", 0xFFD93025, 0xFF7A1414, listOf("rock", "hard rock", "punk")),
        GenreInfo("classic_rock", "classic rock", "Classic Rock", "Classic Rock", 0xFFE67E22, 0xFF7D3C0E, listOf("classic rock", "70s", "classic hits")),
        GenreInfo("indie", "indie", "Indie & Alternativo", "Indie & Alternative", 0xFF0F9D58, 0xFF094D2B, listOf("indie", "alternative", "eclectic")),
        GenreInfo("pop", "pop", "Pop & Hits", "Pop & Hits", 0xFF2962FF, 0xFF142E7A, listOf("pop", "hits", "adult contemporary")),
        GenreInfo("jazz", "jazz", "Jazz & Blues", "Jazz & Blues", 0xFF5C6BC0, 0xFF283066, listOf("jazz", "blues", "soul")),
        GenreInfo("electronic", "electronic", "Eletrônica & Dance", "Electronic & Dance", 0xFF8E24AA, 0xFF420D54, listOf("electronic", "dance", "house", "techno")),
        GenreInfo("mpb", "mpb", "MPB & Brasileira", "MPB & Brazilian", 0xFF00897B, 0xFF00473E, listOf("mpb", "brazilian", "bossa")),
        GenreInfo("80s", "80s", "Anos 80 & Retrô", "80s & Retro", 0xFFD81B60, 0xFF6B0B2E, listOf("80s", "90s", "retro", "classic hits")),
        GenreInfo("chill", "chillout", "Chill & Lo-Fi", "Chill & Lo-Fi", 0xFF00ACC1, 0xFF005662, listOf("chill", "chillout", "ambient", "downtempo", "lofi")),
        GenreInfo("classical", "classical", "Música Clássica", "Classical", 0xFF6D4C41, 0xFF36241E, listOf("classical", "film scores", "opera")),
        GenreInfo("news", "news", "Notícias & Talk", "News & Talk", 0xFF455A64, 0xFF202B30, listOf("news", "talk", "sports")),
    )

    fun regionCategory(vararg codes: String) = REGION_PREFIX + codes.joinToString("+")

    fun regionCodes(category: String) = category.removePrefix(REGION_PREFIX).split('+').filter { it.isNotBlank() }

    fun genreCategory(genreId: String) = GENRE_PREFIX + genreId

    fun genreById(genreId: String): GenreInfo? = GENRES.firstOrNull { it.id == genreId }

    fun podcastEpisodeMediaId(episodeId: String) = "$PODCAST_EP_PREFIX$episodeId"

    fun isPodcastEpisode(mediaId: String?) = mediaId?.startsWith(PODCAST_EP_PREFIX) == true

    fun parsePodcastEpisodeId(mediaId: String?): String? =
        mediaId?.takeIf { it.startsWith(PODCAST_EP_PREFIX) }?.removePrefix(PODCAST_EP_PREFIX)?.takeIf { it.isNotBlank() }

    fun mediaId(category: String, uuid: String) = "$category/$uuid"

    fun parse(mediaId: String): Pair<String, String>? {
        if (isPodcastEpisode(mediaId)) return null
        val slash = mediaId.indexOf('/')
        if (slash <= 0 || slash == mediaId.length - 1) return null
        return mediaId.substring(0, slash) to mediaId.substring(slash + 1)
    }
}
