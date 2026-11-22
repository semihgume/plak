package app.plak.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.innertube.Song

/**
 * The Explore tab: the service's recommendations as shelves, more of them loaded as the list
 * nears its end. "Refresh" loads a new set; the old one stays until it arrives.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    state: PageState<ExploreContent>,
    favoriteIds: Set<String>,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    /** Loads more shelves; also the "retry" of a failed attempt. */
    onLoadMore: () -> Unit,
    /** The end of the list is in view: load more unless the last attempt failed. */
    onNearEnd: () -> Unit,
    onOpen: (route: Any) -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val content = (state as? PageState.Loaded)?.page
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.tab_explore)) },
                    actions = {
                        IconButton(
                            onClick = { if (state is PageState.Failed) onRetry() else onRefresh() },
                            enabled = state !is PageState.Loading && content?.refreshing != true,
                        ) {
                            Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.refresh))
                        }
                        SettingsButton(onOpenSettings)
                    },
                )
                if (content?.refreshing == true) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
    ) { padding ->
        // The discovery entries stay at the top whether or not the home page loaded.
        when (state) {
            PageState.Loading -> Column(Modifier.padding(padding)) {
                DiscoveryEntryRow(onOpen)
                PageLoading(Modifier.weight(1f))
            }
            is PageState.Failed -> Column(Modifier.padding(padding)) {
                DiscoveryEntryRow(onOpen)
                PageError(state, onRetry, Modifier.weight(1f))
            }
            is PageState.Loaded -> ExploreShelves(state.page, padding, favoriteIds, onRefresh, onLoadMore, onNearEnd, onOpen, onPlay)
        }
    }
}

@Composable
private fun ExploreShelves(
    content: ExploreContent,
    padding: androidx.compose.foundation.layout.PaddingValues,
    favoriteIds: Set<String>,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onNearEnd: () -> Unit,
    onOpen: (route: Any) -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
) {
    if (content.shelves.isEmpty() && content.continuation == null) {
        Column(Modifier.padding(padding)) {
            DiscoveryEntryRow(onOpen)
            EmptyMessage(stringResource(R.string.explore_empty), Modifier.weight(1f))
        }
        return
    }
    val listState = rememberLazyListState()
    // A refresh brings a new set of shelves: start it at the top. The generation seen last is
    // saved, so coming back to the tab keeps the scroll position.
    var shownGeneration by rememberSaveable { mutableIntStateOf(content.generation) }
    LaunchedEffect(content.generation) {
        if (content.generation != shownGeneration) {
            shownGeneration = content.generation
            listState.scrollToItem(0)
        }
    }
    // Indexes of the expanded song shelves of this generation.
    var expanded by rememberSaveable(content.generation) { mutableStateOf(listOf<Int>()) }
    LoadMoreEffect(listState, itemCount = content.shelves.size, threshold = 3, onNearEnd = onNearEnd)
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = padding.plusBottom(8.dp),
    ) {
        item(key = "discovery", contentType = "discovery") { DiscoveryEntryRow(onOpen) }
        if (content.refreshFailed) {
            item(key = "refresh-failed", contentType = "refresh-failed") {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.refresh_failed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRefresh) { Text(stringResource(R.string.retry)) }
                }
            }
        }
        content.shelves.forEachIndexed { index, shelf ->
            shelfItems(
                shelf = shelf,
                keyPrefix = "g${content.generation}-shelf-$index",
                expanded = index in expanded,
                onToggleExpanded = { expanded = if (index in expanded) expanded - index else expanded + index },
                favoriteIds = favoriteIds,
                rowContext = SongRowContext(),
                onOpen = onOpen,
                onPlay = onPlay,
            )
        }
        if (content.continuation != null) {
            item(key = "more", contentType = "more") {
                LoadMoreFooter(loading = content.loadingMore, failed = content.moreFailed, onRetry = onLoadMore)
            }
        }
    }
}
