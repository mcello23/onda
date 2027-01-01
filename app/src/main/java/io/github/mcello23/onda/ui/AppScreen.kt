package io.github.mcello23.onda.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.mcello23.onda.BuildConfig
import io.github.mcello23.onda.data.AppLanguage
import io.github.mcello23.onda.data.Library
import io.github.mcello23.onda.data.UpdateState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun AppScreen(vm: MainViewModel = viewModel()) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val updateState by vm.updateState.collectAsStateWithLifecycle()
    val lang = settings.language
    val favorites by vm.favorites.collectAsStateWithLifecycle()
    val recent by vm.recent.collectAsStateWithLifecycle()
    val songHistory by vm.songHistory.collectAsStateWithLifecycle()
    val now by vm.now.collectAsStateWithLifecycle()
    val sleepTimer by vm.sleepTimer.collectAsStateWithLifecycle()
    val fxInfo by vm.audioFxInfo.collectAsStateWithLifecycle()

    val homeCountry by vm.homeCountry.collectAsStateWithLifecycle()
    val homeStations by vm.homeStations.collectAsStateWithLifecycle()
    val worldRockStations by vm.worldRockStations.collectAsStateWithLifecycle()

    val query by vm.query.collectAsStateWithLifecycle()
    val exploreCountry by vm.exploreCountry.collectAsStateWithLifecycle()
    val selectedGenreId by vm.selectedGenreId.collectAsStateWithLifecycle()
    val countries by vm.countries.collectAsStateWithLifecycle()
    val results by vm.results.collectAsStateWithLifecycle()

    val podcastQuery by vm.podcastQuery.collectAsStateWithLifecycle()
    val podcastLoading by vm.podcastLoading.collectAsStateWithLifecycle()
    val featuredPodcasts by vm.featuredPodcasts.collectAsStateWithLifecycle()
    val podcastSearchResults by vm.podcastSearchResults.collectAsStateWithLifecycle()
    val subscriptions by vm.subscriptions.collectAsStateWithLifecycle()
    val savedEpisodes by vm.savedEpisodes.collectAsStateWithLifecycle()
    val downloadProgress by vm.downloadProgress.collectAsStateWithLifecycle()
    val selectedShow by vm.selectedShow.collectAsStateWithLifecycle()
    val showEpisodes by vm.showEpisodes.collectAsStateWithLifecycle()
    val episodesLoading by vm.episodesLoading.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableIntStateOf(0) }
    var pendingReorderUuid by rememberSaveable { mutableStateOf<String?>(null) }
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    var showCountryPicker by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var showSleepTimer by rememberSaveable { mutableStateOf(false) }
    var showEqualizer by rememberSaveable { mutableStateOf(false) }
    var showAddCustom by rememberSaveable { mutableStateOf(false) }

    val favoriteIds = remember(favorites) { favorites.map { it.uuid }.toSet() }
    val continuePodcasts = remember(savedEpisodes) {
        savedEpisodes.filter { (it.positionMs > 2_000L && !it.completed) || it.isDownloaded }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> vm.onAppStarted()
                Lifecycle.Event.ON_RESUME -> vm.onAppResumed()
                Lifecycle.Event.ON_STOP -> vm.onAppStopped()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val bannerInfo = when (val u = updateState) {
        is UpdateState.Available -> u.info
        is UpdateState.Downloading -> u.info
        is UpdateState.ReadyToInstall -> u.info
        is UpdateState.Installing -> u.info
        else -> null
    }
    val showUpdateBanner = BuildConfig.SELF_UPDATE_ENABLED &&
        bannerInfo != null &&
        bannerInfo.tagName != settings.dismissedUpdateTag

    Scaffold(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        bottomBar = {
            Column {
                if (now.hasActiveItem) {
                    FloatingMiniPlayer(
                        now = now,
                        lang = lang,
                        onOpen = { showPlayer = true },
                        onToggle = vm::togglePlayback,
                        onSkipNext = {
                            if (now.isPodcast) vm.forward30() else vm.skipNext()
                        },
                    )
                }
                NavigationBar {
                    val items = listOf(
                        Triple(L(lang, "Início", "Home"), Icons.Filled.Home, Icons.Outlined.Home),
                        Triple(L(lang, "Favoritos", "Favorites"), Icons.Filled.Favorite, Icons.Outlined.FavoriteBorder),
                        Triple(L(lang, "Explorar", "Explore"), Icons.Filled.Explore, Icons.Outlined.Explore),
                        Triple("Podcasts", Icons.Filled.Podcasts, Icons.Outlined.Podcasts),
                        Triple(L(lang, "Opções", "Settings"), Icons.Filled.Settings, Icons.Outlined.Settings),
                    )
                    val tabTags = listOf("nav_home", "nav_favorites", "nav_explore", "nav_podcasts", "nav_settings")
                    items.forEachIndexed { idx, (label, filled, outlined) ->
                        NavigationBarItem(
                            selected = tab == idx,
                            onClick = { tab = idx },
                            modifier = Modifier.testTag(tabTags[idx]),
                            icon = { Icon(if (tab == idx) filled else outlined, contentDescription = label) },
                            label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        )
                    }
                }
            }
        }
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (showUpdateBanner) {
                UpdateBanner(
                    state = updateState,
                    lang = lang,
                    onInstall = vm::installUpdate,
                    onDismiss = { bannerInfo?.let { vm.dismissUpdateBanner(it.tagName) } },
                )
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (tab) {
                    0 -> HomeTab(
                        lang = lang,
                        favorites = favorites,
                        favoritesCollapsed = settings.homeFavoritesCollapsed,
                        recent = recent,
                        continuePodcasts = continuePodcasts,
                        regions = vm.regions,
                        homeCountry = homeCountry,
                        homeCountryLabel = vm.countryLabel(homeCountry),
                        homeStations = homeStations,
                        worldRockStations = worldRockStations,
                        songHistory = songHistory,
                        now = now,
                        sleepTimer = sleepTimer,
                        favoriteIds = favoriteIds,
                        onSelectCountry = vm::setHomeCountry,
                        onOpenCountryPicker = { showCountryPicker = true },
                        onPlayStation = vm::play,
                        onPlayRandomCountry = {
                            vm.playRandomFrom(homeStations, Library.regionCategory(homeCountry))
                        },
                        onPlayPodcast = vm::playPodcast,
                        onToggleFavorite = vm::toggleFavorite,
                         onToggleFavoritesCollapsed = {
                             vm.setHomeFavoritesCollapsed(!settings.homeFavoritesCollapsed)
                         },
                         onOpenFavoritesTab = { tab = 1 },
                         onLongPressFavorite = { st ->
                             pendingReorderUuid = st.uuid
                             tab = 1
                         },
                         onOpenExploreCountry = {
                             vm.selectGenre(null)
                             tab = 2
                         },
                         onOpenWorldRock = {
                             vm.selectGenre("rock")
                             tab = 2
                         },
                         onOpenHistory = { showHistory = true },
                         onOpenSleepTimer = { showSleepTimer = true },
                         onOpenAddCustom = { showAddCustom = true },
                     )
                     1 -> FavoritesTab(
                         lang = lang,
                         favorites = favorites,
                         now = now,
                         onPlayStation = vm::play,
                         onToggleFavorite = vm::toggleFavorite,
                         onMoveFavorite = vm::moveFavorite,
                         onReorderFavorites = vm::reorderFavorites,
                         initialReorderUuid = pendingReorderUuid,
                         onConsumedInitialReorder = { pendingReorderUuid = null },
                         onOpenAddCustom = { showAddCustom = true },
                         onOpenExplore = { tab = 2 },
                     )
                    2 -> ExploreTab(
                        lang = lang,
                        query = query,
                        countryCode = exploreCountry,
                        countryLabel = vm.countryLabel(exploreCountry),
                        selectedGenreId = selectedGenreId,
                        genres = vm.genres,
                        results = results,
                        now = now,
                        favoriteIds = favoriteIds,
                        onQuery = vm::setQuery,
                        onOpenCountryPicker = { showCountryPicker = true },
                        onSelectGenre = vm::selectGenre,
                        onRetry = vm::retryExplore,
                        onPlay = vm::play,
                        onPlayRandom = vm::playRandomFrom,
                        onFavorite = vm::toggleFavorite,
                    )
                    3 -> PodcastsTab(
                        lang = lang,
                        query = podcastQuery,
                        loading = podcastLoading,
                        featured = featuredPodcasts,
                        searchResults = podcastSearchResults,
                        subscriptions = subscriptions,
                        savedEpisodes = savedEpisodes,
                        downloadProgress = downloadProgress,
                        now = now,
                        selectedShow = selectedShow,
                        showEpisodes = showEpisodes,
                        episodesLoading = episodesLoading,
                        onQuery = vm::setPodcastQuery,
                        onOpenShow = vm::openPodcastShow,
                        onCloseShow = vm::closePodcastShow,
                        onToggleSubscribe = vm::toggleSubscription,
                        onPlayEpisode = vm::playPodcast,
                        onDownloadEpisode = vm::downloadEpisode,
                        onCancelDownload = vm::cancelDownload,
                        onDeleteDownload = vm::deleteDownload,
                    )
                    4 -> SettingsTab(
                        settings = settings,
                        updateState = updateState,
                        countryLabel = vm.countryLabel(settings.defaultCountry),
                        onThemeMode = vm::setThemeMode,
                        onDynamicColor = vm::setDynamicColor,
                        onSeedColor = vm::setSeedColor,
                        onLanguage = vm::setLanguage,
                        onStreamQuality = vm::setStreamQuality,
                        onBufferProfile = vm::setBufferProfile,
                        onNormalizeVolume = vm::setNormalizeVolume,
                        onOpenEqualizer = { showEqualizer = true },
                        onOpenCountryPicker = { showCountryPicker = true },
                        onOpenAddCustom = { showAddCustom = true },
                        onExportJson = vm::exportBackupJson,
                        onImportJson = vm::importBackupJson,
                        onAutoCheckUpdates = vm::setAutoCheckUpdates,
                        onCheckForUpdates = vm::checkForUpdates,
                        onInstallUpdate = vm::installUpdate,
                    )
                }
            }
        }
    }

    LaunchedEffect(!now.hasActiveItem) {
        if (!now.hasActiveItem) showPlayer = false
    }

    if (showPlayer && now.hasActiveItem) {
        ModalBottomSheet(
            onDismissRequest = { showPlayer = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            val speedSteps = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
            NowPlayingSheet(
                now = now,
                settings = settings,
                sleepTimer = sleepTimer,
                isFavorite = now.station?.uuid in favoriteIds,
                onToggle = vm::togglePlayback,
                onPrevious = vm::skipPrevious,
                onNext = vm::skipNext,
                onRewind15 = vm::rewind15,
                onForward30 = vm::forward30,
                onReconnectLive = vm::reconnectLive,
                onSeekTo = vm::seekTo,
                onCycleSpeed = {
                    val idx = speedSteps.indexOfFirst { kotlin.math.abs(it - settings.podcastSpeed) < 0.05f }
                    val next = speedSteps[(idx + 1) % speedSteps.size]
                    vm.setPodcastSpeed(next)
                },
                onFavorite = { now.station?.let(vm::toggleFavorite) },
                onOpenSleepTimer = { showSleepTimer = true },
                onOpenEqualizer = { showEqualizer = true },
                onOpenHistory = { showHistory = true },
            )
        }
    }

    if (showCountryPicker) {
        CountryPickerSheet(
            countries = countries,
            selectedCode = exploreCountry,
            lang = lang,
            onSelect = vm::setExploreCountry,
            onDismiss = { showCountryPicker = false },
        )
    }

    if (showHistory) {
        SongHistorySheet(
            history = songHistory,
            lang = lang,
            onOpenSpotify = { openExternalMusicSearch(context, it, spotify = true) },
            onOpenYouTubeMusic = { openExternalMusicSearch(context, it, spotify = false) },
            onClear = vm::clearSongHistory,
            onDismiss = { showHistory = false },
        )
    }

    if (showSleepTimer) {
        SleepTimerDialog(
            lang = lang,
            isPodcast = now.isPodcast,
            current = sleepTimer,
            onSelect = vm::setSleepTimer,
            onDismiss = { showSleepTimer = false },
        )
    }

    if (showEqualizer) {
        EqualizerBottomSheet(
            lang = lang,
            settings = settings,
            fxInfo = fxInfo,
            onToggleNormalize = vm::setNormalizeVolume,
            onToggleEq = vm::setEqEnabled,
            onSelectPreset = vm::setEqPreset,
            onBandChange = vm::setEqBandLevel,
            onDismiss = { showEqualizer = false },
        )
    }

    if (showAddCustom) {
        AddCustomStationDialog(
            lang = lang,
            onAdd = vm::addCustomStation,
            onDismiss = { showAddCustom = false },
        )
    }
}

@Composable
private fun FloatingMiniPlayer(
    now: NowPlaying,
    lang: AppLanguage,
    onOpen: () -> Unit,
    onToggle: () -> Unit,
    onSkipNext: () -> Unit,
) {
    val station = now.station
    val ep = now.podcastEpisode

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.primaryContainer,
        shadowElevation = 5.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("mini_player")
            .clickable(onClick = onOpen),
    ) {
        Column {
            if (now.isPodcast && now.durationMs > 0L) {
                LinearProgressIndicator(
                    progress = { (now.positionMs.toFloat() / now.durationMs.toFloat()).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (now.isPodcast && ep != null) {
                    PodcastArt(ep.podcastArtwork, ep.podcastTitle, Modifier.size(46.dp), corner = 14.dp)
                } else if (station != null && !now.songArtworkUrl.isNullOrBlank()) {
                    Box(Modifier.size(46.dp)) {
                        SongCoverArt(now.songArtworkUrl, now.songTitle ?: station.displayName, Modifier.fillMaxSize(), corner = 14.dp)
                        Surface(
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primaryContainer),
                            modifier = Modifier.align(Alignment.BottomEnd).size(19.dp),
                        ) {
                            StationArt(station, Modifier.fillMaxSize(), corner = 5.dp)
                        }
                    }
                } else if (station != null) {
                    StationArt(station, Modifier.size(46.dp), corner = 14.dp)
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(
                        text = if (now.isPodcast) ep?.title.orEmpty() else station?.displayName.orEmpty(),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (now.playWhenReady && !now.failed) {
                            AnimatedEqualizerBars(
                                color = MaterialTheme.colorScheme.primary,
                                playing = !now.buffering,
                                modifier = Modifier.size(12.dp),
                            )
                        }
                        Text(
                            text = statusText(now, lang),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (now.isPodcast || now.hasNext) {
                    IconButton(
                        onClick = onSkipNext,
                        modifier = Modifier.size(38.dp),
                    ) {
                        Icon(
                            if (now.isPodcast) Icons.Default.Forward30 else Icons.Default.SkipNext,
                            contentDescription = if (now.isPodcast) "+30s" else L(lang, "Próxima rádio", "Next station"),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                Surface(
                    onClick = onToggle,
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(46.dp).testTag("mini_player_toggle"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            when {
                                !now.playWhenReady -> Icons.Default.PlayArrow
                                now.isPodcast -> Icons.Default.Pause
                                else -> Icons.Default.Stop
                            },
                            contentDescription = when {
                                !now.playWhenReady -> L(lang, "Tocar", "Play")
                                now.isPodcast -> L(lang, "Pausar", "Pause")
                                else -> L(lang, "Parar", "Stop")
                            },
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateBanner(
    state: UpdateState,
    lang: AppLanguage,
    onInstall: () -> Unit,
    onDismiss: () -> Unit,
) {
    val info = state.activeInfo ?: return
    val isDownloading = state is UpdateState.Downloading
    val isInstalling = state is UpdateState.Installing
    val readyState = state as? UpdateState.ReadyToInstall

    val title = when (state) {
        is UpdateState.ReadyToInstall -> L(
            lang,
            "Atualização pronta · ${info.versionLabel}",
            "Update ready · ${info.versionLabel}",
        )
        is UpdateState.Downloading -> {
            val pct = (state.progress * 100).toInt().coerceIn(0, 100)
            L(
                lang,
                "Baixando Onda ${info.versionLabel}… $pct%",
                "Downloading Onda ${info.versionLabel}… $pct%",
            )
        }
        is UpdateState.Installing -> L(
            lang,
            "Instalando Onda ${info.versionLabel}…",
            "Installing Onda ${info.versionLabel}…",
        )
        else -> L(
            lang,
            "Nova versão disponível · ${info.versionLabel}",
            "New version available · ${info.versionLabel}",
        )
    }

    val subtitle = when {
        readyState?.awaitingPermission == true -> L(
            lang,
            "Ative \"Permitir desta fonte\" para instalar",
            "Enable \"Allow from this source\" to install",
        )
        readyState != null -> L(
            lang,
            "Toque em Instalar para atualizar agora",
            "Tap Install to update right now",
        )
        else -> info.releaseNotes.lineSequence().firstOrNull { it.isNotBlank() }
            ?.removePrefix("- ")
            ?.removePrefix("* ")
            ?.removePrefix("## ")
            ?.trim()
            .orEmpty()
    }

    Surface(
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        tonalElevation = 2.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .testTag("update_banner"),
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Default.SystemUpdate,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Column(
                    Modifier
                        .weight(1f)
                        .padding(horizontal = 10.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (!isDownloading && !isInstalling) {
                    Button(
                        onClick = onInstall,
                        shape = RoundedCornerShape(999.dp),
                    ) {
                        Text(
                            if (readyState != null) L(lang, "Instalar", "Install")
                            else L(lang, "Atualizar", "Update"),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Spacer(Modifier.width(2.dp))
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(32.dp),
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = L(lang, "Fechar aviso", "Dismiss"),
                            tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f),
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            if (state is UpdateState.Downloading) {
                LinearProgressIndicator(
                    progress = { state.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                )
            } else if (isInstalling) {
                LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().height(3.dp),
                )
            }
        }
    }
}

