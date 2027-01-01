package io.github.mcello23.onda.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
import java.text.Normalizer
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

@Serializable
data class OndaBackup(
    val version: Int = 1,
    val favorites: List<Station> = emptyList(),
    val songHistory: List<SongHistoryEntry> = emptyList(),
    val podcasts: List<PodcastShow> = emptyList(),
    val settings: AppSettings? = null,
)

object StationRepo {
    private const val MAX_RECENT = 20
    private const val MAX_SONG_HISTORY = 60
    private const val POPULAR_WAIT_MS = 4_500L
    private const val MAX_STATION_CACHE = 1_200
    private const val MAX_COUNTRY_CACHE = 12
    private const val MAX_GENRE_CACHE = 12

    private lateinit var prefs: SharedPreferences
    private val storageJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val exportJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
    private val cache = ConcurrentHashMap<String, Station>()
    private val popularByCountry = ConcurrentHashMap<String, List<Station>>()
    private val byGenreCache = ConcurrentHashMap<String, List<Station>>()
    private val inflightCountry = ConcurrentHashMap<String, Deferred<List<Station>>>()
    private val inflightGenre = ConcurrentHashMap<String, Deferred<List<Station>>>()
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var countriesCache: List<CountryInfo>? = null

    private val _favorites = MutableStateFlow<List<Station>>(emptyList())
    val favorites: StateFlow<List<Station>> = _favorites.asStateFlow()

    private val _recent = MutableStateFlow<List<Station>>(emptyList())
    val recent: StateFlow<List<Station>> = _recent.asStateFlow()

    private val _songHistory = MutableStateFlow<List<SongHistoryEntry>>(emptyList())
    val songHistory: StateFlow<List<SongHistoryEntry>> = _songHistory.asStateFlow()

    private val _catalogUpdates = MutableSharedFlow<Pair<String, Int>>(extraBufferCapacity = 16)
    val catalogUpdates: SharedFlow<Pair<String, Int>> = _catalogUpdates.asSharedFlow()

    var curated: List<Station> = emptyList()
        private set

    @Volatile private var searchResults: List<Station> = emptyList()
    @Volatile private var lastQuery: String? = null

    val lastPlayed: String?
        get() = prefs.getString("lastPlayed", null)

    var region: String
        get() = prefs.getString("region", null)?.takeIf { it.length == 2 } ?: AppSettingsStore.current.defaultCountry
        set(value) {
            val code = value.uppercase(Locale.ROOT)
            prefs.edit().putString("region", code).apply()
            AppSettingsStore.update { it.copy(defaultCountry = code) }
        }

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        AppSettingsStore.init(context)
        prefs = context.applicationContext.getSharedPreferences("onda", Context.MODE_PRIVATE)
        curated = runCatching {
            context.assets.open("stations.json").bufferedReader().use { storageJson.decodeFromString<List<Station>>(it.readText()) }
        }.getOrDefault(emptyList())
        val rawFavorites = loadStations("favorites")
        val enrichedFavorites = enrichSavedStations(rawFavorites)
        _favorites.value = enrichedFavorites
        if (enrichedFavorites != rawFavorites) {
            saveStations("favorites", enrichedFavorites)
        }
        val rawRecent = loadStations("recent")
        val enrichedRecent = enrichSavedStations(rawRecent)
        _recent.value = enrichedRecent
        if (enrichedRecent != rawRecent) {
            saveStations("recent", enrichedRecent)
        }
        _songHistory.value = prefs.getString("songHistory", null)?.let {
            runCatching { storageJson.decodeFromString<List<SongHistoryEntry>>(it) }.getOrNull()
        } ?: emptyList()
        remember(curated + _favorites.value + _recent.value)
    }

    /**
     * Upgrades persisted stations against the latest curated catalog — both by exact curated UUID
     * and by canonical stream/mountpoint match (e.g., upgrading an older 64k Radio Browser entry of
     * Kiss FM, 89 FM, or Mix FM to the curated highest-bitrate stream and verified 600px logo
     * while preserving the user's saved UUID and favorite position).
     */
    internal fun enrichSavedStations(saved: List<Station>, catalog: List<Station> = curated): List<Station> {
        if (saved.isEmpty() || catalog.isEmpty()) return saved
        val byId = catalog.associateBy { it.uuid }
        val byStreamKey = HashMap<String, Station>()
        catalog.forEach { cur ->
            cur.allStreamVariants().forEach { v ->
                canonicalStreamKey(v.url).takeIf { it.isNotBlank() }?.let { key ->
                    byStreamKey.putIfAbsent(key, cur)
                }
            }
        }
        return saved.map { st ->
            if (st.isCustom) return@map st
            byId[st.uuid]?.let { return@map it }
            val matchedCurated = st.allStreamVariants()
                .firstNotNullOfOrNull { v -> byStreamKey[canonicalStreamKey(v.url)] }
            if (matchedCurated != null) {
                st.copy(
                    urlResolved = matchedCurated.urlResolved,
                    url = matchedCurated.url.ifBlank { matchedCurated.urlResolved },
                    favicon = matchedCurated.favicon.ifBlank { st.favicon },
                    homepage = matchedCurated.homepage.ifBlank { st.homepage },
                    codec = matchedCurated.codec,
                    bitrate = matchedCurated.bitrate,
                    hls = matchedCurated.hls,
                    variants = matchedCurated.variants,
                )
            } else {
                st
            }
        }
    }

    private val STREAMTHEWORLD_MOUNT_REGEX = Regex(
        "streamtheworld\\.com(?::\\d+)?/(?:api/livestream-redirect/)?([A-Za-z0-9_]+?)(?:_ADP|AAC|_SC)*(?:\\.(?:aac|mp3|m3u8))?(?:/.*)?$",
        RegexOption.IGNORE_CASE,
    )

    internal fun canonicalStreamKey(rawUrl: String): String {
        val clean = rawUrl.trim().substringBefore('?').substringBefore('#').trimEnd('/', ';')
        if (clean.isEmpty()) return ""
        STREAMTHEWORLD_MOUNT_REGEX.find(clean)?.groupValues?.getOrNull(1)?.let { callsign ->
            return "stw:${callsign.uppercase(Locale.ROOT)}"
        }
        return clean.lowercase(Locale.ROOT).removePrefix("https://").removePrefix("http://")
    }

    fun trimMemory() {
        popularByCountry.clear()
        byGenreCache.clear()
        countriesCache = null
        pruneStationCache()
    }

    private fun pruneStationCache() {
        val keep = buildList {
            addAll(curated)
            addAll(_favorites.value)
            addAll(_recent.value)
            addAll(searchResults.take(80))
            popularByCountry.values.forEach { addAll(it.take(60)) }
            byGenreCache.values.forEach { addAll(it.take(60)) }
        }
        cache.clear()
        keep.forEach { cache[it.uuid] = it }
    }

    fun rememberStation(station: Station) {
        cache[station.uuid] = station
    }

    fun cached(uuid: String): Station? = cache[uuid]

    fun isFavorite(uuid: String) = _favorites.value.any { it.uuid == uuid }

    fun toggleFavorite(station: Station) {
        remember(listOf(station))
        val current = _favorites.value
        _favorites.value = if (current.any { it.uuid == station.uuid }) {
            current.filterNot { it.uuid == station.uuid }
        } else {
            current + station
        }
        saveStations("favorites", _favorites.value)
        _catalogUpdates.tryEmit(Library.FAVORITES to _favorites.value.size)
    }

    fun moveFavorite(fromIndex: Int, toIndex: Int) {
        val list = _favorites.value.toMutableList()
        if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) return
        val item = list.removeAt(fromIndex)
        list.add(toIndex, item)
        _favorites.value = list
        saveStations("favorites", list)
        _catalogUpdates.tryEmit(Library.FAVORITES to list.size)
    }

    fun reorderFavorites(orderedUuids: List<String>) {
        val current = _favorites.value
        if (current.size <= 1 || orderedUuids.isEmpty()) return
        val byUuid = current.associateBy { it.uuid }
        val reordered = buildList(current.size) {
            val seen = HashSet<String>(current.size)
            orderedUuids.forEach { id ->
                val st = byUuid[id]
                if (st != null && seen.add(id)) add(st)
            }
            current.forEach { st ->
                if (seen.add(st.uuid)) add(st)
            }
        }
        if (reordered == current) return
        _favorites.value = reordered
        saveStations("favorites", reordered)
        _catalogUpdates.tryEmit(Library.FAVORITES to reordered.size)
    }

    fun addCustomStation(name: String, streamUrl: String, country: String = "", genre: String = ""): Station {
        val cleanUrl = streamUrl.trim()
        val station = Station(
            uuid = Station.CUSTOM_PREFIX + UUID.randomUUID().toString().take(8),
            name = name.trim().ifBlank { "Minha Rádio" },
            urlResolved = cleanUrl,
            url = cleanUrl,
            country = country.trim(),
            tags = genre.trim(),
            hls = if (cleanUrl.contains(".m3u8", ignoreCase = true)) 1 else 0,
        )
        remember(listOf(station))
        _favorites.update { listOf(station) + it }
        saveStations("favorites", _favorites.value)
        _catalogUpdates.tryEmit(Library.FAVORITES to _favorites.value.size)
        return station
    }

    fun onPlayed(category: String, station: Station) {
        remember(listOf(station))
        _recent.value = (listOf(station) + _recent.value.filterNot { it.uuid == station.uuid }).take(MAX_RECENT)
        saveStations("recent", _recent.value)
        prefs.edit().putString("lastPlayed", Library.mediaId(category, station.uuid)).apply()
    }

    fun onPlayedMediaId(mediaId: String) {
        prefs.edit().putString("lastPlayed", mediaId).apply()
    }

    fun recordSong(station: Station, rawTitle: String, artworkUrl: String = "") {
        val clean = rawTitle.trim()
        if (clean.length < 3 || clean.equals(station.displayName, ignoreCase = true)) return
        val current = _songHistory.value
        val latest = current.firstOrNull()
        if (latest != null && latest.songTitle.equals(clean, ignoreCase = true) && latest.stationUuid == station.uuid) {
            if (artworkUrl.isNotBlank() && latest.artworkUrl.isBlank()) {
                attachSongArtwork(station.uuid, clean, artworkUrl)
            }
            return
        }
        val previousMatchArt = current.firstOrNull {
            it.songTitle.equals(clean, ignoreCase = true) && it.artworkUrl.isNotBlank()
        }?.artworkUrl.orEmpty()
        val entry = SongHistoryEntry(
            id = "${System.currentTimeMillis()}-${clean.hashCode()}",
            songTitle = clean,
            stationName = station.displayName,
            stationUuid = station.uuid,
            timestampMs = System.currentTimeMillis(),
            artworkUrl = artworkUrl.ifBlank { previousMatchArt },
        )
        val updated = (listOf(entry) + current.filterNot {
            it.songTitle.equals(clean, ignoreCase = true) && it.stationUuid == station.uuid
        }).take(MAX_SONG_HISTORY)
        _songHistory.value = updated
        prefs.edit().putString("songHistory", storageJson.encodeToString(updated)).apply()
    }

    fun attachSongArtwork(stationUuid: String, rawTitle: String, artworkUrl: String) {
        if (artworkUrl.isBlank()) return
        val clean = rawTitle.trim()
        var changed = false
        val updated = _songHistory.value.map { entry ->
            if (entry.stationUuid == stationUuid && entry.songTitle.equals(clean, ignoreCase = true) && entry.artworkUrl != artworkUrl) {
                changed = true
                entry.copy(artworkUrl = artworkUrl)
            } else {
                entry
            }
        }
        if (changed) {
            _songHistory.value = updated
            prefs.edit().putString("songHistory", storageJson.encodeToString(updated)).apply()
        }
    }

    fun clearSongHistory() {
        _songHistory.value = emptyList()
        prefs.edit().remove("songHistory").apply()
    }

    suspend fun refreshSaved() {
        val uuids = (_favorites.value + _recent.value)
            .map { it.uuid }
            .filterNot { it.startsWith(Station.CURATED_PREFIX) || it.startsWith(Station.CUSTOM_PREFIX) }
            .distinct()
        if (uuids.isEmpty()) return
        val fresh = RadioBrowserApi.byUuids(uuids).associateBy { it.uuid }
        if (fresh.isEmpty()) return
        remember(fresh.values.toList())
        _favorites.update { list -> list.map { fresh[it.uuid] ?: it } }
        saveStations("favorites", _favorites.value)
        _recent.update { list -> list.map { fresh[it.uuid] ?: it } }
        saveStations("recent", _recent.value)
    }

    suspend fun countries(): List<CountryInfo> {
        countriesCache?.let { return it }
        return RadioBrowserApi.countries().also { countriesCache = it }
    }

    fun curatedForRegions(codes: List<String>): List<Station> {
        val normalized = codes.map { it.uppercase(Locale.ROOT) }.toSet()
        return curated.filter { it.countrycode.uppercase(Locale.ROOT) in normalized }
    }

    suspend fun regionStations(codes: List<String>): List<Station> {
        val normalized = codes.map { it.uppercase(Locale.ROOT) }
        val picks = curatedForRegions(normalized)
        val jobs = normalized.map(::popularAsync)
        val fetched = withTimeoutOrNull(POPULAR_WAIT_MS) {
            jobs.map { job ->
                try {
                    job.await()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            }
        }.orEmpty().flatten()
        val combined = mergeCuratedAndOnline(picks, fetched)
        if (combined.isEmpty()) throw IOException("No stations available")
        return combined
    }

    fun curatedForGenre(genreId: String): List<Station> {
        val genre = Library.genreById(genreId) ?: return emptyList()
        return curated.filter { station ->
            val tagsLower = station.tags.lowercase(Locale.ROOT)
            genre.matchTerms.any { term -> tagsLower.contains(term) }
        }.sortedByDescending { it.bitrate }
    }

    suspend fun genreStations(genreId: String): List<Station> {
        val genre = Library.genreById(genreId) ?: return emptyList()
        val picks = curatedForGenre(genreId)
        val fetched = withTimeoutOrNull(POPULAR_WAIT_MS) {
            try {
                genreAsync(genre).await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }.orEmpty()
        val combined = mergeCuratedAndOnline(picks, fetched)
        if (combined.isEmpty()) throw IOException("No stations available")
        return combined
    }

    /**
     * Merges verified curated stations with online directory results WITHOUT injecting unverified
     * online stream URLs into curated `onda-*` stations (preventing dead/fake-bitrate directory
     * entries from hijacking verified curated streams).
     */
    internal fun mergeCuratedAndOnline(picks: List<Station>, online: List<Station>): List<Station> {
        if (picks.isEmpty()) return online.distinctBy { it.uuid }
        val taken = picks.map(::dedupeKey).toHashSet()
        val extras = online.filter { taken.add(dedupeKey(it)) }
        return (picks + extras).distinctBy { it.uuid }
    }

    private fun popularAsync(code: String): Deferred<List<Station>> {
        popularByCountry[code]?.let { return CompletableDeferred(it) }
        return inflightCountry.computeIfAbsent(code) {
            io.async(start = CoroutineStart.LAZY) {
                try {
                    RadioBrowserApi.popular(code).let(::bestVariants).also {
                        if (popularByCountry.size >= MAX_COUNTRY_CACHE) popularByCountry.clear()
                        remember(it)
                        popularByCountry[code] = it
                        val total = curatedForRegions(listOf(code)).size + it.size
                        _catalogUpdates.tryEmit(Library.regionCategory(code) to total)
                    }
                } finally {
                    inflightCountry.remove(code)
                }
            }
        }.also { it.start() }
    }

    private fun genreAsync(genre: GenreInfo): Deferred<List<Station>> {
        byGenreCache[genre.id]?.let { return CompletableDeferred(it) }
        return inflightGenre.computeIfAbsent(genre.id) {
            io.async(start = CoroutineStart.LAZY) {
                try {
                    RadioBrowserApi.byTag(genre.tag).let(::bestVariants).also {
                        if (byGenreCache.size >= MAX_GENRE_CACHE) byGenreCache.clear()
                        remember(it)
                        byGenreCache[genre.id] = it
                        val total = curatedForGenre(genre.id).size + it.size
                        _catalogUpdates.tryEmit(Library.genreCategory(genre.id) to total)
                    }
                } finally {
                    inflightGenre.remove(genre.id)
                }
            }
        }.also { it.start() }
    }

    suspend fun search(query: String): List<Station> {
        val q = query.trim()
        if (q == lastQuery) return searchResults
        val picks = matchCurated(q)
        val api = try {
            bestVariants(RadioBrowserApi.search(q))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (picks.isEmpty()) throw e
            null
        }
        val results = mergeCuratedAndOnline(picks, api.orEmpty())
        remember(results)
        searchResults = results
        lastQuery = if (api != null) q else null
        return results
    }

    /**
     * Non-blocking, 0 ms in-memory lookup used by PlaybackService when tuning/switching stations
     * so playback starts immediately without waiting on RadioBrowserApi HTTP calls.
     */
    fun cachedList(category: String): List<Station> = when {
        category == Library.FAVORITES -> _favorites.value
        category == Library.RECENT -> _recent.value
        category == Library.SEARCH -> searchResults
        category.startsWith(Library.REGION_PREFIX) -> {
            val codes = Library.regionCodes(category).map { it.uppercase(Locale.ROOT) }
            val picks = curatedForRegions(codes)
            val cachedOnline = codes.flatMap { popularByCountry[it].orEmpty() }
            mergeCuratedAndOnline(picks, cachedOnline)
        }
        category.startsWith(Library.GENRE_PREFIX) -> {
            val genreId = category.removePrefix(Library.GENRE_PREFIX)
            val picks = curatedForGenre(genreId)
            val cachedOnline = byGenreCache[genreId].orEmpty()
            mergeCuratedAndOnline(picks, cachedOnline)
        }
        else -> emptyList()
    }

    fun warmCategoryInBackground(category: String) {
        when {
            category.startsWith(Library.REGION_PREFIX) -> {
                Library.regionCodes(category)
                    .map { it.uppercase(Locale.ROOT) }
                    .forEach { code -> if (!popularByCountry.containsKey(code)) popularAsync(code) }
            }
            category.startsWith(Library.GENRE_PREFIX) -> {
                val genreId = category.removePrefix(Library.GENRE_PREFIX)
                val genre = Library.genreById(genreId)
                if (genre != null && !byGenreCache.containsKey(genreId)) genreAsync(genre)
            }
        }
    }

    suspend fun list(category: String): List<Station> = when {
        category == Library.FAVORITES -> _favorites.value
        category == Library.RECENT -> _recent.value
        category == Library.SEARCH -> searchResults
        category.startsWith(Library.REGION_PREFIX) -> regionStations(Library.regionCodes(category))
        category.startsWith(Library.GENRE_PREFIX) -> genreStations(category.removePrefix(Library.GENRE_PREFIX))
        else -> emptyList()
    }

    suspend fun find(uuid: String): Station? =
        cache[uuid] ?: if (uuid.startsWith(Station.CURATED_PREFIX) || uuid.startsWith(Station.CUSTOM_PREFIX)) null
        else runCatching { RadioBrowserApi.byUuid(uuid) }.getOrNull()?.also { remember(listOf(it)) }

    fun matchFavorites(query: String): List<Station> = match(_favorites.value, query)

    fun matchCurated(query: String): List<Station> = match(curated, query)

    fun exportBackupJson(): String {
        val backup = OndaBackup(
            version = 1,
            favorites = _favorites.value,
            songHistory = _songHistory.value,
            podcasts = PodcastRepo.subscriptions.value,
            settings = AppSettingsStore.current,
        )
        return exportJson.encodeToString(backup)
    }

    fun importBackupJson(raw: String): Result<OndaBackup> = runCatching {
        val parsed = storageJson.decodeFromString<OndaBackup>(raw)
        if (parsed.favorites.isNotEmpty()) {
            val merged = (parsed.favorites + _favorites.value).distinctBy { it.uuid }
            remember(merged)
            _favorites.value = merged
            saveStations("favorites", merged)
        }
        if (parsed.songHistory.isNotEmpty()) {
            val mergedHistory = (parsed.songHistory + _songHistory.value)
                .distinctBy { "${it.stationUuid}|${it.songTitle.lowercase(Locale.ROOT)}" }
                .take(MAX_SONG_HISTORY)
            _songHistory.value = mergedHistory
            prefs.edit().putString("songHistory", storageJson.encodeToString(mergedHistory)).apply()
        }
        if (parsed.podcasts.isNotEmpty()) {
            PodcastRepo.importSubscriptions(parsed.podcasts)
        }
        parsed.settings?.let { AppSettingsStore.replace(it) }
        parsed
    }

    private fun match(stations: List<Station>, query: String): List<Station> {
        val q = compact(query)
        if (q.isEmpty()) return emptyList()
        return stations.filter { compact(it.displayName + " " + it.tags + " " + it.country).contains(q) }
    }

    internal fun bestVariants(stations: List<Station>): List<Station> {
        val groups = LinkedHashMap<String, MutableList<Station>>()
        stations.forEach { st ->
            if (st.uuid.isNotBlank() && st.streamUrl.isNotBlank()) {
                groups.getOrPut(dedupeKey(st)) { mutableListOf() } += st
            }
        }
        val merged = groups.values.map { variants ->
            // Promote the highest-quality HD stream variant as the primary stream while preserving
            // the sharpest logo and homepage across all entries in the group.
            val bestStream = variants.maxBy { v ->
                Station.hdScore(StreamVariant(v.streamUrl, v.codec, v.bitrate, v.hls), onWifi = true)
            }
            val bestFavicon = variants
                .map { it.favicon.trim() }
                .filter { it.startsWith("http://") || it.startsWith("https://") }
                .maxByOrNull(::faviconQualityScore)
                .orEmpty()
            val bestHomepage = bestStream.homepage.ifBlank {
                variants.firstOrNull { it.homepage.isNotBlank() }?.homepage.orEmpty()
            }
            val allStreams = variants
                .map { StreamVariant(it.streamUrl, it.codec, it.bitrate, it.hls) }
                .distinctBy { it.url }
                .sortedByDescending { Station.hdScore(it, onWifi = true) }
            bestStream.copy(
                favicon = bestFavicon,
                homepage = bestHomepage,
                variants = allStreams,
            )
        }
        // Keep popular HD/standard stations in popularity order at the top while pushing muffled <=64k-only streams lower
        return merged.sortedBy { st -> if (st.bitrate in 1..64 && !st.urlResolved.contains(".m3u8", true) && st.hls == 0) 1 else 0 }
    }

    private fun faviconQualityScore(url: String): Int {
        val lower = url.lowercase(Locale.ROOT)
        if (lower.contains("logo.clearbit.com") || lower.contains("gstatic.com/faviconv2")) return -500
        var score = 100
        if (lower.startsWith("https://")) score += 25
        if (lower.endsWith(".svg")) score += 140
        if (lower.contains("512") || lower.contains("600") || lower.contains("400") || lower.contains("logog")) score += 120
        if (lower.endsWith(".ico") || lower.contains("favicon.ico")) score -= 120
        if (Regex("(?<!\\d)(16|32|48|57|60|64|72|76|96)x\\1").containsMatchIn(lower)) score -= 110
        if (lower.contains("favicon.png") || lower.contains("favicon.jpg")) score -= 60
        return score
    }

    internal fun dedupeKey(station: Station): String {
        val withoutQualityTags = asciiLower(station.displayName)
            .replace(Regex("\\([^)]*(kbps|kb/s|\\d{2,3}\\s*k|aac|mp3|hls|low|high|hq|lq)[^)]*\\)"), " ")
            .replace(Regex("\\[[^\\]]*(kbps|kb/s|\\d{2,3}\\s*k|aac|mp3|hls|low|high|hq|lq)[^\\]]*\\]"), " ")
            .replace(Regex("\\b\\d{2,3}\\s*(kbps|kb/s|kbit|kb|k)\\b"), " ")
            .replace(Regex("\\b(hd|hq|lq|aac\\+?|mp3|hls|ogg|flac)\\b"), " ")

        val strippedFreq = withoutQualityTags
            .replace(Regex("\\b\\d{2,3}[.,]\\d{1,2}\\b"), " ")
            .replace(Regex("\\b(fm|am)\\b"), " ")
        val coreBrand = compact(strippedFreq.replace(Regex("\\bradio\\b"), " "))
        val brandLettersOnly = coreBrand.replace(Regex("\\d+"), "")
        // Only strip dial frequency when a distinct brand name (>= 3 letters, e.g. "kiss", "mix", "cbn", "antena1")
        // remains; keep frequency intact for frequency-branded stations like "89 FM", "Rádio 89.1 FM", "98 FM"!
        val keyBody = if (brandLettersOnly.length >= 3) {
            compact(strippedFreq)
        } else {
            compact(withoutQualityTags)
        }
        return station.countrycode.uppercase(Locale.ROOT) + "|" + keyBody.ifBlank { compact(station.displayName) }
    }

    private fun asciiLower(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase(Locale.ROOT)

    private fun compact(s: String): String =
        asciiLower(s).replace(Regex("[^a-z0-9]"), "")

    private fun remember(stations: List<Station>) {
        if (cache.size + stations.size > MAX_STATION_CACHE) {
            pruneStationCache()
        }
        stations.forEach { cache[it.uuid] = it }
    }

    private fun loadStations(key: String): List<Station> =
        prefs.getString(key, null)?.let { runCatching { storageJson.decodeFromString<List<Station>>(it) }.getOrNull() } ?: emptyList()

    private fun saveStations(key: String, stations: List<Station>) {
        prefs.edit().putString(key, storageJson.encodeToString(stations)).apply()
    }

    internal fun resetForTest(context: Context) {
        AppSettingsStore.resetForTest(context)
        prefs = context.applicationContext.getSharedPreferences("onda", Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
        cache.clear()
        popularByCountry.clear()
        byGenreCache.clear()
        countriesCache = null
        searchResults = emptyList()
        lastQuery = null
        curated = runCatching {
            context.assets.open("stations.json").bufferedReader().use { storageJson.decodeFromString<List<Station>>(it.readText()) }
        }.getOrDefault(emptyList())
        _favorites.value = emptyList()
        _recent.value = emptyList()
        _songHistory.value = emptyList()
        remember(curated)
    }
}
