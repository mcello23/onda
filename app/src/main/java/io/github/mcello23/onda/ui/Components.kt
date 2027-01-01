package io.github.mcello23.onda.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.sin
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.CachePolicy
import coil.request.ImageRequest
import io.github.mcello23.onda.data.AppLanguage
import io.github.mcello23.onda.data.CountryInfo
import io.github.mcello23.onda.data.Monogram
import io.github.mcello23.onda.data.SongHistoryEntry
import io.github.mcello23.onda.data.Station
import kotlinx.coroutines.delay
import java.net.URLEncoder

// Reject only tiny 16x16 / 32x32 browser favicons (e.g. from Google S2 fallback) so all real
// 48px-600px+ radio logos, SVGs, and podcast covers render reliably without disappearing.
internal const val MIN_UI_LOGO_PX = 48f

internal fun buildArtworkCandidateUrls(primaryUpgraded: String, originalUrl: String = "", secondaryFallback: String = ""): List<String> =
    listOf(primaryUpgraded.trim(), originalUrl.trim(), secondaryFallback.trim())
        .filter { it.startsWith("http://", ignoreCase = true) || it.startsWith("https://", ignoreCase = true) }
        .distinct()

@Composable
fun StationArt(station: Station, modifier: Modifier, corner: Dp = 16.dp) {
    val urls = remember(station.primaryLogoUrl, station.favicon, station.fallbackLogoUrl) {
        buildArtworkCandidateUrls(
            primaryUpgraded = station.primaryLogoUrl,
            originalUrl = station.favicon,
            secondaryFallback = station.fallbackLogoUrl,
        )
    }
    ResilientArtwork(
        urls = urls,
        name = station.displayName,
        modifier = modifier,
        corner = corner,
        preferFullBleed = false,
    )
}

@Composable
fun PodcastArt(artworkUrl: String, title: String, modifier: Modifier, corner: Dp = 16.dp) {
    val urls = remember(artworkUrl) {
        buildArtworkCandidateUrls(
            primaryUpgraded = Station.upgradeLogoUrl(artworkUrl),
            originalUrl = artworkUrl,
        )
    }
    ResilientArtwork(
        urls = urls,
        name = title,
        modifier = modifier,
        corner = corner,
        preferFullBleed = true,
    )
}

@Composable
fun SongCoverArt(artworkUrl: String?, songTitle: String, modifier: Modifier, corner: Dp = 14.dp) {
    val urls = remember(artworkUrl) {
        val raw = artworkUrl.orEmpty()
        buildArtworkCandidateUrls(
            primaryUpgraded = Station.upgradeLogoUrl(raw),
            originalUrl = raw,
        )
    }
    ResilientArtwork(
        urls = urls,
        name = songTitle,
        modifier = modifier,
        corner = corner,
        preferFullBleed = true,
    )
}

@Composable
private fun ResilientArtwork(
    urls: List<String>,
    name: String,
    modifier: Modifier,
    corner: Dp,
    preferFullBleed: Boolean,
) {
    var attempt by remember(urls) { mutableIntStateOf(0) }
    var retryCycle by remember(urls) { mutableIntStateOf(0) }
    var exhausted by remember(urls) { mutableStateOf(false) }
    var showLogo by remember(urls) { mutableStateOf(false) }
    var isFullBleed by remember(urls) { mutableStateOf(preferFullBleed) }
    val currentUrl = urls.getOrNull(attempt)
    val label = remember(name) { Monogram.label(name) }
    val (cStart, cEnd) = remember(name) { Monogram.gradient(name) }
    val context = LocalContext.current
    val density = LocalDensity.current
    val shape = RoundedCornerShape(corner)
    val logoAlpha by animateFloatAsState(
        targetValue = if (showLogo) 1f else 0f,
        animationSpec = tween(durationMillis = 160),
        label = "art_alpha",
    )

    // Self-heal once automatically if all candidate URLs failed during a momentary network switch
    LaunchedEffect(urls, exhausted, retryCycle) {
        if (exhausted && urls.isNotEmpty() && retryCycle < 2) {
            delay(2_500L * (retryCycle + 1))
            exhausted = false
            attempt = 0
            retryCycle++
        }
    }

    BoxWithConstraints(
        modifier
            .clip(shape)
            .background(
                when {
                    showLogo && isFullBleed -> Brush.linearGradient(listOf(Color(cStart), Color(cEnd)))
                    showLogo -> Brush.linearGradient(listOf(Color.White, Color(0xFFF3F6FB)))
                    else -> Brush.linearGradient(listOf(Color(cStart), Color(cEnd)))
                }
            )
            .border(
                width = 0.75.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (showLogo) 0.28f else 0.16f),
                shape = shape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (!showLogo) {
            // Subtle ambient highlights so fallback art looks crisp and editorial
            Box(
                Modifier
                    .size(maxWidth * 0.72f)
                    .align(Alignment.TopEnd)
                    .offset(x = maxWidth * 0.20f, y = -maxHeight * 0.20f)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.14f))
            )
            Box(
                Modifier
                    .size(maxWidth * 0.58f)
                    .align(Alignment.BottomStart)
                    .offset(x = -maxWidth * 0.18f, y = maxHeight * 0.20f)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.20f))
            )
            Text(
                text = label,
                color = Color.White,
                fontWeight = FontWeight.ExtraBold,
                fontSize = with(density) { (maxWidth * if (label.length <= 2) 0.36f else 0.25f).toSp() },
                maxLines = 1,
                softWrap = false,
            )
        }
        if (currentUrl != null && !exhausted) {
            // Quantize decode target into two stable buckets (thumbnail vs hero) so animated container
            // size changes never recreate ImageRequest or share different cache keys for the same card.
            val targetPx = if (maxWidth <= 104.dp) 256 else 600
            val request = remember(context, currentUrl, targetPx, retryCycle) {
                ImageRequest.Builder(context)
                    .data(currentUrl)
                    .size(targetPx)
                    .memoryCachePolicy(CachePolicy.ENABLED)
                    .diskCachePolicy(CachePolicy.ENABLED)
                    .build()
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = if (isFullBleed) ContentScale.Crop else ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(if (isFullBleed) 0.dp else maxWidth * 0.065f)
                    .alpha(logoAlpha),
                onState = { state ->
                    when (state) {
                        is AsyncImagePainter.State.Success -> {
                            val intrinsic = state.painter.intrinsicSize
                            val urlPath = currentUrl.substringBefore('?').lowercase()
                            val isSvg = urlPath.endsWith(".svg")
                            val okSize = isSvg || intrinsic.let {
                                it.isUnspecified ||
                                    (it.width >= MIN_UI_LOGO_PX && it.height >= MIN_UI_LOGO_PX)
                            }
                            if (okSize) {
                                val isOpaqueRaster = urlPath.endsWith(".jpg") || urlPath.endsWith(".jpeg") || urlPath.endsWith(".webp")
                                val nearSquare = !intrinsic.isUnspecified &&
                                    intrinsic.width > 0f && intrinsic.height > 0f &&
                                    (maxOf(intrinsic.width, intrinsic.height) / minOf(intrinsic.width, intrinsic.height)) <= 1.08f
                                isFullBleed = preferFullBleed || (isOpaqueRaster && nearSquare)
                                showLogo = true
                            } else {
                                showLogo = false
                                if (attempt + 1 < urls.size) {
                                    attempt++
                                } else {
                                    exhausted = true
                                }
                            }
                        }
                        is AsyncImagePainter.State.Error -> {
                            showLogo = false
                            if (attempt + 1 < urls.size) {
                                attempt++
                            } else {
                                exhausted = true
                            }
                        }
                        else -> Unit
                    }
                },
            )
        }
    }
}

@Composable
fun AnimatedEqualizerBars(
    color: Color = MaterialTheme.colorScheme.primary,
    playing: Boolean = true,
    modifier: Modifier = Modifier.size(16.dp),
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var isResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            isResumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val powerSave = remember(context, isResumed) {
        (context.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true
    }
    val shouldAnimate = playing && isResumed && !powerSave
    val phaseState = if (shouldAnimate) {
        val transition = rememberInfiniteTransition(label = "eq")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * Math.PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(1_100, easing = LinearEasing), RepeatMode.Restart),
            label = "phase",
        )
    } else {
        null
    }

    // Read phaseState?.value ONLY inside Canvas DrawScope so zero Compose recompositions or layout passes occur!
    Canvas(modifier = modifier) {
        val phase = phaseState?.value
        val f1 = if (phase != null) 0.30f + 0.65f * ((sin(phase) + 1f) * 0.5f) else 0.35f
        val f2 = if (phase != null) 0.25f + 0.75f * ((sin(phase * 1.0f + 2.1f) + 1f) * 0.5f) else 0.65f
        val f3 = if (phase != null) 0.30f + 0.65f * ((sin(phase * 1.0f + 4.2f) + 1f) * 0.5f) else 0.42f

        val gap = 2.dp.toPx()
        val barWidth = ((size.width - gap * 2f) / 3f).coerceAtLeast(1f)
        val radius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
        val fractions = floatArrayOf(f1, f2, f3)
        for (i in 0..2) {
            val h = (size.height * fractions[i]).coerceIn(2f, size.height)
            val x = i * (barWidth + gap)
            drawRoundRect(
                color = color,
                topLeft = Offset(x, size.height - h),
                size = Size(barWidth, h),
                cornerRadius = radius,
            )
        }
    }
}

@Composable
fun QualityPill(text: String, modifier: Modifier = Modifier, highlightHd: Boolean = false) {
    if (text.isBlank()) return
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = if (highlightHd) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.92f)
        else MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = if (highlightHd) MaterialTheme.colorScheme.onPrimaryContainer
            else MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
        )
    }
}

@Composable
fun StationRow(
    station: Station,
    isFavorite: Boolean,
    isCurrent: Boolean,
    isPlaying: Boolean,
    onClick: () -> Unit,
    onFavorite: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(22.dp),
        color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.75f)
        else MaterialTheme.colorScheme.surfaceContainerLow,
        border = if (isCurrent) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StationArt(station, Modifier.size(56.dp), corner = 15.dp)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isCurrent && isPlaying) {
                        AnimatedEqualizerBars(color = MaterialTheme.colorScheme.primary, playing = true, modifier = Modifier.size(14.dp))
                    }
                    Text(
                        text = station.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val meta = remember(station.country, station.primaryGenreTag) {
                        listOf(station.country, station.primaryGenreTag).filter { it.isNotBlank() }.joinToString(" · ")
                    }
                    Text(
                        text = "${station.flag} ${meta.ifBlank { station.subtitle }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (station.qualityBadge.isNotBlank()) {
                        QualityPill(station.qualityBadge, highlightHd = station.isHdQuality)
                    }
                }
            }
            IconButton(
                onClick = onFavorite,
                modifier = Modifier.testTag("station_fav_${station.uuid}"),
            ) {
                Icon(
                    imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = if (isFavorite) "Remove ${station.displayName} from favorites" else "Favorite ${station.displayName}",
                    tint = if (isFavorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun CountryPickerSheet(
    countries: List<CountryInfo>,
    selectedCode: String,
    lang: AppLanguage,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var search by remember { mutableStateOf("") }
    val filtered = remember(countries, search) {
        val q = search.trim().lowercase()
        val list = if (countries.isEmpty()) {
            listOf(
                CountryInfo("Spain", "ES", 1800),
                CountryInfo("Brazil", "BR", 2400),
                CountryInfo("United States", "US", 6500),
                CountryInfo("United Kingdom", "GB", 1500),
                CountryInfo("Portugal", "PT", 450),
                CountryInfo("Argentina", "AR", 900),
                CountryInfo("France", "FR", 1900),
                CountryInfo("Germany", "DE", 3200),
                CountryInfo("Italy", "IT", 1600),
            )
        } else countries
        if (q.isEmpty()) list else list.filter { it.name.lowercase().contains(q) || it.code.lowercase().contains(q) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .semantics { testTagsAsResourceId = true }
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .height(520.dp)
        ) {
            Text(
                L(lang, "Escolher País", "Choose Country"),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                modifier = Modifier.fillMaxWidth().testTag("country_search_input"),
                placeholder = { Text(L(lang, "Buscar país...", "Search country...")) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(onClick = { search = "" }) { Icon(Icons.Default.Clear, contentDescription = null) }
                    }
                },
                shape = RoundedCornerShape(24.dp),
                singleLine = true,
            )
            Spacer(Modifier.height(10.dp))
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(filtered, key = { it.code }) { c ->
                    val active = c.code.equals(selectedCode, ignoreCase = true)
                    Surface(
                        onClick = { onSelect(c.code); onDismiss() },
                        modifier = Modifier.testTag("country_item_${c.code.uppercase()}"),
                        shape = RoundedCornerShape(16.dp),
                        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(c.flag, style = MaterialTheme.typography.titleLarge)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                c.name,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${c.stationcount}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongHistorySheet(
    history: List<SongHistoryEntry>,
    lang: AppLanguage,
    onOpenSpotify: (String) -> Unit,
    onOpenYouTubeMusic: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .height(500.dp)
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    L(lang, "Músicas Descobertas", "Discovered Songs"),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                if (history.isNotEmpty()) {
                    TextButton(onClick = onClear) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(L(lang, "Limpar", "Clear"))
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            if (history.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        L(lang, "As músicas exibidas pelas rádios ao vivo aparecem aqui para você abrir no Spotify ou YouTube Music.", "Songs broadcast by live stations will appear here so you can open them in Spotify or YouTube Music."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(24.dp),
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                ) {
                    items(history, key = { it.id }, contentType = { "song_history_row" }) { entry ->
                        Surface(
                            shape = RoundedCornerShape(20.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (entry.artworkUrl.isNotBlank()) {
                                    SongCoverArt(entry.artworkUrl, entry.songTitle, Modifier.size(54.dp), corner = 14.dp)
                                } else {
                                    Surface(
                                        shape = RoundedCornerShape(14.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        modifier = Modifier.size(54.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Default.MusicNote,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.size(24.dp),
                                            )
                                        }
                                    }
                                }
                                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                    Text(
                                        entry.songTitle,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val timeStr = formatRelativeTime(entry.timestampMs, lang)
                                    val sub = listOf(entry.stationName, timeStr).filter { it.isNotBlank() }.joinToString(" · ")
                                    Text(
                                        sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                    Spacer(Modifier.height(8.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            onClick = { onOpenSpotify(entry.songTitle) },
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                        ) {
                                            Row(Modifier.padding(horizontal = 11.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Text("Spotify", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                                Spacer(Modifier.width(4.dp))
                                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                            }
                                        }
                                        Surface(
                                            onClick = { onOpenYouTubeMusic(entry.songTitle) },
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.secondaryContainer,
                                        ) {
                                            Row(Modifier.padding(horizontal = 11.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                                Text("YT Music", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSecondaryContainer)
                                                Spacer(Modifier.width(4.dp))
                                                Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onSecondaryContainer)
                                            }
                                        }
                                        Surface(
                                            onClick = {
                                                val share = Intent(Intent.ACTION_SEND).apply {
                                                    type = "text/plain"
                                                    putExtra(Intent.EXTRA_TEXT, "🎵 ${entry.songTitle} (${entry.stationName} · Onda)")
                                                }
                                                runCatching { context.startActivity(Intent.createChooser(share, null)) }
                                            },
                                            shape = RoundedCornerShape(999.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        ) {
                                            Box(Modifier.padding(horizontal = 9.dp, vertical = 5.dp), contentAlignment = Alignment.Center) {
                                                Icon(Icons.Default.Share, contentDescription = L(lang, "Compartilhar", "Share"), modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun AddCustomStationDialog(
    lang: AppLanguage,
    onAdd: (name: String, url: String, country: String, genre: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var country by remember { mutableStateOf("") }
    var genre by remember { mutableStateOf("") }
    val valid = name.isNotBlank() && (url.trim().startsWith("http://") || url.trim().startsWith("https://"))

    AlertDialog(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        onDismissRequest = onDismiss,
        title = { Text(L(lang, "Adicionar Rádio Manual", "Add Custom Radio")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(L(lang, "Nome da estação", "Station name")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("custom_radio_name"),
                )
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(L(lang, "URL do stream (MP3/AAC/M3U8)", "Stream URL (MP3/AAC/M3U8)")) },
                    placeholder = { Text("https://...") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("custom_radio_url"),
                )
                OutlinedTextField(
                    value = country,
                    onValueChange = { country = it },
                    label = { Text(L(lang, "País (opcional)", "Country (optional)")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("custom_radio_country"),
                )
                OutlinedTextField(
                    value = genre,
                    onValueChange = { genre = it },
                    label = { Text(L(lang, "Gênero (opcional)", "Genre (optional)")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("custom_radio_genre"),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = valid,
                onClick = { onAdd(name, url, country, genre); onDismiss() },
                modifier = Modifier.testTag("custom_radio_confirm"),
            ) {
                Text(L(lang, "Adicionar", "Add"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("custom_radio_cancel")) {
                Text(L(lang, "Cancelar", "Cancel"))
            }
        },
    )
}

fun openExternalMusicSearch(context: Context, songQuery: String, spotify: Boolean) {
    val encoded = URLEncoder.encode(songQuery.trim(), "UTF-8")
    val url = if (spotify) {
        "https://open.spotify.com/search/$encoded"
    } else {
        "https://music.youtube.com/search?q=$encoded"
    }
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
