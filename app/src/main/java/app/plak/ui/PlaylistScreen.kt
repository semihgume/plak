package app.plak.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plak.R
import app.plak.innertube.Song
import app.plak.library.PlaylistEntry
import app.plak.library.PlaylistWithSongs

/**
 * One playlist: its cover, name and count, "Play" and "Shuffle", then the entries in the order
 * chosen for it, filtered by the search text. Entries are removed from their menu (in any order)
 * and moved by dragging their handle (only in the custom order, unfiltered); both address entries
 * by [PlaylistEntry.entryId] / position, since a song can be in a playlist more than once.
 */
@Composable
fun PlaylistScreen(
    playlist: PlaylistWithSongs?,
    favoriteIds: Set<String>,
    onBack: () -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onShuffle: (List<Song>) -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
    onRemoveEntry: (entryId: Long) -> Unit,
    onMove: (from: Int, to: Int) -> Unit,
    /** Whether the whole playlist is kept for offline play. */
    downloadPinned: Boolean,
    onDownloadChange: (Boolean) -> Unit,
    /** The entries in the chosen order, filtered by the search text: what the rows show. */
    list: SortedSongList<PlaylistEntry>,
) {
    var renaming by rememberSaveable { mutableStateOf(false) }
    var confirmingDelete by rememberSaveable { mutableStateOf(false) }
    if (playlist != null && renaming) {
        PlaylistNameDialog(
            title = stringResource(R.string.rename_playlist),
            confirmLabel = stringResource(R.string.rename),
            initialName = playlist.name,
            onConfirm = {
                renaming = false
                onRename(it)
            },
            onDismiss = { renaming = false },
        )
    }
    if (playlist != null && confirmingDelete) {
        ConfirmDialog(
            title = stringResource(R.string.delete_playlist_title),
            text = stringResource(R.string.delete_playlist_text, playlist.name),
            confirmLabel = stringResource(R.string.delete),
            onConfirm = {
                confirmingDelete = false
                onDelete()
            },
            onDismiss = { confirmingDelete = false },
        )
    }

    val view by list.view.collectAsStateWithLifecycle()
    val sort by list.sort.collectAsStateWithLifecycle()
    val search = rememberListSearch(list)
    Scaffold(
        topBar = {
            ListTopBar(
                title = null,
                onBack = onBack,
                search = search,
                controls = playlist != null && !view?.all.isNullOrEmpty(),
                sortButton = { SongSortButton(list.list, sort, list::select) },
                actions = {
                    if (playlist != null) {
                        PlaylistMenu(onRename = { renaming = true }, onDelete = { confirmingDelete = true })
                    }
                },
            )
        },
    ) { padding ->
        val current = view
        if (playlist == null || current == null) return@Scaffold
        val entries = playlist.entries
        val visible = current.shown
        val listState = rememberLazyListState()
        ScrollToTopOnChange(listState, current.sort to current.query)
        // Rows are dragged only in the playlist's own order with nothing filtered out; then
        // [visible] is the whole playlist and indices are positions.
        val canReorder = current.canReorder
        val reorder = rememberReorderState(listState, visible, source = visible, keyOf = ::entryKey, onMove = onMove)
        val shown = if (canReorder) reorder.items ?: visible else visible
        val removeLabel = stringResource(R.string.remove_from_playlist)
        val moveUp = stringResource(R.string.move_up)
        val moveDown = stringResource(R.string.move_down)
        LazyColumn(
            state = listState,
            // The top inset is padding (not content padding) so the auto-scroll edges are the
            // visible part of the list.
            modifier = Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()),
            contentPadding = padding.plusBottom(8.dp, includeTop = false),
        ) {
            item(key = "header", contentType = "header") {
                PlaylistHeader(playlist)
            }
            item(key = "download", contentType = "download") {
                val ids = remember(entries) { entries.map { it.song.videoId }.distinct() }
                DownloadToggleRow(
                    title = stringResource(R.string.download),
                    checked = downloadPinned,
                    videoIds = ids,
                    onCheckedChange = onDownloadChange,
                    confirmOffText = stringResource(R.string.remove_playlist_downloads_text, playlist.name),
                )
            }
            if (entries.isEmpty()) {
                item(key = "empty", contentType = "empty") {
                    Text(
                        stringResource(R.string.playlist_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
                    )
                }
            } else {
                item(key = "buttons", contentType = "buttons") {
                    PlayShuffleButtons(
                        onPlay = { playShown(visible, 0) { it.song }.let { onPlay(it.songs, it.index) } },
                        onShuffle = { onShuffle(visible.map { it.song }) },
                        enabled = visible.isNotEmpty(),
                    )
                }
                if (current.noMatches) {
                    item(key = "no-matches", contentType = "empty") { NoMatchesMessage(current.query) }
                }
            }
            itemsIndexed(shown, key = { _, entry -> entryKey(entry) }, contentType = { _, _ -> "song" }) { index, entry ->
                val key = entryKey(entry)
                val enabled = !(canReorder && reorder.isBusy)
                val elevation by reorderRowElevation(reorder, key)
                SongRow(
                    song = entry.song,
                    liked = entry.song.videoId in favoriteIds,
                    // Rows are disabled while a move is pending, so [shown] is [visible] here.
                    onClick = { playShown(shown, index) { it.song }.let { onPlay(it.songs, it.index) } },
                    modifier = if (canReorder) Modifier.reorderableItem(this, reorder, key) else Modifier.animateItem(),
                    enabled = enabled,
                    elevation = elevation,
                    removeAction = RowAction(removeLabel) { onRemoveEntry(entry.entryId) },
                    accessibilityActions = if (!enabled || !canReorder) emptyList() else buildList {
                        if (index > 0) {
                            add(CustomAccessibilityAction(moveUp) { onMove(entry.position, entry.position - 1); true })
                        }
                        if (index < shown.size - 1) {
                            add(CustomAccessibilityAction(moveDown) { onMove(entry.position, entry.position + 1); true })
                        }
                    },
                    trailing = { if (canReorder) DragHandle(reorder, key) },
                )
            }
        }
    }
}

private fun entryKey(entry: PlaylistEntry): String = "entry-${entry.entryId}"

@Composable
private fun PlaylistHeader(playlist: PlaylistWithSongs) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val thumbnails = remember(playlist.entries) {
            playlist.entries.mapNotNull { it.song.thumbnailUrl }.distinct().take(4)
        }
        PlaylistCover(thumbnails, size = 112.dp)
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(
                playlist.name,
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                pluralStringResource(R.plurals.song_count, playlist.entries.size, playlist.entries.size),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun PlaylistMenu(onRename: () -> Unit, onDelete: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.more_options))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.rename)) },
                onClick = {
                    expanded = false
                    onRename()
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.delete_playlist)) },
                onClick = {
                    expanded = false
                    onDelete()
                },
            )
        }
    }
}
