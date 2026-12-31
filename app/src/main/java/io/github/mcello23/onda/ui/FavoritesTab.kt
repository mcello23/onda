package io.github.mcello23.onda.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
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
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragIndicator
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
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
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

// Number of fixed LazyColumn header items above "edit-*" rows when editing && query.isEmpty()
private const val REORDER_HEADER_ITEM_COUNT = 2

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
    initialReorderUuid: String? = null,
    onConsumedInitialReorder: () -> Unit = {},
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

    // Working copy used during live drag-and-drop so we persist cleanly once on drop
    var workingList by remember { mutableStateOf(favorites) }
    var draggedUuid by remember { mutableStateOf<String?>(null) }
    var dragFingerY by remember { mutableFloatStateOf(0f) }
    var grabOffsetInCardY by remember { mutableFloatStateOf(0f) }
    var draggedCardSizePx by remember { mutableIntStateOf(0) }
    var autoScrollSpeedPx by remember { mutableFloatStateOf(0f) }

    // Tap-to-Select & Tap-Destination state ("selecionar estação -> tocar na nova posição")
    var selectedMoveUuid by rememberSaveable { mutableStateOf<String?>(null) }
    var undoSnapshot by remember { mutableStateOf<List<String>?>(null) }
    var jumpDialogStation by remember { mutableStateOf<Station?>(null) }

    LaunchedEffect(favorites) {
        if (draggedUuid == null) {
            workingList = favorites
        }
        if (selectedMoveUuid != null && favorites.none { it.uuid == selectedMoveUuid }) {
            selectedMoveUuid = null
        }
    }

    // Support jumping straight into Reorder mode from Home long-press
    LaunchedEffect(initialReorderUuid) {
        val targetId = initialReorderUuid ?: return@LaunchedEffect
        if (favorites.size > 1) {
            search = ""
            editing = true
            selectedMoveUuid = targetId
            val idx = favorites.indexOfFirst { it.uuid == targetId }
            if (idx >= 0) {
                listState.scrollToItem((REORDER_HEADER_ITEM_COUNT + idx - 1).coerceAtLeast(0))
            }
        }
        onConsumedInitialReorder()
    }

    val latestOnReorder by rememberUpdatedState(onReorderFavorites)

    fun commitNewOrder(newStations: List<Station>, recordUndo: Boolean = true) {
        val currentIds = workingList.map { it.uuid }
        val nextIds = newStations.map { it.uuid }
        if (currentIds == nextIds) return
        if (recordUndo) {
            undoSnapshot = currentIds
        }
        workingList = newStations
        latestOnReorder(nextIds)
    }

    fun moveSingleStation(fromIdx: Int, toIdx: Int) {
        val current = workingList
        if (fromIdx !in current.indices || toIdx !in current.indices || fromIdx == toIdx) return
        undoSnapshot = current.map { it.uuid }
        val mutable = current.toMutableList()
        val moved = mutable.removeAt(fromIdx)
        mutable.add(toIdx, moved)
        workingList = mutable
        onMoveFavorite(fromIdx, toIdx)
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }

    fun trySwapDraggedItem(movingDown: Boolean): Boolean {
        val activeId = draggedUuid ?: return false
        val currentOrder = workingList
        val fromIdx = currentOrder.indexOfFirst { it.uuid == activeId }
        if (fromIdx == -1) return false

        val slots = listState.layoutInfo.visibleItemsInfo
            .filter { (it.key as? String)?.startsWith("edit-") == true }
            .sortedBy { it.offset }
        if (slots.isEmpty()) return false

        val baseListIdx = (slots.first().index - REORDER_HEADER_ITEM_COUNT).coerceAtLeast(0)
        val itemHeight = draggedCardSizePx.takeIf { it > 0 } ?: slots.first().size
        val floatingCenterY = (dragFingerY - grabOffsetInCardY) + (itemHeight / 2f)

        val matchedSlotIdx = if (movingDown) {
            slots.indexOfLast { slot -> floatingCenterY >= slot.offset + (slot.size / 2f) }
        } else {
            slots.indexOfFirst { slot -> floatingCenterY <= slot.offset + (slot.size / 2f) }
        }
        if (matchedSlotIdx == -1) return false

        val toIdx = (baseListIdx + matchedSlotIdx).coerceIn(0, currentOrder.lastIndex)
        if (toIdx == fromIdx) return false
        if (movingDown && toIdx < fromIdx) return false
        if (!movingDown && toIdx > fromIdx) return false

        val firstAnchorIdx = listState.firstVisibleItemIndex
        val firstAnchorOffset = listState.firstVisibleItemScrollOffset
        val touchesFirstVisible =
            (REORDER_HEADER_ITEM_COUNT + fromIdx) == firstAnchorIdx ||
                (REORDER_HEADER_ITEM_COUNT + toIdx) == firstAnchorIdx

        val mutable = currentOrder.toMutableList()
        val moved = mutable.removeAt(fromIdx)
        mutable.add(toIdx, moved)
        workingList = mutable

        if (touchesFirstVisible) {
            listState.requestScrollToItem(firstAnchorIdx, firstAnchorOffset)
        }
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

    val handleZoneWidthPx = with(density) { 80.dp.toPx() }
    val rightButtonsWidthPx = with(density) { 154.dp.toPx() }
    val edgeThresholdPx = with(density) { 96.dp.toPx() }
    val maxScrollSpeedPx = with(density) { 24.dp.toPx() }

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
                    // PointerEventPass.Initial runs TOP-DOWN before LazyColumn.scrollable (Main pass),
                    // preventing LazyColumn from ever stealing vertical drags on the handle or held cards!
                    Modifier.pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                            val x = down.position.x
                            if (x > size.width - rightButtonsWidthPx) {
                                return@awaitEachGesture
                            }

                            val hitItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                                val keyStr = info.key as? String ?: return@firstOrNull false
                                keyStr.startsWith("edit-") &&
                                    down.position.y >= info.offset &&
                                    down.position.y <= (info.offset + info.size)
                            } ?: return@awaitEachGesture

                            val hitUuid = (hitItem.key as String).removePrefix("edit-")
                            val isDirectHandleTouch = x <= handleZoneWidthPx
                            var activeFingerY = down.position.y

                            if (isDirectHandleTouch) {
                                // Instant drag on the ⋮⋮ grip handle: consume DOWN in Initial pass immediately
                                // so LazyColumn.scrollable and row clickable never claim this pointer.
                                down.consume()
                            } else {
                                // Touch on card body: quick flick scrolls list; quick tap selects/drops; >=200ms hold drags!
                                val slop = viewConfiguration.touchSlop
                                val holdThresholdMs = 200L
                                val cancelledBeforeHold = withTimeoutOrNull(holdThresholdMs) {
                                    while (true) {
                                        val ev = awaitPointerEvent(PointerEventPass.Initial)
                                        val ch = ev.changes.firstOrNull { it.id == down.id }
                                        if (ch == null || !ch.pressed) return@withTimeoutOrNull true
                                        activeFingerY = ch.position.y
                                        val heldMs = ch.uptimeMillis - down.uptimeMillis
                                        if (heldMs >= holdThresholdMs) {
                                            ch.consume()
                                            return@withTimeoutOrNull false
                                        }
                                        if ((ch.position - down.position).getDistance() > slop) {
                                            return@withTimeoutOrNull true
                                        }
                                    }
                                    @Suppress("UNREACHABLE_CODE")
                                    true
                                }
                                if (cancelledBeforeHold == true) return@awaitEachGesture
                            }

                            val startSnapshot = workingList.map { it.uuid }
                            val latestHitInfo = listState.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.key == "edit-$hitUuid" } ?: hitItem
                            selectedMoveUuid = null
                            grabOffsetInCardY = (activeFingerY - latestHitInfo.offset).coerceIn(
                                0f,
                                latestHitInfo.size.toFloat().coerceAtLeast(1f),
                            )
                            draggedCardSizePx = latestHitInfo.size
                            dragFingerY = activeFingerY
                            draggedUuid = hitUuid
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)

                            try {
                                var prevY = activeFingerY
                                while (true) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!ch.pressed) {
                                        ch.consume()
                                        break
                                    }
                                    val newY = ch.position.y
                                    val dy = newY - prevY
                                    prevY = newY
                                    ch.consume()
                                    dragFingerY = newY

                                    val viewportTop = listState.layoutInfo.viewportStartOffset.toFloat()
                                    val viewportBottom = listState.layoutInfo.viewportEndOffset.toFloat()
                                    autoScrollSpeedPx = when {
                                        newY < viewportTop + edgeThresholdPx -> {
                                            val ratio = ((viewportTop + edgeThresholdPx - newY) / edgeThresholdPx)
                                                .coerceIn(0.18f, 1f)
                                            -maxScrollSpeedPx * ratio
                                        }
                                        newY > viewportBottom - edgeThresholdPx -> {
                                            val ratio = ((newY - (viewportBottom - edgeThresholdPx)) / edgeThresholdPx)
                                                .coerceIn(0.18f, 1f)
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
                                val finalIds = workingList.map { it.uuid }
                                if (finalIds != startSnapshot) {
                                    undoSnapshot = startSnapshot
                                    latestOnReorder(finalIds)
                                }
                                draggedUuid = null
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
        // Item 0: Header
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
                    FilledTonalButton(
                        onClick = {
                            editing = !editing
                            selectedMoveUuid = null
                            if (!editing) undoSnapshot = null
                        },
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.testTag("favorites_reorder_toggle"),
                    ) {
                        Icon(
                            if (editing) Icons.Default.Check else Icons.Default.SwapVert,
                            contentDescription = null,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (editing) L(lang, "Pronto", "Done") else L(lang, "Ordenar", "Reorder"),
                            fontWeight = FontWeight.Bold,
                        )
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

        // Item 1: Filter bar when browsing, OR Reorder toolbar + active "Selected-to-Move" bar when editing
        if (favorites.isNotEmpty()) {
            if (editing && query.isEmpty()) {
                item(key = "favorites_reorder_toolbar") {
                    val selectedStation = remember(workingList, selectedMoveUuid) {
                        selectedMoveUuid?.let { id -> workingList.firstOrNull { it.uuid == id } }
                    }
                    val selectedIdx = remember(workingList, selectedMoveUuid) {
                        selectedMoveUuid?.let { id -> workingList.indexOfFirst { it.uuid == id } } ?: -1
                    }

                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = if (selectedStation != null) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = BorderStroke(
                            1.dp,
                            if (selectedStation != null) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                        ),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    ) {
                        if (selectedStation != null && selectedIdx >= 0) {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    StationArt(selectedStation, Modifier.size(34.dp), corner = 10.dp)
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            L(
                                                lang,
                                                "Movendo #${selectedIdx + 1}: ${selectedStation.displayName}",
                                                "Moving #${selectedIdx + 1}: ${selectedStation.displayName}",
                                            ),
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            L(
                                                lang,
                                                "Role a lista e toque na posição onde quer soltar, ou use os atalhos:",
                                                "Scroll and tap any row to drop it there, or use quick actions:",
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
                                        )
                                    }
                                    IconButton(
                                        onClick = { selectedMoveUuid = null },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(
                                            Icons.Default.Close,
                                            contentDescription = L(lang, "Cancelar seleção", "Cancel selection"),
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    if (selectedIdx > 0) {
                                        AssistChip(
                                            onClick = {
                                                moveSingleStation(selectedIdx, 0)
                                                selectedMoveUuid = null
                                            },
                                            leadingIcon = {
                                                Icon(Icons.Default.VerticalAlignTop, contentDescription = null, modifier = Modifier.size(16.dp))
                                            },
                                            label = { Text(L(lang, "Ir para #1 (Topo)", "Move to #1 (Top)"), fontWeight = FontWeight.Bold) },
                                            modifier = Modifier.testTag("fav_selected_to_top"),
                                            shape = RoundedCornerShape(999.dp),
                                        )
                                        AssistChip(
                                            onClick = { moveSingleStation(selectedIdx, selectedIdx - 1) },
                                            leadingIcon = {
                                                Icon(Icons.Default.ArrowUpward, contentDescription = null, modifier = Modifier.size(16.dp))
                                            },
                                            label = { Text(L(lang, "Subir 1", "Up 1")) },
                                            modifier = Modifier.testTag("fav_selected_up"),
                                            shape = RoundedCornerShape(999.dp),
                                        )
                                    }
                                    if (selectedIdx < workingList.lastIndex) {
                                        AssistChip(
                                            onClick = { moveSingleStation(selectedIdx, selectedIdx + 1) },
                                            leadingIcon = {
                                                Icon(Icons.Default.ArrowDownward, contentDescription = null, modifier = Modifier.size(16.dp))
                                            },
                                            label = { Text(L(lang, "Descer 1", "Down 1")) },
                                            modifier = Modifier.testTag("fav_selected_down"),
                                            shape = RoundedCornerShape(999.dp),
                                        )
                                        AssistChip(
                                            onClick = {
                                                moveSingleStation(selectedIdx, workingList.lastIndex)
                                                selectedMoveUuid = null
                                            },
                                            leadingIcon = {
                                                Icon(Icons.Default.VerticalAlignBottom, contentDescription = null, modifier = Modifier.size(16.dp))
                                            },
                                            label = { Text(L(lang, "Ir para o fim", "Move to end")) },
                                            shape = RoundedCornerShape(999.dp),
                                        )
                                    }
                                }
                            }
                        } else {
                            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                                Text(
                                    L(
                                        lang,
                                        "Arraste pela alça ⋮⋮, toque numa rádio e depois onde quer soltar, ou use ⤒ para ir ao #1.",
                                        "Drag by the ⋮⋮ handle, tap a station then tap where to drop it, or tap ⤒ for #1.",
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
                }
            } else {
                item(key = "favorites_search_bar") {
                    OutlinedTextField(
                        value = search,
                        onValueChange = {
                            search = it
                            if (it.isNotBlank()) {
                                editing = false
                                selectedMoveUuid = null
                            }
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
            // Reorder rows (Items 2..N+1): Drag handle (0ms), Hold-anywhere drag (200ms), Tap-to-Select & Tap-to-Drop, 1-Tap #1, and #Rank picker!
            itemsIndexed(
                items = workingList,
                key = { _, s -> "edit-${s.uuid}" },
                contentType = { _, _ -> "fav_reorder_row" },
            ) { idx, station ->
                val isDragging = draggedUuid == station.uuid
                val isSelectedToMove = selectedMoveUuid == station.uuid
                val hasActiveSelection = selectedMoveUuid != null

                val rowModifier = if (isDragging) {
                    Modifier
                        .zIndex(10f)
                        .graphicsLayer {
                            val laidOutOffset = listState.layoutInfo.visibleItemsInfo
                                .firstOrNull { it.key == "edit-${station.uuid}" }
                                ?.offset
                                ?.toFloat()
                            translationY = if (laidOutOffset != null) {
                                (dragFingerY - grabOffsetInCardY) - laidOutOffset
                            } else {
                                0f
                            }
                            scaleX = 1.025f
                            scaleY = 1.025f
                        }
                } else {
                    Modifier.animateItem()
                }

                Surface(
                    onClick = {
                        // In Reorder mode, tapping selects a station to move — or drops the selected station right here!
                        val activeSelId = selectedMoveUuid
                        if (activeSelId == null) {
                            selectedMoveUuid = station.uuid
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        } else if (activeSelId == station.uuid) {
                            selectedMoveUuid = null
                        } else {
                            val fromIdx = workingList.indexOfFirst { it.uuid == activeSelId }
                            if (fromIdx != -1) {
                                moveSingleStation(fromIdx, idx)
                            }
                            selectedMoveUuid = null
                        }
                    },
                    shape = RoundedCornerShape(20.dp),
                    shadowElevation = if (isDragging) 14.dp else 0.dp,
                    tonalElevation = if (isDragging || isSelectedToMove) 6.dp else 0.dp,
                    color = when {
                        isDragging -> MaterialTheme.colorScheme.surfaceContainerHighest
                        isSelectedToMove -> MaterialTheme.colorScheme.primaryContainer
                        else -> MaterialTheme.colorScheme.surfaceContainer
                    },
                    border = when {
                        isDragging || isSelectedToMove -> BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                        hasActiveSelection -> BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                        else -> null
                    },
                    modifier = rowModifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .testTag("fav_reorder_row_${station.uuid}"),
                ) {
                    Row(
                        Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // Prominent tactile drag grip pill (0..80dp from screen left, instant PointerEventPass.Initial drag)
                        Box(
                            modifier = Modifier
                                .size(width = 48.dp, height = 46.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .background(
                                    if (isDragging || isSelectedToMove) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    }
                                )
                                .testTag("fav_drag_${station.uuid}"),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Default.DragIndicator,
                                contentDescription = L(lang, "Arrastar para mover", "Drag to reorder"),
                                tint = if (isDragging || isSelectedToMove) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                modifier = Modifier.size(24.dp),
                            )
                        }

                        Spacer(Modifier.width(8.dp))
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
                                when {
                                    isSelectedToMove -> L(lang, "Selecionada — toque no destino", "Selected — tap destination")
                                    hasActiveSelection -> L(lang, "Toque para soltar na #${idx + 1}", "Tap to drop at #${idx + 1}")
                                    else -> "${station.flag} ${station.qualityBadge.ifBlank { station.country }}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (isSelectedToMove || hasActiveSelection) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isSelectedToMove || hasActiveSelection) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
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
                                onClick = { moveSingleStation(idx, 0) },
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
                                onClick = { moveSingleStation(0, workingList.lastIndex) },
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
            // Expressive 2-column grid for browsing all favorites cleanly.
            // Long-pressing any card opens Reorder mode with THAT card pre-selected to move!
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
                                            selectedMoveUuid = station.uuid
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
                    moveSingleStation(currentIdx, destIdx)
                    selectedMoveUuid = null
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
