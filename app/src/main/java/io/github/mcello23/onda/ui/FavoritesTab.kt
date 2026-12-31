package io.github.mcello23.onda.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SortByAlpha
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.VerticalAlignBottom
import androidx.compose.material.icons.filled.VerticalAlignTop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import io.github.mcello23.onda.data.AppLanguage
import io.github.mcello23.onda.data.Library
import io.github.mcello23.onda.data.Station
import io.github.mcello23.onda.data.StreamVariant
import java.util.Locale

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun FavoritesTab(
    lang: AppLanguage,
    favorites: List<Station>,
    now: NowPlaying,
    onPlayStation: (Station, String) -> Unit,
    onToggleFavorite: (Station) -> Unit,
    onMoveFavorite: (Int, Int) -> Unit,
    onReorderFavorites: (List<String>) -> Unit = {},
    onOpenAddCustom: () -> Unit,
    onOpenExplore: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val listState = rememberLazyListState()

    var search by rememberSaveable { mutableStateOf("") }
    var editing by rememberSaveable { mutableStateOf(false) }

    if (favorites.size <= 1 && editing) {
        editing = false
    }

    // Working copy used during live drag-and-drop so we only persist once on drop (zero jank / disk spam)
    var workingList by remember { mutableStateOf(favorites) }
    var draggedUuid by remember { mutableStateOf<String?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    var autoScrollSpeedPx by remember { mutableFloatStateOf(0f) }
    var undoSnapshot by remember { mutableStateOf<List<String>?>(null) }
    var jumpDialogStation by remember { mutableStateOf<Station?>(null) }

    LaunchedEffect(favorites, draggedUuid) {
        if (draggedUuid == null) {
            workingList = favorites
        }
    }

    val latestWorkingList by rememberUpdatedState(workingList)
    val latestOnReorder by rememberUpdatedState(onReorderFavorites)

    fun commitNewOrder(newStations: List<Station>, recordUndo: Boolean = true) {
        val currentIds = latestWorkingList.map { it.uuid }
        val nextIds = newStations.map { it.uuid }
        if (currentIds == nextIds) return
        if (recordUndo) {
            undoSnapshot = currentIds
        }
        workingList = newStations
        latestOnReorder(nextIds)
    }

    fun trySwapDraggedItem(movingDown: Boolean): Boolean {
        val activeId = draggedUuid ?: return false
        val activeKey = "edit-$activeId"
        val visible = listState.layoutInfo.visibleItemsInfo
        val currentInfo = visible.firstOrNull { it.key == activeKey } ?: return false
        val floatingCenterY = currentInfo.offset + dragOffsetY + (currentInfo.size / 2f)

        val targetInfo = if (movingDown) {
            visible.lastOrNull { candidate ->
                val k = candidate.key as? String ?: return@lastOrNull false
                k.startsWith("edit-") && k != activeKey &&
                    candidate.offset > currentInfo.offset &&
                    floatingCenterY >= candidate.offset + (candidate.size / 2f)
            }
        } else {
            visible.firstOrNull { candidate ->
                val k = candidate.key as? String ?: return@firstOrNull false
                k.startsWith("edit-") && k != activeKey &&
                    candidate.offset < currentInfo.offset &&
                    floatingCenterY <= candidate.offset + (candidate.size / 2f)
            }
        } ?: return false

        val targetUuid = (targetInfo.key as String).removePrefix("edit-")
        val currentOrder = latestWorkingList
        val fromIdx = currentOrder.indexOfFirst { it.uuid == activeId }
        val toIdx = currentOrder.indexOfFirst { it.uuid == targetUuid }
        if (fromIdx == -1 || toIdx == -1 || fromIdx == toIdx) return false

        val firstAnchorIdx = listState.firstVisibleItemIndex
        val firstAnchorOffset = listState.firstVisibleItemScrollOffset
        val touchesFirstVisible = currentInfo.index == firstAnchorIdx || targetInfo.index == firstAnchorIdx

        val mutable = currentOrder.toMutableList()
        val moved = mutable.removeAt(fromIdx)
        mutable.add(toIdx, moved)
        workingList = mutable

        if (touchesFirstVisible) {
            listState.requestScrollToItem(firstAnchorIdx, firstAnchorOffset)
        }
        dragOffsetY += (currentInfo.offset - targetInfo.offset).toFloat()
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        return true
    }

    // Smooth 60/120Hz edge auto-scrolling while dragging near top or bottom of the viewport
    LaunchedEffect(draggedUuid, autoScrollSpeedPx) {
        if (draggedUuid == null || autoScrollSpeedPx == 0f) return@LaunchedEffect
        while (draggedUuid != null && autoScrollSpeedPx != 0f) {
            withFrameNanos { }
            val scrolled = listState.scrollBy(autoScrollSpeedPx)
            if (scrolled != 0f) {
                trySwapDraggedItem(movingDown = scrolled > 0f)
            }
        }
    }

    val handleZoneWidthPx = with(density) { 68.dp.toPx() }
    val edgeThresholdPx = with(density) { 92.dp.toPx() }
    val maxScrollSpeedPx = with(density) { 22.dp.toPx() }

    val query = search.trim()
    val filtered = remember(favorites, query) {
        if (query.isEmpty()) favorites
        else favorites.filter { s ->
            s.displayName.contains(query, ignoreCase = true) ||
                s.tags.contains(query, ignoreCase = true) ||
                s.country.contains(query, ignoreCase = true)
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .testTag("favorites_tab")
            .then(
                if (editing && query.isEmpty()) {
                    Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (down.position.x > handleZoneWidthPx) return@awaitEachGesture

                            val hitItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                val keyStr = info.key as? String ?: return@firstOrNull false
                                keyStr.startsWith("edit-") &&
                                    down.position.y >= info.offset &&
                                    down.position.y <= (info.offset + info.size)
                            } ?: return@awaitEachGesture

                            var initialDeltaY = 0f
                            val dragStart = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                                change.consume()
                                initialDeltaY = overSlop
                            } ?: return@awaitEachGesture

                            val startSnapshot = latestWorkingList.map { it.uuid }
                            val hitUuid = (hitItem.key as String).removePrefix("edit-")
                            draggedUuid = hitUuid
                            dragOffsetY = initialDeltaY
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)

                            try {
                                verticalDrag(dragStart.id) { change ->
                                    val dy = change.positionChange().y
                                    change.consume()
                                    dragOffsetY += dy

                                    val viewportTop = listState.layoutInfo.viewportStartOffset.toFloat()
                                    val viewportBottom = listState.layoutInfo.viewportEndOffset.toFloat()
                                    val y = change.position.y
                                    autoScrollSpeedPx = when {
                                        y < viewportTop + edgeThresholdPx -> {
                                            val ratio = ((viewportTop + edgeThresholdPx - y) / edgeThresholdPx).coerceIn(0.15f, 1f)
                                            -maxScrollSpeedPx * ratio
                                        }
                                        y > viewportBottom - edgeThresholdPx -> {
                                            val ratio = ((y - (viewportBottom - edgeThresholdPx)) / edgeThresholdPx).coerceIn(0.15f, 1f)
                                            maxScrollSpeedPx * ratio
                                        }
                                        else -> 0f
                                    }

                                    if (dy != 0f) {
                                        trySwapDraggedItem(movingDown = dy > 0f)
                                    }
                                }
                            } finally {
                                autoScrollSpeedPx = 0f
                                val finalIds = latestWorkingList.map { it.uuid }
                                draggedUuid = null
                                dragOffsetY = 0f
                                if (finalIds != startSnapshot) {
                                    undoSnapshot = startSnapshot
                                    latestOnReorder(finalIds)
                                }
                            }
                        }
                    }
                } else {
                    Modifier
                }
            ),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Header
        item(key = "favorites_header") {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        L(lang, "Favoritos", "Favorites"),
                        style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    if (favorites.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                "${favorites.size}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
                if (favorites.size > 1 && query.isEmpty()) {
                    if (editing) {
                        FilledTonalButton(
                            onClick = {
                                editing = false
                                undoSnapshot = null
                            },
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.testTag("favorites_reorder_toggle"),
                        ) {
                            Icon(Icons.Default.Check, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(L(lang, "Pronto", "Done"), fontWeight = FontWeight.Bold)
                        }
                    } else {
                        TextButton(
                            onClick = { editing = true },
                            modifier = Modifier.testTag("favorites_reorder_toggle"),
                        ) {
                            Icon(
                                Icons.Default.SwapVert,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(L(lang, "Ordenar", "Reorder"), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
                IconButton(
                    onClick = onOpenAddCustom,
                    modifier = Modifier.testTag("favorites_add_custom"),
                ) {
                    Icon(Icons.Default.Add, contentDescription = L(lang, "Adicionar rádio", "Add radio"))
                }
            }
        }

        // Filter bar when browsing, OR Quick-Reorder helper & 1-tap sort chips when editing
        if (favorites.isNotEmpty()) {
            if (editing && query.isEmpty()) {
                item(key = "favorites_reorder_toolbar") {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Text(
                                L(
                                    lang,
                                    "Arraste pela alça ≡, use ⤒ para enviar ao #1 em 1 toque ou toque no número # para escolher a posição.",
                                    "Drag by the ≡ handle, tap ⤒ to jump to #1 in 1 tap, or tap the # badge to pick any position.",
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                undoSnapshot?.let { previousIds ->
                                    AssistChip(
                                        onClick = {
                                            val byId = workingList.associateBy { it.uuid }
                                            val restored = previousIds.mapNotNull { byId[it] } +
                                                workingList.filter { it.uuid !in previousIds.toSet() }
                                            undoSnapshot = null
                                            commitNewOrder(restored, recordUndo = false)
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        },
                                        leadingIcon = {
                                            Icon(Icons.AutoMirrored.Filled.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                                        },
                                        label = {
                                            Text(L(lang, "Desfazer", "Undo"), fontWeight = FontWeight.Bold)
                                        },
                                        colors = AssistChipDefaults.assistChipColors(
                                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                            labelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                            leadingIconContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                        ),
                                        shape = RoundedCornerShape(999.dp),
                                    )
                                }
                                AssistChip(
                                    onClick = {
                                        val sorted = workingList.sortedBy { it.displayName.lowercase(Locale.ROOT) }
                                        commitNewOrder(sorted)
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Default.SortByAlpha, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    label = { Text("A–Z") },
                                    shape = RoundedCornerShape(999.dp),
                                )
                                AssistChip(
                                    onClick = {
                                        val sorted = workingList.sortedByDescending { st ->
                                            Station.hdScore(StreamVariant(st.streamUrl, st.codec, st.bitrate, st.hls), onWifi = true)
                                        }
                                        commitNewOrder(sorted)
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Default.HighQuality, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    label = { Text(L(lang, "Qualidade HD", "HD first")) },
                                    shape = RoundedCornerShape(999.dp),
                                )
                                AssistChip(
                                    onClick = {
                                        val sorted = workingList.sortedWith(
                                            compareBy<Station> { it.countrycode.ifBlank { "ZZ" } }
                                                .thenBy { it.displayName.lowercase(Locale.ROOT) }
                                        )
                                        commitNewOrder(sorted)
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Default.Public, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    label = { Text(L(lang, "Por país", "By country")) },
                                    shape = RoundedCornerShape(999.dp),
                                )
                                AssistChip(
                                    onClick = {
                                        commitNewOrder(workingList.reversed())
                                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Default.SwapVert, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    label = { Text(L(lang, "Inverter", "Reverse")) },
                                    shape = RoundedCornerShape(999.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                item(key = "favorites_search_bar") {
                    OutlinedTextField(
                        value = search,
                        onValueChange = {
                            search = it
                            if (it.isNotBlank()) editing = false
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(999.dp),
                        placeholder = { Text(L(lang, "Filtrar seus favoritos...", "Filter your favorites...")) },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (search.isNotEmpty()) {
                                IconButton(
                                    onClick = { search = "" },
                                    modifier = Modifier.testTag("favorites_search_clear"),
                                ) {
                                    Icon(Icons.Default.Clear, contentDescription = L(lang, "Limpar", "Clear"))
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .testTag("favorites_search_input"),
                    )
                }
            }
        }

        if (favorites.isEmpty()) {
            item(key = "favorites_empty") {
                Surface(
                    shape = RoundedCornerShape(24.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Column(
                        Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(56.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Favorite,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(28.dp),
                                )
                            }
                        }
                        Text(
                            L(lang, "Nenhum favorito salvo", "No saved favorites yet"),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            L(
                                lang,
                                "As estações que você favoritar aparecem aqui, no atalho da tela inicial, nos widgets e no Android Auto.",
                                "Stations you favorite show up here, in the Home shortcut, on widgets, and in Android Auto.",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FilledTonalButton(
                            onClick = onOpenExplore,
                            modifier = Modifier.testTag("favorites_empty_explore"),
                        ) {
                            Icon(Icons.Default.Explore, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(L(lang, "Explorar estações", "Explore stations"))
                        }
                    }
                }
            }
        } else if (filtered.isEmpty()) {
            item(key = "favorites_no_match") {
                Box(
                    Modifier.fillMaxWidth().padding(32.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        L(lang, "Nenhum favorito encontrado para \"$query\".", "No favorites match \"$query\"."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        } else if (editing) {
            // Drag-and-drop + 1-tap Move-to-Top + Tappable #Rank Jump List
            itemsIndexed(
                items = workingList,
                key = { _, s -> "edit-${s.uuid}" },
                contentType = { _, _ -> "fav_reorder_row" },
            ) { idx, station ->
                val isCurrent = !now.isPodcast && now.station?.uuid == station.uuid
                val isDragging = draggedUuid == station.uuid

                val rowModifier = if (isDragging) {
                    Modifier
                        .zIndex(10f)
                        .graphicsLayer {
                            translationY = dragOffsetY
                            scaleX = 1.025f
                            scaleY = 1.025f
                        }
                } else {
                    Modifier.animateItem()
                }

                Surface(
                    onClick = { onPlayStation(station, Library.FAVORITES) },
                    shape = RoundedCornerShape(20.dp),
                    shadowElevation = if (isDragging) 12.dp else 0.dp,
                    tonalElevation = if (isDragging) 6.dp else 0.dp,
                    color = when {
                        isDragging -> MaterialTheme.colorScheme.surfaceContainerHighest
                        isCurrent -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainer
                    },
                    border = when {
                        isDragging -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                        isCurrent -> BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                        else -> null
                    },
                    modifier = rowModifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                ) {
                    Row(
                        Modifier.padding(start = 4.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Tactile immediate drag-handle grip zone (0..68dp from screen left)
                        Box(
                            modifier = Modifier
                                .size(width = 44.dp, height = 46.dp)
                                .testTag("fav_drag_${station.uuid}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.DragHandle,
                                contentDescription = L(lang, "Arrastar para mover", "Drag to reorder"),
                                tint = if (isDragging) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        StationArt(station, Modifier.size(44.dp), corner = 13.dp)

                        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                            Text(
                                station.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                "${station.flag} ${station.qualityBadge.ifBlank { station.country }}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        // Tappable #Rank pill -> jump directly to any position (1..N)
                        Surface(
                            onClick = { jumpDialogStation = station },
                            shape = RoundedCornerShape(999.dp),
                            color = if (idx == 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.testTag("fav_rank_${station.uuid}"),
                        ) {
                            Text(
                                "#${idx + 1}",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = if (idx == 0) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            )
                        }

                        // 1-Tap Move to Top (#1) (or Move to Bottom when already at #1)
                        if (idx > 0) {
                            IconButton(
                                onClick = {
                                    undoSnapshot = workingList.map { it.uuid }
                                    onMoveFavorite(idx, 0)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                },
                                modifier = Modifier.size(38.dp).testTag("fav_top_${station.uuid}"),
                            ) {
                                Icon(
                                    Icons.Default.VerticalAlignTop,
                                    contentDescription = L(lang, "Mover para o topo", "Move to top"),
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        } else if (workingList.size > 1) {
                            IconButton(
                                onClick = {
                                    undoSnapshot = workingList.map { it.uuid }
                                    onMoveFavorite(0, workingList.lastIndex)
                                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                },
                                modifier = Modifier.size(38.dp).testTag("fav_bottom_${station.uuid}"),
                            ) {
                                Icon(
                                    Icons.Default.VerticalAlignBottom,
                                    contentDescription = L(lang, "Mover para o fim", "Move to bottom"),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }

                        IconButton(
                            onClick = { onToggleFavorite(station) },
                            modifier = Modifier.size(38.dp),
                        ) {
                            Icon(
                                Icons.Default.Favorite,
                                contentDescription = "Unfavorite ${station.displayName}",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        } else {
            // Expressive 2-column grid for browsing all favorites cleanly (long-press any card to enter Reorder mode!)
            val rows = filtered.chunked(2)
            itemsIndexed(
                rows,
                key = { rowIdx, pair -> "fav-row-$rowIdx-${pair.first().uuid}" },
                contentType = { _, _ -> "fav_grid_row" },
            ) { _, pair ->
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    pair.forEach { station ->
                        val isCurrent = !now.isPodcast && now.station?.uuid == station.uuid
                        val isPlaying = isCurrent && now.playWhenReady
                        val cardShape = RoundedCornerShape(20.dp)
                        Surface(
                            modifier = Modifier
                                .weight(1f)
                                .clip(cardShape)
                                .combinedClickable(
                                    onClick = { onPlayStation(station, Library.FAVORITES) },
                                    onLongClick = {
                                        if (favorites.size > 1 && query.isEmpty()) {
                                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                            editing = true
                                        }
                                    },
                                ),
                            shape = cardShape,
                            color = if (isCurrent) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainer,
                            border = if (isCurrent) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null,
                        ) {
                            Row(
                                Modifier.padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                StationArt(station, Modifier.size(46.dp), corner = 14.dp)
                                Column(Modifier.weight(1f).padding(start = 10.dp, end = 4.dp)) {
                                    Text(
                                        station.displayName,
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        if (isPlaying) {
                                            AnimatedEqualizerBars(modifier = Modifier.size(11.dp))
                                        }
                                        Text(
                                            "${station.flag} ${station.qualityBadge.ifBlank { station.country }}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }
    }

    // Instant "Move to Position #1..#N" Dialog when tapping any #Rank badge
    jumpDialogStation?.let { targetStation ->
        val currentIdx = workingList.indexOfFirst { it.uuid == targetStation.uuid }
        if (currentIdx == -1) {
            jumpDialogStation = null
        } else {
            val total = workingList.size
            var posText by remember(targetStation.uuid, currentIdx) { mutableStateOf("${currentIdx + 1}") }
            val parsedPos = posText.trim().toIntOrNull()
            val targetIdx = parsedPos?.minus(1)?.coerceIn(0, total - 1)

            fun jumpTo(destIdx: Int) {
                if (destIdx != currentIdx && destIdx in 0 until total) {
                    undoSnapshot = workingList.map { it.uuid }
                    onMoveFavorite(currentIdx, destIdx)
                    haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                }
                jumpDialogStation = null
            }

            val presetPositions = remember(total) {
                listOf(1, 2, 3, 5, 10, total).filter { it in 1..total }.distinct()
            }

            AlertDialog(
                onDismissRequest = { jumpDialogStation = null },
                title = {
                    Text(
                        targetStation.displayName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        fontWeight = FontWeight.Bold,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            L(
                                lang,
                                "Escolha a nova posição (1 a $total) em 1 toque:",
                                "Pick a new position (1 to $total) in 1 tap:",
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            presetPositions.forEach { pos ->
                                val label = when (pos) {
                                    1 -> L(lang, "#1 Topo", "#1 Top")
                                    total -> L(lang, "#$total Fim", "#$total End")
                                    else -> "#$pos"
                                }
                                AssistChip(
                                    onClick = { jumpTo(pos - 1) },
                                    label = { Text(label, fontWeight = FontWeight.Bold) },
                                    shape = RoundedCornerShape(999.dp),
                                )
                            }
                        }
                        OutlinedTextField(
                            value = posText,
                            onValueChange = { next ->
                                if (next.length <= 4 && next.all { it.isDigit() }) {
                                    posText = next
                                }
                            },
                            label = { Text(L(lang, "Posição exata (1–$total)", "Exact position (1–$total)")) },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { targetIdx?.let(::jumpTo) },
                        enabled = targetIdx != null && targetIdx != currentIdx,
                    ) {
                        Text(L(lang, "Mover", "Move"))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { jumpDialogStation = null }) {
                        Text(L(lang, "Cancelar", "Cancel"))
                    }
                },
            )
        }
    }
}
