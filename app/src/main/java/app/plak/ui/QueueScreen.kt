package app.plak.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.playback.PlayerUiState
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

/**
 * The play queue: tap a song to jump to it, remove it from its menu, or drag its handle to move
 * it. While a drag is in progress the list shows a local order; the player is told once, on
 * release, with a single move from the original to the final position.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QueueScreen(
    state: PlayerUiState,
    favoriteIds: Set<String>,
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
    val reorder = rememberReorderState(listState, entries, source = state.queue, keyOf = { it.key }, onMove = onMove)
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
        val removeLabel = stringResource(R.string.remove_from_queue)
        val moveUp = stringResource(R.string.move_up)
        val moveDown = stringResource(R.string.move_down)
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
                val isCurrent = entry.key == currentKey
                val enabled = !reorder.isBusy
                val elevation by reorderRowElevation(reorder, entry.key)
                SongRow(
                    song = entry.song,
                    liked = entry.song.videoId in favoriteIds,
                    onClick = if (isCurrent) null else ({ onSkipTo(entry.index) }),
                    modifier = Modifier.reorderableItem(this, reorder, entry.key),
                    isCurrent = isCurrent,
                    enabled = enabled,
                    elevation = elevation,
                    artworkSize = 48.dp,
                    showAlbum = false,
                    queueActions = false,
                    removeAction = RowAction(removeLabel) { onRemove(entry.index) },
                    // The drag handle cannot be used with a screen reader; these can.
                    accessibilityActions = if (!enabled) emptyList() else buildList {
                        if (position > 0) {
                            add(CustomAccessibilityAction(moveUp) { onMove(entry.index, entry.index - 1); true })
                        }
                        if (position < shownEntries.size - 1) {
                            add(CustomAccessibilityAction(moveDown) { onMove(entry.index, entry.index + 1); true })
                        }
                    },
                    trailing = { DragHandle(reorder, entry.key) },
                )
            }
        }
    }
}
