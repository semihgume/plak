package app.plak.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.plak.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Handle-drag reordering for a [androidx.compose.foundation.lazy.LazyColumn] whose items are
 * [entries] (keyed by [keyOf]) built from some upstream list (the player's queue, a playlist).
 * Rows are swapped in a local copy ([items]) as the dragged row's centre crosses its neighbours;
 * on release the owner gets one `onMove(from, to)` (indices into [entries]) and the local copy is
 * kept until the upstream list changes, so the list does not jump back.
 */
@Stable
class ReorderState<T>(
    private val listState: LazyListState,
    private val scope: CoroutineScope,
    private val edgePx: Float,
    private val maxStepPx: Float,
    private val keyOf: (T) -> String,
) {
    /** The latest composed entries, the upstream list they came from, and the move callback. */
    var entries: List<T> = emptyList()
    var source: Any? = null
    var onMove: (Int, Int) -> Unit = { _, _ -> }

    /** The local order while dragging and until the upstream list reports the move; null otherwise. */
    var items by mutableStateOf<List<T>?>(null)
        private set
    var draggedKey by mutableStateOf<String?>(null)
        private set

    private var originIndex = -1
    private var startOffset = 0
    private var dragDelta by mutableFloatStateOf(0f)
    private var lastSwapLayout: LazyListLayoutInfo? = null
    private var pendingBase: Any? = null
    private var settleKey by mutableStateOf<String?>(null)
    private val settle = Animatable(0f)

    val isBusy: Boolean get() = items != null
    val isPending: Boolean get() = items != null && draggedKey == null

    fun isLifted(key: String): Boolean = key == draggedKey || key == settleKey

    fun start(key: String) {
        if (items != null) return
        val info = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return
        val index = entries.indexOfFirst { keyOf(it) == key }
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
        val to = list.indexOfFirst { keyOf(it) == key }
        // Items may have been added meanwhile; send the move only if the dragged item is still
        // where it started, so the indices mean what they meant at the start.
        val valid = to != originIndex && to in entries.indices && entries.getOrNull(originIndex)?.let(keyOf) == key
        if (valid) {
            pendingBase = source
            onMove(originIndex, to)
        } else {
            clearPending()
        }
    }

    fun onSourceChanged(newSource: Any?) {
        if (draggedKey == null && pendingBase != null && newSource !== pendingBase) clearPending()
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
        val from = list.indexOfFirst { keyOf(it) == key }
        val to = list.indexOfFirst { keyOf(it) == target }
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

/**
 * A [ReorderState] for [listState], kept up to date with [entries] (built from [source]) and
 * [onMove]. Item keys used in the LazyColumn must be `keyOf(entry)`. Keys must be strings.
 */
@Composable
fun <T> rememberReorderState(
    listState: LazyListState,
    entries: List<T>,
    source: Any?,
    keyOf: (T) -> String,
    onMove: (from: Int, to: Int) -> Unit,
): ReorderState<T> {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val reorder = remember(listState) {
        ReorderState(
            listState,
            scope,
            edgePx = with(density) { 72.dp.toPx() },
            maxStepPx = with(density) { 14.dp.toPx() },
            keyOf = keyOf,
        )
    }
    SideEffect {
        reorder.entries = entries
        reorder.source = source
        reorder.onMove = onMove
    }
    LaunchedEffect(reorder) { reorder.runAutoScroll() }
    LaunchedEffect(source) { reorder.onSourceChanged(source) }
    // Safety net: never hold a local order for long if the owner does not report the move.
    val pending = reorder.isPending
    LaunchedEffect(pending) {
        if (pending) {
            delay(1500)
            reorder.clearPending()
        }
    }
    return reorder
}

/**
 * The modifier for a reorderable row: lifts the dragged (or settling) row above the others,
 * draws it under the finger, and animates the others into place.
 */
fun Modifier.reorderableItem(itemScope: LazyItemScope, reorder: ReorderState<*>, key: String): Modifier {
    val lifted = reorder.isLifted(key)
    return this
        .zIndex(if (lifted) 1f else 0f)
        .graphicsLayer { translationY = reorder.translationOf(key) }
        .then(if (lifted) Modifier else with(itemScope) { Modifier.animateItem() })
}

/**
 * Keeps the dragged row composed even if the list would otherwise drop it, and returns its
 * shadow elevation (raised while dragged).
 */
@Composable
fun reorderRowElevation(reorder: ReorderState<*>, key: String): State<Dp> {
    val dragging = reorder.draggedKey == key
    val pinnable = LocalPinnableContainer.current
    DisposableEffect(dragging) {
        val handle = if (dragging) pinnable?.pin() else null
        onDispose { handle?.release() }
    }
    return animateDpAsState(if (dragging) 6.dp else 0.dp, label = "reorder row elevation")
}

/** The drag handle at the end of a reorderable row. Not usable with a screen reader; rows offer move actions. */
@Composable
fun DragHandle(reorder: ReorderState<*>, key: String) {
    Box(
        Modifier
            .size(48.dp)
            .pointerInput(key, reorder) {
                detectDragGestures(
                    onDragStart = { reorder.start(key) },
                    onDragEnd = { reorder.end() },
                    onDragCancel = { reorder.end() },
                    onDrag = { change, amount ->
                        change.consume()
                        reorder.drag(key, amount.y)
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
