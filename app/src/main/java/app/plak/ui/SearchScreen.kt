package app.plak.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.innertube.Song

/**
 * The Search tab. Messages (playback errors, "added to queue"), the mini player and the bottom
 * navigation bar belong to AppRoot, so each appears once whichever screen is on top.
 */
@Composable
fun SearchScreen(
    query: String,
    state: SearchUiState,
    favoriteIds: Set<String>,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onRetry: () -> Unit,
    onSongClick: (Song) -> Unit,
    onOpenSettings: () -> Unit,
) {
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val focusManager = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.search_hint)) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        // The results and the mini-player should not sit behind the keyboard.
                        keyboard?.hide()
                        focusManager.clearFocus(force = true)
                        onSearch()
                    }),
                )
                SettingsButton(onOpenSettings)
            }
            when (state) {
                SearchUiState.Idle -> Message(stringResource(R.string.search_idle))
                SearchUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                is SearchUiState.Error -> Message(
                    text = if (state.isNetwork) stringResource(R.string.search_error_network)
                    else stringResource(R.string.search_error_generic, state.detail),
                    action = { Button(onClick = onRetry) { Text(stringResource(R.string.retry)) } },
                )
                is SearchUiState.Empty -> Message(stringResource(R.string.search_empty, state.query))
                is SearchUiState.Results -> {
                    // A result list can in principle repeat a video id, and keys must be unique.
                    val keys = remember(state.songs) { occurrenceKeys(state.songs.map { it.videoId }) }
                    // A new search passes through Loading, so its list starts at the top; the
                    // saved scroll position survives tab switches and rotation.
                    LazyColumn(
                        state = rememberLazyListState(),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 8.dp),
                    ) {
                        itemsIndexed(state.songs, key = { i, _ -> keys[i] }, contentType = { _, _ -> "song" }) { _, song ->
                            SongRow(
                                song = song,
                                liked = song.videoId in favoriteIds,
                                onClick = { onSongClick(song) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(text: String, action: (@Composable () -> Unit)? = null) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            action()
        }
    }
}
