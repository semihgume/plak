package app.plak.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistItem
import app.plak.innertube.CatalogItem
import app.plak.innertube.PlaylistItem
import app.plak.innertube.Song
import kotlinx.coroutines.flow.first

/**
 * The Search tab. With the field focused it shows the recent searches (empty field) or
 * suggestions (while typing); otherwise the result tabs of the last search. Messages, the mini
 * player and the bottom navigation bar belong to AppRoot, so each appears once whichever screen
 * is on top.
 */
@Composable
fun SearchScreen(
    query: String,
    results: SearchResults?,
    suggestions: SuggestionsUi?,
    history: List<String>,
    favoriteIds: Set<String>,
    onQueryChange: (String) -> Unit,
    onFieldFocused: () -> Unit,
    /** Run the text in the field. */
    onSearch: () -> Unit,
    /** Put a suggested or remembered query in the field and run it. */
    onSearchText: (String) -> Unit,
    onSelectTab: (SearchTab) -> Unit,
    onRetry: (SearchTab) -> Unit,
    onLoadMore: (SearchTab) -> Unit,
    /** A song plays; an album, artist or playlist opens. */
    onItemClick: (CatalogItem) -> Unit,
    onRemoveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            val focusManager = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            val focusRequester = remember { FocusRequester() }
            var focused by remember { mutableStateOf(false) }
            // The results and the mini player should not sit behind the keyboard.
            val leaveField = {
                keyboard?.hide()
                focusManager.clearFocus(force = true)
            }
            BackHandler(enabled = focused) { leaveField() }
            val submit = {
                if (query.isNotBlank()) {
                    leaveField()
                    onSearch()
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(focusRequester)
                        .onFocusChanged {
                            if (it.isFocused && !focused) onFieldFocused()
                            focused = it.isFocused
                        },
                    placeholder = { Text(stringResource(R.string.search_hint), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
                    trailingIcon = if (query.isEmpty()) null else {
                        {
                            IconButton(onClick = {
                                onQueryChange("")
                                focusRequester.requestFocus()
                            }) {
                                Icon(painterResource(R.drawable.ic_close), stringResource(R.string.search_clear_text))
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submit() }),
                )
                SettingsButton(onOpenSettings)
            }

            val openItem: (CatalogItem) -> Unit = { item ->
                leaveField()
                onItemClick(item)
            }
            when {
                focused && query.isBlank() -> if (history.isEmpty()) {
                    Message(stringResource(R.string.search_idle))
                } else {
                    HistoryList(
                        history = history,
                        onPick = { entry ->
                            leaveField()
                            onSearchText(entry)
                        },
                        onRemove = onRemoveHistory,
                        onClear = onClearHistory,
                    )
                }
                // After Enter on a hardware keyboard the field keeps the focus; the results still
                // show until the text is edited.
                focused && results?.query != query.trim() -> SuggestionList(
                    suggestions = suggestions,
                    favoriteIds = favoriteIds,
                    onPickQuery = { text ->
                        leaveField()
                        onSearchText(text)
                    },
                    onItemClick = openItem,
                )
                results != null -> ResultTabs(results, favoriteIds, onSelectTab, onRetry, onLoadMore, openItem)
                else -> Message(stringResource(R.string.search_idle))
            }
        }
    }
}

@Composable
private fun HistoryList(
    history: List<String>,
    onPick: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
) {
    var confirmingClear by rememberSaveable { mutableStateOf(false) }
    if (confirmingClear) {
        ConfirmDialog(
            title = stringResource(R.string.search_history_clear_title),
            text = stringResource(R.string.search_history_clear_text),
            confirmLabel = stringResource(R.string.clear),
            onConfirm = {
                confirmingClear = false
                onClear()
            },
            onDismiss = { confirmingClear = false },
        )
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
        item(key = "header", contentType = "header") {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.search_history_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f).semantics { heading() },
                )
                TextButton(onClick = { confirmingClear = true }) { Text(stringResource(R.string.clear)) }
            }
        }
        items(history, key = { it }, contentType = { "history" }) { entry ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onPick(entry) }
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painterResource(R.drawable.ic_history),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    entry,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                )
                IconButton(onClick = { onRemove(entry) }) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.search_history_remove, entry))
                }
            }
        }
    }
}

/** Completed queries first, then direct hits. Nothing at all when there are none (or they failed). */
@Composable
private fun SuggestionList(
    suggestions: SuggestionsUi?,
    favoriteIds: Set<String>,
    onPickQuery: (String) -> Unit,
    onItemClick: (CatalogItem) -> Unit,
) {
    if (suggestions == null) return
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
        items(suggestions.queries, key = { "q:$it" }, contentType = { "query" }) { text ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { onPickQuery(text) }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painterResource(R.drawable.ic_search),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 16.dp),
                )
            }
        }
        items(suggestions.items, key = ::catalogKey, contentType = ::contentTypeOf) { item ->
            CatalogItemRow(item, favoriteIds, onItemClick)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ResultTabs(
    results: SearchResults,
    favoriteIds: Set<String>,
    onSelectTab: (SearchTab) -> Unit,
    onRetry: (SearchTab) -> Unit,
    onLoadMore: (SearchTab) -> Unit,
    onItemClick: (CatalogItem) -> Unit,
) {
    // One scroll position per tab, kept while switching tabs, across rotation and when the
    // Search tab's back stack is saved; a new search (new id) starts every list at the top.
    val listStates = SearchTab.entries.map { tab ->
        key(tab) { rememberSaveable(results.id, saver = LazyListState.Saver) { LazyListState() } }
    }
    val selected = results.selectedTab
    Column(Modifier.fillMaxSize()) {
        PrimaryScrollableTabRow(selectedTabIndex = selected.ordinal, edgePadding = 8.dp) {
            SearchTab.entries.forEach { tab ->
                Tab(
                    selected = tab == selected,
                    onClick = { onSelectTab(tab) },
                    text = { Text(stringResource(tab.label()), maxLines = 1) },
                )
            }
        }
        TabContent(
            tab = selected,
            query = results.query,
            state = results.tab(selected),
            listState = listStates[selected.ordinal],
            favoriteIds = favoriteIds,
            onRetry = { onRetry(selected) },
            onLoadMore = { onLoadMore(selected) },
            onItemClick = onItemClick,
        )
    }
}

@Composable
private fun TabContent(
    tab: SearchTab,
    query: String,
    state: TabState,
    listState: LazyListState,
    favoriteIds: Set<String>,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onItemClick: (CatalogItem) -> Unit,
) {
    when (state) {
        TabState.NotLoaded, TabState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        is TabState.Failed -> Message(
            text = errorText(state.error),
            action = { Button(onClick = onRetry) { Text(stringResource(R.string.retry)) } },
        )
        is TabState.Loaded -> if (state.items.isEmpty() && state.more == MoreState.NONE) {
            Message(stringResource(tab.emptyText(), state.correctedQuery ?: query))
        } else {
            // Ask for the next page when the end comes near; every new state (a page arrived,
            // a page brought only repeats) checks again.
            LaunchedEffect(state, listState) {
                if (state.more != MoreState.AVAILABLE) return@LaunchedEffect
                snapshotFlow {
                    val info = listState.layoutInfo
                    val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
                    last >= info.totalItemsCount - LOAD_MORE_THRESHOLD
                }.first { it }
                onLoadMore()
            }
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
                state.correctedQuery?.let { corrected ->
                    item(key = "corrected", contentType = "corrected") {
                        Text(
                            stringResource(R.string.search_corrected, corrected),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                }
                items(state.items, key = ::catalogKey, contentType = ::contentTypeOf) { item ->
                    CatalogItemRow(item, favoriteIds, onItemClick)
                }
                when (state.more) {
                    MoreState.LOADING -> item(key = "more", contentType = "more") {
                        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    MoreState.FAILED -> item(key = "more", contentType = "more-failed") {
                        Column(
                            Modifier.fillMaxWidth().padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                stringResource(R.string.search_more_failed),
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center,
                            )
                            TextButton(onClick = onLoadMore) { Text(stringResource(R.string.retry)) }
                        }
                    }
                    MoreState.NONE, MoreState.AVAILABLE -> Unit
                }
            }
        }
    }
}

@Composable
private fun CatalogItemRow(item: CatalogItem, favoriteIds: Set<String>, onClick: (CatalogItem) -> Unit) {
    when (item) {
        is Song -> SongRow(song = item, liked = item.videoId in favoriteIds, onClick = { onClick(item) })
        is AlbumItem -> AlbumRow(item, onClick = { onClick(item) })
        is ArtistItem -> ArtistRow(item, onClick = { onClick(item) })
        is PlaylistItem -> PlaylistRow(item, onClick = { onClick(item) })
    }
}

@Composable
private fun errorText(error: SearchError): String =
    if (error.isNetwork) stringResource(R.string.search_error_network)
    else stringResource(R.string.search_error_generic, error.detail)

private fun contentTypeOf(item: CatalogItem): String = when (item) {
    is Song -> "song"
    is AlbumItem -> "album"
    is ArtistItem -> "artist"
    is PlaylistItem -> "playlist"
}

private fun SearchTab.label(): Int = when (this) {
    SearchTab.SONGS -> R.string.search_tab_songs
    SearchTab.ALBUMS -> R.string.search_tab_albums
    SearchTab.ARTISTS -> R.string.search_tab_artists
    SearchTab.PLAYLISTS -> R.string.search_tab_playlists
}

private fun SearchTab.emptyText(): Int = when (this) {
    SearchTab.SONGS -> R.string.search_empty
    SearchTab.ALBUMS -> R.string.search_empty_albums
    SearchTab.ARTISTS -> R.string.search_empty_artists
    SearchTab.PLAYLISTS -> R.string.search_empty_playlists
}

/** How many rows before the end the next page is requested. */
private const val LOAD_MORE_THRESHOLD = 5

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
