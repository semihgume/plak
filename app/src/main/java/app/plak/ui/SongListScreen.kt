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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.innertube.Song

/**
 * A library list of songs (liked songs, recently played): "Play" and "Shuffle" on top, then the
 * songs; tapping one plays the list from it. [songs] is null while loading.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SongListScreen(
    title: String,
    songs: List<Song>?,
    favoriteIds: Set<String>,
    emptyText: String,
    onBack: () -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onShuffle: (List<Song>) -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    /** Shown above "Play" and "Shuffle" (the liked songs' download toggle). */
    header: @Composable () -> Unit = {},
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton(onBack) },
                actions = actions,
            )
        },
    ) { padding ->
        when {
            songs == null -> Unit
            songs.isEmpty() -> EmptyMessage(emptyText, Modifier.padding(padding))
            else -> {
                val keys = remember(songs) { occurrenceKeys(songs.map { it.videoId }) }
                LazyColumn(
                    state = rememberLazyListState(),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = padding.plusBottom(8.dp),
                ) {
                    item(key = "header", contentType = "header") {
                        Column {
                            header()
                            PlayShuffleButtons(onPlay = { onPlay(songs, 0) }, onShuffle = { onShuffle(songs) })
                        }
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

/** "Play" and "Shuffle" side by side, at the top of a song list. */
@Composable
fun PlayShuffleButtons(onPlay: () -> Unit, onShuffle: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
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
            enabled = enabled,
            modifier = Modifier.weight(1f),
            contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        ) {
            Icon(painterResource(R.drawable.ic_shuffle), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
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
