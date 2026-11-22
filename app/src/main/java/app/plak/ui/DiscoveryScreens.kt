package app.plak.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.innertube.CatalogItem
import app.plak.innertube.MoodCategory
import app.plak.innertube.MoodsPage
import app.plak.innertube.ShelvesPage
import app.plak.innertube.Song

/*
 * The discovery pages: the entries at the top of the Explore tab, the moods & genres index, a
 * page of shelves (a mood or genre category, the charts, the new releases) and a full grid of
 * cards. Loading, failure with "Retry" and empty pages behave as on the other catalog pages.
 */

/** The discovery pages the Explore tab leads to, in display order. */
val DiscoveryEntries: List<Pair<Int, Any>> = listOf(
    R.string.discovery_moods to MoodsRoute,
    R.string.discovery_charts to ChartsRoute,
    R.string.discovery_new_releases to NewReleasesRoute,
)

/** A row of buttons to the discovery pages; scrolls sideways when the labels do not fit. */
@Composable
fun DiscoveryEntryRow(onOpen: (route: Any) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DiscoveryEntries.forEach { (label, route) ->
            FilledTonalButton(onClick = { onOpen(route) }) { Text(stringResource(label)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiscoveryScaffold(title: String, onBack: () -> Unit, content: @Composable (PaddingValues) -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton(onBack) },
            )
        },
        content = content,
    )
}

@Composable
private fun <T> DiscoveryContent(
    state: PageState<T>,
    padding: PaddingValues,
    onRetry: () -> Unit,
    loaded: @Composable (T) -> Unit,
) {
    when (state) {
        PageState.Loading -> PageLoading(Modifier.padding(padding))
        is PageState.Failed -> PageError(state, onRetry, Modifier.padding(padding))
        is PageState.Loaded -> loaded(state.page)
    }
}

// --- moods & genres index ---

@Composable
fun MoodsScreen(
    state: PageState<MoodsPage>,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (route: Any) -> Unit,
) {
    val title = (state as? PageState.Loaded)?.page?.title?.takeIf { it.isNotBlank() }
        ?: stringResource(R.string.discovery_moods)
    DiscoveryScaffold(title, onBack) { padding ->
        DiscoveryContent(state, padding, onRetry) { page ->
            if (page.sections.isEmpty()) {
                EmptyMessage(stringResource(R.string.explore_empty), Modifier.padding(padding))
                return@DiscoveryContent
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                state = rememberLazyGridState(),
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                contentPadding = padding.plusBottom(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                page.sections.forEachIndexed { index, section ->
                    if (section.title.isNotBlank()) {
                        item(key = "section-$index", span = { GridItemSpan(maxLineSpan) }, contentType = "section") {
                            Text(
                                section.title,
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.padding(top = 16.dp, bottom = 4.dp).semantics { heading() },
                            )
                        }
                    }
                    items(section.categories, key = { "$index-${it.params}" }, contentType = { "category" }) { category ->
                        MoodButton(category, onClick = { onOpen(MoodCategoryRoute(category.params, category.title)) })
                    }
                }
            }
        }
    }
}

/** A category button: its label beside a stripe in the colour the service gives it. */
@Composable
private fun MoodButton(category: MoodCategory, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth().height(56.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .width(8.dp)
                    .fillMaxHeight()
                    .background(category.stripeColor?.let { Color(it) } ?: MaterialTheme.colorScheme.primary),
            )
            Text(
                category.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
    }
}

// --- a page of shelves ---

/**
 * A mood or genre category, the charts or the new releases. [openedWith] titles the page until
 * its own title arrives.
 */
@Composable
fun ShelvesPageScreen(
    openedWith: String,
    state: PageState<ShelvesPage>,
    favoriteIds: Set<String>,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (route: Any) -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
) {
    DiscoveryScaffold(discoveryTitle(openedWith, state), onBack) { padding ->
        DiscoveryContent(state, padding, onRetry) { page ->
            if (page.shelves.isEmpty()) {
                EmptyMessage(stringResource(R.string.explore_empty), Modifier.padding(padding))
                return@DiscoveryContent
            }
            // Indexes of the expanded song shelves; a list so that it can be saved.
            var expanded by rememberSaveable { mutableStateOf(listOf<Int>()) }
            LazyColumn(
                state = rememberLazyListState(),
                modifier = Modifier.fillMaxSize(),
                contentPadding = padding.plusBottom(8.dp),
            ) {
                page.shelves.forEachIndexed { index, shelf ->
                    shelfItems(
                        shelf = shelf,
                        keyPrefix = "shelf-$index",
                        expanded = index in expanded,
                        onToggleExpanded = { expanded = if (index in expanded) expanded - index else expanded + index },
                        favoriteIds = favoriteIds,
                        rowContext = SongRowContext(),
                        onOpen = onOpen,
                        onPlay = onPlay,
                    )
                }
            }
        }
    }
}

// --- a full grid of cards ---

/** Every card behind a shelf's "Show all" (all new albums, all new music videos); [title] is the shelf's. */
@Composable
fun CardGridScreen(
    title: String,
    state: PageState<List<CatalogItem>>,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (route: Any) -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
) {
    DiscoveryScaffold(title, onBack) { padding ->
        DiscoveryContent(state, padding, onRetry) { items ->
            if (items.isEmpty()) {
                EmptyMessage(stringResource(R.string.explore_empty), Modifier.padding(padding))
                return@DiscoveryContent
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = CardWidth),
                state = rememberLazyGridState(),
                modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                contentPadding = padding.plusBottom(8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(items, key = { i, _ -> i }) { index, item ->
                    CatalogCard(
                        item,
                        onClick = {
                            when (val tap = cardTap(items, index)) {
                                is CardTap.Open -> onOpen(tap.route)
                                is CardTap.Play -> onPlay(tap.songs, tap.index)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        artworkSize = CardWidth * 1.5f,
                    )
                }
            }
        }
    }
}
