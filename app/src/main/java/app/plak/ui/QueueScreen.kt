package app.plak.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.plak.R
import app.plak.innertube.Song
import app.plak.playback.PlayerUiState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * The play queue: tap a song to jump to it, remove it with its cross, or drag its handle to
 * move it. While a drag is in progress the list shows a local order; the player is told once,
 * on release, with a single move from the original to the final position.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(
    state: PlayerUiState,
    onBack: () -> Unit,
    onSkipTo: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val entries = remember(state.queue) { queueEntries(state.queue) }
    val currentKey = entries.getOrNull(state.currentIndex)?.key
    // Open with the current song in view, one song of context above it.
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (state.currentIndex - 1).coerceAtLeast(0))
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val reorder = remember(listState) {
        QueueReorderState(
            listState,
            scope,
            edgePx = with(density) { 72.dp.toPx() },
            maxStepPx = with(density) { 14.dp.toPx() },
        )
    }
    SideEffect {
        reorder.entries = entries
        reorder.queue = state.queue
        reorder.onMove = onMove
    }
    LaunchedEffect(reorder) { reorder.runAutoScroll() }
    LaunchedEffect(state.queue) { reorder.onQueueChanged(state.queue) }
    // Safety net: never hold a local order for long if the player does not report the move.
    val pending = reorder.isPending
    LaunchedEffect(pending) {
        if (pending) {
            delay(1500)
            reorder.clearPending()
        }
    }
    // Follow playback: when the song changes and the new one is off screen, scroll to it.
    val latestCurrent = rememberUpdatedState(currentKey)
    val latestEntries = rememberUpdatedState(entries)
    LaunchedEffect(listState) {
        snapshotFlow { latestCurrent.value }.drop(1).collectLatest { key ->
            if (key == null || reorder.isBusy) return@collectLatest
            val index = latestEntries.value.indexOfFirst { it.key == key }
            if (index < 0) return@collectLatest
            val layout = listState.layoutInfo
            val shown = layout.visibleItemsInfo.any {
                it.key == key && it.offset >= layout.viewportStartOffset && it.offset + it.size <= layout.viewportEndOffset
            }
            if (!shown) listState.animateScrollToItem((index - 1).coerceAtLeast(0))
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.queue))
                        Text(
                            pluralStringResource(R.plurals.queue_count, state.queue.size, state.queue.size),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        val shownEntries = reorder.items ?: entries
        if (shownEntries.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding).padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    stringResource(R.string.queue_empty),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            }
            return@Scaffold
        }
        val layoutDirection = LocalLayoutDirection.current
        LazyColumn(
            state = listState,
            // The top inset is padding (not content padding) so the auto-scroll edges are the
            // visible part of the list.
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
            contentPadding = PaddingValues(
                start = padding.calculateStartPadding(layoutDirection),
                end = padding.calculateEndPadding(layoutDirection),
                bottom = padding.calculateBottomPadding() + 8.dp,
            ),
        ) {
            itemsIndexed(shownEntries, key = { _, entry -> entry.key }, contentType = { _, _ -> "song" }) { position, entry ->
                val lifted = reorder.isLifted(entry.key)
                QueueRow(
                    entry = entry,
                    position = position,
                    count = shownEntries.size,
                    isCurrent = entry.key == currentKey,
                    reorder = reorder,
                    onSkipTo = onSkipTo,
                    onRemove = onRemove,
                    onMove = onMove,
                    modifier = Modifier
                        .zIndex(if (lifted) 1f else 0f)
                        .graphicsLayer { translationY = reorder.translationOf(entry.key) }
                        .then(if (lifted) Modifier else Modifier.animateItem()),
                )
            }
        }
    }
}

@Composable
private fun QueueRow(
    entry: QueueEntry,
    position: Int,
    count: Int,
    isCurrent: Boolean,
    reorder: QueueReorderState,
    onSkipTo: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    modifier: Modifier,
) {
    val dragging = reorder.draggedKey == entry.key
    // A dragged row must stay composed even if the list would otherwise drop it.
    val pinnable = LocalPinnableContainer.current
    DisposableEffect(dragging) {
        val handle = if (dragging) pinnable?.pin() else null
        onDispose { handle?.release() }
    }
    val enabled = !reorder.isBusy
    val elevation by animateDpAsState(if (dragging) 6.dp else 0.dp, label = "queue row elevation")
    val nowPlaying = stringResource(R.string.now_playing)
    val moveUp = stringResource(R.string.move_up)
    val moveDown = stringResource(R.string.move_down)
    Surface(
        color = if (isCurrent) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        shadowElevation = elevation,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled && !isCurrent) { onSkipTo(entry.index) }
                .semantics {
                    if (isCurrent) stateDescription = nowPlaying
                    // The drag handle cannot be used with a screen reader; these can.
                    if (enabled) {
                        customActions = buildList {
                            if (position > 0) {
                                add(CustomAccessibilityAction(moveUp) { onMove(entry.index, entry.index - 1); true })
                            }
                            if (position < count - 1) {
                                add(CustomAccessibilityAction(moveDown) { onMove(entry.index, entry.index + 1); true })
                            }
                        }
                    }
                }
                .padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(entry.song.thumbnailUrl, displaySize = 48.dp, modifier = Modifier.size(48.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    entry.song.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(entry.song.artists, entry.song.durationText).filter { it.isNotBlank() }.joinToString(" • "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = { onRemove(entry.index) }, enabled = enabled) {
                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.remove_from_queue))
            }
            Box(
                Modifier
                    .size(48.dp)
                    .pointerInput(entry.key, reorder) {
                        detectDragGestures(
                            onDragStart = { reorder.start(entry.key) },
                            onDragEnd = { reorder.end() },
                            onDragCancel = { reorder.end() },
                            onDrag = { change, amount ->
                                change.consume()
                                reorder.drag(entry.key, amount.y)
                            },
                        )
                    },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_drag_handle),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Drag-to-reorder for the queue list. Rows are swapped in a local copy ([items]) as the dragged
 * row's centre crosses its neighbours; on release the player gets one `move(from, to)` and the
 * local copy is kept until the player's queue changes, so the list does not jump back.
 */
@Stable
private class QueueReorderState(
    private val listState: LazyListState,
    private val scope: CoroutineScope,
    private val edgePx: Float,
    private val maxStepPx: Float,
) {
    /** The latest composed queue, entries and move callback. */
    var entries: List<QueueEntry> = emptyList()
    var queue: List<Song> = emptyList()
    var onMove: (Int, Int) -> Unit = { _, _ -> }

    /** The local order while dragging and until the player reports the move; null otherwise. */
    var items by mutableStateOf<List<QueueEntry>?>(null)
        private set
    var draggedKey by mutableStateOf<String?>(null)
        private set

    private var originIndex = -1
    private var startOffset = 0
    private var dragDelta by mutableFloatStateOf(0f)
    private var lastSwapLayout: LazyListLayoutInfo? = null
    private var pendingBase: List<Song>? = null
    private var settleKey by mutableStateOf<String?>(null)
    private val settle = Animatable(0f)

    val isBusy: Boolean get() = items != null
    val isPending: Boolean get() = items != null && draggedKey == null

    fun isLifted(key: String): Boolean = key == draggedKey || key == settleKey

    fun start(key: String) {
        if (items != null) return
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        val index = entries.indexOfFirst { it.key == key }
        if (index < 0) return
        items = entries
        draggedKey = key
        originIndex = index
        startOffset = info.offset
        dragDelta = 0f
        lastSwapLayout = null
        settleKey = null
    }

    fun drag(key: String, dy: Float) {
        if (key != draggedKey) return
        dragDelta += dy
        swapIfNeeded()
    }

    /** Where the row is drawn relative to where the list lays it out. */
    fun translationOf(key: String): Float = when (key) {
        draggedKey -> listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key }
            ?.let { startOffset + dragDelta - it.offset } ?: 0f
        settleKey -> settle.value
        else -> 0f
    }

    fun end() {
        val list = items ?: return
        val key = draggedKey ?: return
        val residual = translationOf(key)
        draggedKey = null
        dragDelta = 0f
        settleKey = key
        scope.launch {
            settle.snapTo(residual)
            settle.animateTo(0f)
            if (settleKey == key) settleKey = null
        }
        val to = list.indexOfFirst { it.key == key }
        // Songs may have been appended meanwhile; send the move only if the dragged song is
        // still where it started, so the indices mean what they meant at the start.
        val valid = to != originIndex && to in entries.indices && entries.getOrNull(originIndex)?.key == key
        if (valid) {
            pendingBase = queue
            onMove(originIndex, to)
        } else {
            clearPending()
        }
    }

    fun onQueueChanged(newQueue: List<Song>) {
        if (draggedKey == null && pendingBase != null && newQueue !== pendingBase) clearPending()
    }

    fun clearPending() {
        if (draggedKey != null) return
        items = null
        pendingBase = null
    }

    private fun swapIfNeeded() {
        val list = items ?: return
        val key = draggedKey ?: return
        val layout = listState.layoutInfo
        // One swap per layout pass: until the last swap is laid out, positions are stale.
        if (layout === lastSwapLayout) return
        val info = layout.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        val spans = layout.visibleItemsInfo.mapNotNull { item ->
            (item.key as? String)?.let { ItemSpan(it, item.offset, item.size) }
        }
        val target = reorderTarget(key, startOffset + dragDelta, info.size, spans) ?: return
        val from = list.indexOfFirst { it.key == key }
        val to = list.indexOfFirst { it.key == target }
        if (from < 0 || to < 0) return
        // The list keeps its first visible item in place by key; without this, moving that
        // item would scroll the whole list along with it.
        val first = listState.firstVisibleItemIndex
        if (from == first || to == first) {
            listState.requestScrollToItem(first, listState.firstVisibleItemScrollOffset)
        }
        items = list.moved(from, to)
        lastSwapLayout = layout
    }

    /** Scrolls the list while the dragged row is held near its top or bottom edge. */
    suspend fun runAutoScroll() {
        snapshotFlow { draggedKey != null }.collectLatest { dragging ->
            if (!dragging) return@collectLatest
            while (true) {
                withFrameNanos { }
                val key = draggedKey ?: break
                val layout = listState.layoutInfo
                val info = layout.visibleItemsInfo.firstOrNull { it.key == key } ?: continue
                val top = startOffset + dragDelta
                val step = autoScrollStep(
                    draggedStart = top,
                    draggedEnd = top + info.size,
                    viewportStart = (layout.viewportStartOffset + layout.beforeContentPadding).toFloat(),
                    viewportEnd = (layout.viewportEndOffset - layout.afterContentPadding).toFloat(),
                    edge = edgePx,
                    maxStep = maxStepPx,
                )
                if (step != 0f && listState.scrollBy(step) != 0f) swapIfNeeded()
            }
        }
    }
}
