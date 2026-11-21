package app.plak.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.plak.R
import app.plak.innertube.Song

/**
 * A library list of songs (liked songs, recently played): "Play" and "Shuffle" on top, then the
 * songs in the order chosen for [list], filtered by its search text. Playing uses what is shown:
 * tapping a song plays the shown list from it.
 */
@Composable
fun SongListScreen(
    title: String,
    list: SortedSongList<Song>,
    favoriteIds: Set<String>,
    emptyText: String,
    onBack: () -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onShuffle: (List<Song>) -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    /** Shown above "Play" and "Shuffle" (the liked songs' download toggle). */
    header: @Composable () -> Unit = {},
) {
    val view by list.view.collectAsStateWithLifecycle()
    val sort by list.sort.collectAsStateWithLifecycle()
    val search = rememberListSearch(list)
    Scaffold(
        topBar = {
            ListTopBar(
                title = title,
                onBack = onBack,
                search = search,
                controls = !view?.all.isNullOrEmpty(),
                sortButton = { SongSortButton(list.list, sort, list::select) },
                actions = actions,
            )
        },
    ) { padding ->
        val current = view
        when {
            current == null -> Unit
            current.all.isEmpty() -> EmptyMessage(emptyText, Modifier.padding(padding))
            else -> {
                val songs = current.shown
                val keys = remember(songs) { occurrenceKeys(songs.map { it.videoId }) }
                val listState = rememberLazyListState()
                ScrollToTopOnChange(listState, current.sort to current.query)
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = padding.plusBottom(8.dp),
                ) {
                    item(key = "header", contentType = "header") {
                        Column {
                            header()
                            PlayShuffleButtons(
                                onPlay = { onPlay(songs, 0) },
                                onShuffle = { onShuffle(songs) },
                                enabled = songs.isNotEmpty(),
                            )
                        }
                    }
                    if (current.noMatches) {
                        item(key = "no-matches", contentType = "empty") { NoMatchesMessage(current.query) }
                    }
                    itemsIndexed(songs, key = { i, _ -> keys[i] }, contentType = { _, _ -> "song" }) { index, song ->
                        SongRow(
                            song = song,
                            liked = song.videoId in favoriteIds,
                            onClick = { onPlay(songs, index) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
    }
}

/**
 * "Play" and "Shuffle" side by side, at the top of a song list. While [shuffling] (the songs to
 * shuffle are still loading), "Shuffle" shows a spinner and cannot be pressed.
 */
@Composable
fun PlayShuffleButtons(
    onPlay: () -> Unit,
    onShuffle: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shuffling: Boolean = false,
) {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Button(onClick = onPlay, enabled = enabled, modifier = Modifier.weight(1f), contentPadding = ButtonDefaults.ButtonWithIconContentPadding) {
            Icon(painterResource(R.drawable.ic_play), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            Text(stringResource(R.string.play), Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
        OutlinedButton(
            onClick = onShuffle,
            enabled = enabled && !shuffling,
            modifier = Modifier.weight(1f),
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            if (shuffling) {
                CircularProgressIndicator(Modifier.size(ButtonDefaults.IconSize), strokeWidth = 2.dp)
            } else {
                Icon(painterResource(R.drawable.ic_shuffle), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
            }
            Text(stringResource(R.string.shuffle), Modifier.padding(start = ButtonDefaults.IconSpacing))
        }
    }
}

/** A centred hint for an empty list, saying what to do to fill it. */
@Composable
fun EmptyMessage(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
