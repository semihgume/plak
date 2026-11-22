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
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plak.R
import app.plak.downloads.DownloadStatus
import app.plak.downloads.DownloadedSong
import app.plak.downloads.StorageUse
import app.plak.innertube.Song

/**
 * Every kept song, in the order chosen for the list ([list]; most recently added first unless
 * changed) and filtered by its search text, with its state and size. "Play" and "Shuffle" play
 * the fully downloaded ones among those shown; failed downloads can be retried; everything can be
 * removed at once. [waitingForSpace]: the downloads wait for free space, which the summary says.
 */
@Composable
fun DownloadsScreen(
    list: SortedSongList<DownloadedSong>,
    storage: StorageUse?,
    favoriteIds: Set<String>,
    downloadOnWifiOnly: Boolean,
    waitingForSpace: Boolean = false,
    onBack: () -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onShuffle: (List<Song>) -> Unit,
    onRetry: (String) -> Unit,
    onRetryFailed: () -> Unit,
    onRemoveAll: () -> Unit,
) {
    var confirmingRemoveAll by rememberSaveable { mutableStateOf(false) }
    if (confirmingRemoveAll) {
        ConfirmDialog(
            title = stringResource(R.string.remove_all_downloads_title),
            text = stringResource(R.string.remove_all_downloads_text),
            confirmLabel = stringResource(R.string.remove),
            onConfirm = {
                confirmingRemoveAll = false
                onRemoveAll()
            },
            onDismiss = { confirmingRemoveAll = false },
        )
    }

    val view by list.view.collectAsStateWithLifecycle()
    val sort by list.sort.collectAsStateWithLifecycle()
    val search = rememberListSearch(list)
    Scaffold(
        topBar = {
            ListTopBar(
                title = stringResource(R.string.downloads),
                onBack = onBack,
                search = search,
                controls = !view?.all.isNullOrEmpty(),
                sortButton = { SongSortButton(list.list, sort, list::select) },
                actions = {
                    if (!view?.all.isNullOrEmpty()) DownloadsMenu(onRemoveAll = { confirmingRemoveAll = true })
                },
            )
        },
    ) { padding ->
        val current = view
        when {
            current == null -> Unit
            current.all.isEmpty() -> EmptyMessage(stringResource(R.string.downloads_empty), Modifier.padding(padding))
            else -> {
                val songs = current.shown
                val playable = remember(songs) { playableDownloads(songs) }
                // The summary counts every kept song, whatever the search shows.
                val allIds = remember(current.all) { current.all.map { it.song.videoId } }
                // Keys must be unique even if the engine ever listed a song twice.
                val keys = remember(songs) { occurrenceKeys(songs.map { it.song.videoId }) }
                val retryLabel = stringResource(R.string.retry_download)
                val listState = rememberLazyListState()
                ScrollToTopOnChange(listState, current.sort to current.query)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = padding.plusBottom(8.dp),
                ) {
                    item(key = "summary", contentType = "summary") {
                        DownloadsSummary(allIds, storage, downloadOnWifiOnly, waitingForSpace, onRetryFailed)
                    }
                    item(key = "buttons", contentType = "buttons") {
                        PlayShuffleButtons(
                            onPlay = { onPlay(playable, 0) },
                            onShuffle = { onShuffle(playable) },
                            enabled = playable.isNotEmpty(),
                        )
                    }
                    if (current.noMatches) {
                        item(key = "no-matches", contentType = "empty") { NoMatchesMessage(current.query) }
                    }
                    itemsIndexed(songs, key = { i, _ -> keys[i] }, contentType = { _, _ -> "song" }) { index, item ->
                        val song = item.song
                        val failed = item.state.status == DownloadStatus.FAILED
                        SongRow(
                            song = song,
                            liked = song.videoId in favoriteIds,
                            onClick = {
                                // A song still on its way plays from the network, on its own.
                                val request = playShownDownload(songs, index)
                                onPlay(request.songs, request.index)
                            },
                            extraActions = if (failed) {
                                listOf(RowAction(retryLabel) { onRetry(song.videoId) })
                            } else {
                                emptyList()
                            },
                            downloadDetails = true,
                            downloadedBytes = item.bytes,
                        )
                    }
                }
            }
        }
    }
}

/**
 * "12 songs · 340 MB", then what is still happening (downloading, waiting, failed) with "Retry
 * failed". Reads the states itself so that progress ticks recompose this item only when a count
 * changes.
 */
@Composable
private fun DownloadsSummary(
    videoIds: List<String>,
    storage: StorageUse?,
    downloadOnWifiOnly: Boolean,
    waitingForSpace: Boolean,
    onRetryFailed: () -> Unit,
) {
    val progress by rememberDownloadProgress(videoIds)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        val count = pluralStringResource(R.plurals.song_count, progress.total, progress.total)
        Text(
            if (storage != null) stringResource(R.string.downloads_count_size, count, formatSize(storage.downloadBytes)) else count,
            style = MaterialTheme.typography.titleMedium,
        )
        val activity = buildList {
            if (progress.downloading > 0) {
                add(pluralStringResource(R.plurals.downloads_downloading, progress.downloading, progress.downloading))
            }
            if (progress.queued > 0) add(pluralStringResource(R.plurals.downloads_waiting, progress.queued, progress.queued))
        }
        if (activity.isNotEmpty()) {
            Text(
                activity.joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // A full phone holds every download back, whatever the network; say so first.
        if (progress.queued > 0 && waitingForSpace) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Icon(
                    painterResource(R.drawable.ic_error),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text(
                    stringResource(R.string.downloads_no_space_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        } else if (progress.queued > 0 && downloadOnWifiOnly) {
            // Waiting songs on mobile data are the likeliest surprise; say why they wait.
            Text(
                stringResource(R.string.downloads_wifi_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        if (progress.failed > 0) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                Icon(
                    painterResource(R.drawable.ic_error),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(end = 8.dp),
                )
                Text(
                    pluralStringResource(R.plurals.downloads_failed, progress.failed, progress.failed),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onRetryFailed) { Text(stringResource(R.string.retry_failed)) }
            }
        }
    }
}

@Composable
private fun DownloadsMenu(onRemoveAll: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.more_options))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.remove_all_downloads)) },
                onClick = {
                    expanded = false
                    onRemoveAll()
                },
            )
        }
    }
}
