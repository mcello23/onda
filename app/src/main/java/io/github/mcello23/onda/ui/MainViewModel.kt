package io.github.mcello23.onda.ui

import android.app.Application
import android.content.ComponentName
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.mcello23.onda.BuildConfig
import io.github.mcello23.onda.data.AppLanguage
import io.github.mcello23.onda.data.AppSettings
import io.github.mcello23.onda.data.AppSettingsStore
import io.github.mcello23.onda.data.AppUpdater
import io.github.mcello23.onda.data.BufferProfile
import io.github.mcello23.onda.data.CountryInfo
import io.github.mcello23.onda.data.EqPreset
import io.github.mcello23.onda.data.GenreInfo
import io.github.mcello23.onda.data.Library
import io.github.mcello23.onda.data.PodcastEpisode
import io.github.mcello23.onda.data.PodcastRepo
import io.github.mcello23.onda.data.PodcastShow
import io.github.mcello23.onda.data.Region
import io.github.mcello23.onda.data.SeedColor
import androidx.compose.runtime.Immutable
import io.github.mcello23.onda.data.SongArtworkResolver
import io.github.mcello23.onda.data.SongHistoryEntry
import io.github.mcello23.onda.data.Station
import io.github.mcello23.onda.data.StationRepo
import io.github.mcello23.onda.data.StreamQuality
import io.github.mcello23.onda.data.ThemeMode
import io.github.mcello23.onda.data.UpdateState
import io.github.mcello23.onda.playback.AudioFxInfo
import io.github.mcello23.onda.playback.AudioFxState
import io.github.mcello23.onda.playback.PlaybackService
import io.github.mcello23.onda.playback.SleepTimerState
import io.github.mcello23.onda.playback.SleepTimerStatus
import io.github.mcello23.onda.widget.WidgetUpdater
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Immutable
data class NowPlaying(
    val station: Station? = null,
    val podcastEpisode: PodcastEpisode? = null,
    val songTitle: String? = null,
    val songArtworkUrl: String? = null,
    val playWhenReady: Boolean = false,
    val buffering: Boolean = false,
    val failed: Boolean = false,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playbackSpeed: Float = 1.0f,
) {
    val isPodcast: Boolean get() = podcastEpisode != null
    val hasActiveItem: Boolean get() = station != null || podcastEpisode != null
}

sealed interface Results {
    data object Loading : Results
    data class Error(val message: String) : Results
    data class Loaded(val header: String, val category: String, val stations: List<Station>) : Results
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    val settings: StateFlow<AppSettings> = AppSettingsStore.settings
    val updateState: StateFlow<UpdateState> = AppUpdater.state
    val favorites: StateFlow<List<Station>> = StationRepo.favorites
    val recent: StateFlow<List<Station>> = StationRepo.recent
    val songHistory: StateFlow<List<SongHistoryEntry>> = StationRepo.songHistory
    val sleepTimer: StateFlow<SleepTimerStatus> = SleepTimerState.status
    val audioFxInfo: StateFlow<AudioFxInfo> = AudioFxState.info

    val subscriptions: StateFlow<List<PodcastShow>> = PodcastRepo.subscriptions
    val savedEpisodes: StateFlow<List<PodcastEpisode>> = PodcastRepo.savedEpisodes
    val downloadProgress: StateFlow<Map<String, Float>> = PodcastRepo.downloadProgress

    val regions: List<Region> = Library.REGIONS
    val genres: List<GenreInfo> = Library.GENRES

    private val _now = MutableStateFlow(NowPlaying())
    val now: StateFlow<NowPlaying> = _now.asStateFlow()

    // Home Tab state
    private val _homeCountry = MutableStateFlow(StationRepo.region)
    val homeCountry: StateFlow<String> = _homeCountry.asStateFlow()

    private val _homeStations = MutableStateFlow<List<Station>>(emptyList())
    val homeStations: StateFlow<List<Station>> = _homeStations.asStateFlow()

    private val _worldRockStations = MutableStateFlow<List<Station>>(emptyList())
    val worldRockStations: StateFlow<List<Station>> = _worldRockStations.asStateFlow()

    // Explore Tab state
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _exploreCountry = MutableStateFlow(StationRepo.region)
    val exploreCountry: StateFlow<String> = _exploreCountry.asStateFlow()

    private val _selectedGenreId = MutableStateFlow<String?>(null)
    val selectedGenreId: StateFlow<String?> = _selectedGenreId.asStateFlow()

    private val _countries = MutableStateFlow<List<CountryInfo>>(emptyList())
    val countries: StateFlow<List<CountryInfo>> = _countries.asStateFlow()

    private val retryTick = MutableStateFlow(0)

    private val _results = MutableStateFlow<Results>(Results.Loading)
    val results: StateFlow<Results> = _results.asStateFlow()

    // Podcasts Tab state
    private val _podcastQuery = MutableStateFlow("")
    val podcastQuery: StateFlow<String> = _podcastQuery.asStateFlow()

    private val _featuredPodcasts = MutableStateFlow<List<PodcastShow>>(emptyList())
    val featuredPodcasts: StateFlow<List<PodcastShow>> = _featuredPodcasts.asStateFlow()

    private val _podcastSearchResults = MutableStateFlow<List<PodcastShow>>(emptyList())
    val podcastSearchResults: StateFlow<List<PodcastShow>> = _podcastSearchResults.asStateFlow()

    private val _podcastLoading = MutableStateFlow(false)
    val podcastLoading: StateFlow<Boolean> = _podcastLoading.asStateFlow()

    private val _selectedShow = MutableStateFlow<PodcastShow?>(null)
    val selectedShow: StateFlow<PodcastShow?> = _selectedShow.asStateFlow()

    private val _showEpisodes = MutableStateFlow<List<PodcastEpisode>>(emptyList())
    val showEpisodes: StateFlow<List<PodcastEpisode>> = _showEpisodes.asStateFlow()

    private val _episodesLoading = MutableStateFlow(false)
    val episodesLoading: StateFlow<Boolean> = _episodesLoading.asStateFlow()

    private var controller: MediaController? = null
    private var controllerFuture: ListenableFuture<MediaController>? = null

    internal val isControllerBound: Boolean
        get() = controller != null || controllerFuture != null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()
    }

    private fun ensureControllerFuture(): ListenableFuture<MediaController> {
        controllerFuture?.let { return it }
        val app = getApplication<Application>()
        val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, PlaybackService::class.java)))
            .buildAsync()
        controllerFuture = future
        future.addListener({
            if (controllerFuture !== future) return@addListener
            runCatching { future.get() }.getOrNull()?.let {
                controller = it
                it.addListener(listener)
                refresh()
            }
        }, ContextCompat.getMainExecutor(app))
        return future
    }

    private fun disconnectController() {
        podcastTickerJob?.cancel()
        podcastTickerJob = null
        controller?.removeListener(listener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    init {
        AppSettingsStore.init(app)
        StationRepo.init(app)
        PodcastRepo.init(app)
        AppUpdater.init(app)
        if (BuildConfig.SELF_UPDATE_ENABLED && !BuildConfig.DEBUG) {
            AppUpdater.checkIfStale(app)
        }

        // Curated world rock immediately + online enrichment
        _worldRockStations.value = StationRepo.curatedForGenre("rock")
        viewModelScope.launch {
            runCatching { StationRepo.genreStations("rock") }.getOrNull()?.let { _worldRockStations.value = it }
        }

        // Load Home country stations whenever homeCountry changes
        viewModelScope.launch {
            _homeCountry.collectLatest { code ->
                _homeStations.value = StationRepo.curated.filter { it.countrycode.equals(code, ignoreCase = true) }
                runCatching { StationRepo.regionStations(listOf(code)) }.getOrNull()?.let {
                    _homeStations.value = it
                }
            }
        }

        // Load Explore results (debounce only non-empty typed queries so initial load & clear are instant)
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            combine(
                _query.debounce { q -> if (q.isBlank()) 0L else 350L },
                _exploreCountry,
                _selectedGenreId,
                retryTick,
            ) { q, c, g, _ ->
                Triple(q, c, g)
            }.collectLatest { (q, c, g) ->
                loadExplore(q, c, g)
            }
        }

        // Load all countries list in background
        viewModelScope.launch {
            runCatching { StationRepo.countries() }.getOrNull()?.let { _countries.value = it }
        }

        // Featured & search Podcasts (refreshes top charts when country changes!)
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            combine(
                _podcastQuery.debounce { q -> if (q.isBlank()) 0L else 400L },
                _homeCountry,
            ) { q, c -> q to c }.collectLatest { (q, cc) ->
                if (q.isBlank()) {
                    _podcastSearchResults.value = emptyList()
                    _podcastLoading.value = true
                    _featuredPodcasts.value = runCatching { PodcastRepo.featured(cc) }.getOrDefault(emptyList())
                    _podcastLoading.value = false
                } else {
                    _podcastLoading.value = true
                    _podcastSearchResults.value = runCatching { PodcastRepo.search(q, cc) }.getOrDefault(emptyList())
                    _podcastLoading.value = false
                }
            }
        }

        // React immediately when live radio song album art resolves
        viewModelScope.launch {
            SongArtworkResolver.liveArtwork.collect {
                if (_now.value.songTitle != null) refresh()
            }
        }
    }

    private var podcastTickerJob: Job? = null

    private fun syncPodcastTicker(shouldRun: Boolean) {
        if (shouldRun) {
            if (podcastTickerJob?.isActive == true) return
            podcastTickerJob = viewModelScope.launch {
                while (isActive) {
                    delay(1_000L)
                    val c = controller
                    if (c != null && c.playWhenReady && Library.isPodcastEpisode(c.currentMediaItem?.mediaId)) {
                        refresh()
                    } else {
                        break
                    }
                }
            }
        } else {
            podcastTickerJob?.cancel()
            podcastTickerJob = null
        }
    }

    fun setHomeCountry(code: String) {
        val cc = code.uppercase()
        StationRepo.region = cc
        _homeCountry.value = cc
        _exploreCountry.value = cc
    }

    fun setQuery(q: String) {
        _query.value = q
    }

    fun setExploreCountry(code: String) {
        val cc = code.uppercase()
        StationRepo.region = cc
        _exploreCountry.value = cc
        _homeCountry.value = cc
        _selectedGenreId.value = null
    }

    fun selectGenre(genreId: String?) {
        _selectedGenreId.value = genreId
        if (genreId != null) _query.value = ""
    }

    fun retryExplore() {
        retryTick.value++
    }

    fun countryLabel(code: String): String {
        val lang = settings.value.language
        regions.firstOrNull { it.code.equals(code, ignoreCase = true) }?.let { return it.label(lang) }
        _countries.value.firstOrNull { it.code.equals(code, ignoreCase = true) }?.let { return it.name }
        return code
    }

    private suspend fun loadExplore(q: String, countryCode: String, genreId: String?) {
        val lang = settings.value.language
        when {
            q.isNotBlank() -> {
                val quickMatches = StationRepo.matchCurated(q)
                val header = L(lang, "Resultados para \"${q.trim()}\"", "Results for \"${q.trim()}\"")
                _results.value = if (quickMatches.isNotEmpty()) {
                    Results.Loaded(header, Library.SEARCH, quickMatches)
                } else {
                    Results.Loading
                }
                _results.value = try {
                    Results.Loaded(header, Library.SEARCH, StationRepo.search(q))
                } catch (_: Exception) {
                    if (quickMatches.isNotEmpty()) {
                        Results.Loaded(header, Library.SEARCH, quickMatches)
                    } else {
                        Results.Error(L(lang, "Não foi possível conectar ao diretório. Verifique sua internet.", "Couldn't reach the station directory. Check your connection."))
                    }
                }
            }
            genreId != null -> {
                val g = Library.genreById(genreId)
                val title = g?.label(lang) ?: genreId
                val header = L(lang, "Melhores rádios · $title", "Top stations · $title")
                val category = Library.genreCategory(genreId)
                val picks = StationRepo.curatedForGenre(genreId)
                _results.value = if (picks.isNotEmpty()) Results.Loaded(header, category, picks) else Results.Loading
                _results.value = try {
                    Results.Loaded(header, category, StationRepo.genreStations(genreId))
                } catch (_: Exception) {
                    if (picks.isNotEmpty()) Results.Loaded(header, category, picks)
                    else Results.Error(L(lang, "Não foi possível conectar ao diretório. Verifique sua internet.", "Couldn't reach the station directory. Check your connection."))
                }
            }
            else -> {
                val label = countryLabel(countryCode)
                val category = Library.regionCategory(countryCode)
                val header = L(lang, "Top estações · $label", "Top stations · $label")
                val picks = StationRepo.curatedForRegions(listOf(countryCode))
                _results.value = if (picks.isNotEmpty()) Results.Loaded(header, category, picks) else Results.Loading
                _results.value = try {
                    Results.Loaded(header, category, StationRepo.list(category))
                } catch (_: Exception) {
                    if (picks.isNotEmpty()) Results.Loaded(header, category, picks)
                    else Results.Error(L(lang, "Não foi possível conectar ao diretório. Verifique sua internet.", "Couldn't reach the station directory. Check your connection."))
                }
            }
        }
    }

    // --- Podcasts ---
    fun setPodcastQuery(q: String) {
        _podcastQuery.value = q
    }

    fun openPodcastShow(show: PodcastShow) {
        _selectedShow.value = show
        _showEpisodes.value = emptyList()
        _episodesLoading.value = true
        viewModelScope.launch {
            _showEpisodes.value = runCatching { PodcastRepo.episodesFor(show) }.getOrDefault(emptyList())
            _episodesLoading.value = false
        }
    }

    fun closePodcastShow() {
        _selectedShow.value = null
    }

    fun toggleSubscription(show: PodcastShow) = PodcastRepo.toggleSubscription(show)

    fun downloadEpisode(ep: PodcastEpisode) = PodcastRepo.downloadEpisode(ep)

    fun cancelDownload(epId: String) = PodcastRepo.cancelDownload(epId)

    fun deleteDownload(epId: String) = PodcastRepo.deleteDownload(epId)

    // --- Playback Controls ---
    private fun withController(block: (MediaController) -> Unit) {
        val ready = controller
        if (ready != null) {
            block(ready)
            return
        }
        val future = ensureControllerFuture()
        future.addListener({
            runCatching { future.get() }.getOrNull()?.let(block)
        }, ContextCompat.getMainExecutor(getApplication()))
    }

    fun play(station: Station, category: String) {
        StationRepo.rememberStation(station)
        withController { c ->
            val currentId = c.currentMediaItem?.mediaId
            if (currentId?.let(Library::parse)?.second == station.uuid &&
                c.playWhenReady &&
                c.playbackState == Player.STATE_READY &&
                c.playerError == null
            ) {
                return@withController
            }
            c.setMediaItem(MediaItem.Builder().setMediaId(Library.mediaId(category, station.uuid)).build())
            c.prepare()
            c.play()
        }
    }

    fun playPodcast(episode: PodcastEpisode) = withController { c ->
        PodcastRepo.rememberEpisode(episode)
        val targetId = Library.podcastEpisodeMediaId(episode.id)
        if (c.currentMediaItem?.mediaId == targetId) {
            if (!c.playWhenReady) {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                c.play()
            }
            return@withController
        }
        c.setMediaItem(MediaItem.Builder().setMediaId(targetId).build())
        c.prepare()
        c.play()
    }

    fun togglePlayback() = withController { c ->
        if (c.playWhenReady) {
            c.pause()
        } else {
            if (c.currentMediaItem == null) {
                val lastEp = _now.value.podcastEpisode
                val lastSt = _now.value.station
                when {
                    lastEp != null -> {
                        playPodcast(lastEp)
                        return@withController
                    }
                    lastSt != null -> {
                        val lastCat = StationRepo.lastPlayed?.let(Library::parse)?.first ?: Library.FAVORITES
                        play(lastSt, lastCat)
                        return@withController
                    }
                }
            }
            if (c.playbackState == Player.STATE_IDLE) {
                if (!Library.isPodcastEpisode(c.currentMediaItem?.mediaId)) {
                    c.seekToDefaultPosition()
                }
                c.prepare()
            }
            c.play()
        }
    }

    fun skipNext() = withController { it.seekToNext() }

    fun skipPrevious() = withController { it.seekToPrevious() }

    fun seekTo(positionMs: Long) = withController { c ->
        c.seekTo(positionMs.coerceAtLeast(0L))
        refresh()
    }

    fun rewind15() = sendCommand(PlaybackService.ACTION_REWIND_15)

    fun forward30() = sendCommand(PlaybackService.ACTION_FORWARD_30)

    fun reconnectLive() = sendCommand(PlaybackService.ACTION_RECONNECT_LIVE)

    fun playRandomFrom(stations: List<Station>, category: String) {
        if (stations.isEmpty()) return
        val currentUuid = _now.value.station?.uuid
        val candidates = stations.filter { it.uuid != currentUuid }.ifEmpty { stations }
        val hdCandidates = candidates.filter { it.isHdQuality }.ifEmpty { candidates }
        play(hdCandidates.random(), category)
    }

    fun setPodcastSpeed(speed: Float) {
        AppSettingsStore.update { it.copy(podcastSpeed = speed) }
        sendCommand(PlaybackService.ACTION_SET_SPEED, Bundle().apply { putFloat(PlaybackService.EXTRA_SPEED, speed) })
        refresh()
    }

    fun setSleepTimer(minutes: Int, endOfEpisode: Boolean = false) {
        sendCommand(
            PlaybackService.ACTION_SET_SLEEP_TIMER,
            Bundle().apply {
                putInt(PlaybackService.EXTRA_TIMER_MINUTES, minutes)
                putBoolean(PlaybackService.EXTRA_END_OF_EPISODE, endOfEpisode)
            }
        )
    }

    private fun sendCommand(action: String, args: Bundle = Bundle.EMPTY) = withController { c ->
        c.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)
    }

    // --- Favorites, Custom Stations, History ---
    fun toggleFavorite(station: Station) {
        StationRepo.toggleFavorite(station)
        WidgetUpdater.notifyFavoritesChanged(getApplication())
    }

    fun moveFavorite(from: Int, to: Int) {
        StationRepo.moveFavorite(from, to)
        WidgetUpdater.notifyFavoritesChanged(getApplication())
    }

    fun reorderFavorites(orderedUuids: List<String>) {
        StationRepo.reorderFavorites(orderedUuids)
        WidgetUpdater.notifyFavoritesChanged(getApplication())
    }

    fun addCustomStation(name: String, url: String, country: String, genre: String) {
        val added = StationRepo.addCustomStation(name, url, country, genre)
        WidgetUpdater.notifyFavoritesChanged(getApplication())
        play(added, Library.FAVORITES)
    }

    fun clearSongHistory() = StationRepo.clearSongHistory()

    // --- Settings ---
    fun setThemeMode(mode: ThemeMode) = AppSettingsStore.update { it.copy(themeMode = mode) }

    fun setDynamicColor(enabled: Boolean) = AppSettingsStore.update { it.copy(useDynamicColor = enabled) }

    fun setSeedColor(seed: SeedColor) = AppSettingsStore.update { it.copy(seedColor = seed) }

    fun setStreamQuality(quality: StreamQuality) = AppSettingsStore.update { it.copy(streamQuality = quality) }

    fun setBufferProfile(profile: BufferProfile) = AppSettingsStore.update { it.copy(bufferProfile = profile) }

    fun setNormalizeVolume(enabled: Boolean) {
        AppSettingsStore.update { it.copy(normalizeVolume = enabled) }
        sendCommand(PlaybackService.ACTION_APPLY_AUDIO_FX)
    }

    fun setEqEnabled(enabled: Boolean) {
        AppSettingsStore.update { it.copy(eqEnabled = enabled) }
        sendCommand(PlaybackService.ACTION_APPLY_AUDIO_FX)
    }

    fun setEqPreset(preset: EqPreset) {
        AppSettingsStore.update { it.copy(eqEnabled = true, eqPreset = preset, eqBandLevels = preset.gainsMb) }
        sendCommand(PlaybackService.ACTION_APPLY_AUDIO_FX)
    }

    fun setEqBandLevel(bandIndex: Int, levelMb: Int) {
        AppSettingsStore.update { cur ->
            val list = cur.eqBandLevels.toMutableList()
            while (list.size <= bandIndex) list.add(0)
            list[bandIndex] = levelMb
            cur.copy(eqEnabled = true, eqPreset = EqPreset.CUSTOM, eqBandLevels = list)
        }
        sendCommand(PlaybackService.ACTION_APPLY_AUDIO_FX)
    }

    fun setLanguage(lang: AppLanguage) {
        AppSettingsStore.update { it.copy(language = lang) }
        retryTick.value++
    }

    fun setHomeFavoritesCollapsed(collapsed: Boolean) {
        AppSettingsStore.update { it.copy(homeFavoritesCollapsed = collapsed) }
    }

    fun setAutoCheckUpdates(enabled: Boolean) {
        AppSettingsStore.update { it.copy(autoCheckUpdates = enabled) }
        if (enabled && BuildConfig.SELF_UPDATE_ENABLED && !BuildConfig.DEBUG) {
            AppUpdater.checkIfStale(getApplication())
        }
    }

    fun checkForUpdates() {
        AppSettingsStore.update { it.copy(dismissedUpdateTag = "") }
        AppUpdater.checkForUpdates(getApplication(), manual = true)
    }

    fun installUpdate() {
        AppUpdater.downloadAndInstall(getApplication())
    }

    fun dismissUpdateBanner(tagName: String) {
        AppSettingsStore.update { it.copy(dismissedUpdateTag = tagName) }
    }

    fun onAppStarted() {
        ensureControllerFuture()
        refresh()
    }

    fun onAppResumed() {
        val app = getApplication<Application>()
        ensureControllerFuture()
        AppUpdater.onHostResume(app)
        if (BuildConfig.SELF_UPDATE_ENABLED && !BuildConfig.DEBUG) {
            AppUpdater.checkIfStale(app)
        }
    }

    fun onAppStopped() {
        disconnectController()
    }

    fun exportBackupJson(): String = StationRepo.exportBackupJson()

    fun importBackupJson(raw: String): Boolean = StationRepo.importBackupJson(raw).isSuccess

    private fun refresh() {
        val c = controller ?: return
        val mediaId = c.currentMediaItem?.mediaId
        if (mediaId == null && !c.playWhenReady && _now.value.hasActiveItem) {
            // PlaybackService may have shut down after 90s idle pause to save battery;
            // keep the last paused mini-player card visible so 1 tap on Tocar resumes immediately.
            syncPodcastTicker(false)
            _now.value = _now.value.copy(playWhenReady = false, buffering = false, failed = false)
            return
        }
        val podId = Library.parsePodcastEpisodeId(mediaId)
        val podcastEp = podId?.let { PodcastRepo.cachedEpisode(it) ?: PodcastRepo.savedEpisodes.value.firstOrNull { e -> e.id == it } }
        val station = if (podcastEp == null) mediaId?.let(Library::parse)?.second?.let(StationRepo::cached) else null
        val title = c.mediaMetadata.title?.toString()
        val song = if (station != null) title?.takeIf { it != station.displayName } else null
        val songArt = song?.let { s ->
            SongArtworkResolver.cached(s)
                ?: StationRepo.songHistory.value.firstOrNull {
                    it.songTitle.equals(s, ignoreCase = true) && it.artworkUrl.isNotBlank()
                }?.artworkUrl
        }
        val isPod = podcastEp != null
        val pos = if (isPod) c.currentPosition.coerceAtLeast(0L) else 0L
        val dur = if (isPod) (c.duration.takeIf { it > 0L } ?: podcastEp?.durationMs ?: 0L) else 0L

        syncPodcastTicker(isPod && c.playWhenReady)

        _now.value = NowPlaying(
            station = station,
            podcastEpisode = podcastEp,
            songTitle = song,
            songArtworkUrl = songArt,
            playWhenReady = c.playWhenReady,
            buffering = c.playbackState == Player.STATE_BUFFERING,
            failed = c.playerError != null,
            hasPrevious = c.hasPreviousMediaItem(),
            hasNext = c.hasNextMediaItem(),
            positionMs = pos,
            durationMs = dur,
            playbackSpeed = settings.value.podcastSpeed,
        )
    }

    override fun onCleared() {
        disconnectController()
    }
}
