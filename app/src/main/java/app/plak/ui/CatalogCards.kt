package app.plak.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import app.plak.R
import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistItem
import app.plak.innertube.CatalogItem
import app.plak.innertube.PlaylistItem
import app.plak.innertube.Shelf
import app.plak.innertube.ShelfMore
import app.plak.innertube.Song
import app.plak.innertube.thumbnailUrl
import coil3.compose.AsyncImage
import kotlin.math.roundToInt

/*
 * Building blocks of the catalog pages and the Explore tab: the cards of a horizontal shelf
 * (albums and playlists square, artists round), the shelves themselves, and the loading, error
 * and "load more" states those pages share.
 */

// --- where things lead ---

/** The page a catalog item opens; null for a song, which is played instead. */
fun CatalogItem.route(): Any? = when (this) {
    is AlbumItem -> AlbumRoute(browseId)
    is ArtistItem -> ArtistRoute(browseId)
    is PlaylistItem -> CatalogPlaylistRoute(playlistId)
    is Song -> null
}

/** The page behind a shelf's "Show all"; [shelfTitle] titles the grid or category page. */
fun ShelfMore.route(shelfTitle: String): Any = when (this) {
    is ShelfMore.Playlist -> CatalogPlaylistRoute(playlistId, params)
    is ShelfMore.Albums -> ArtistAlbumsRoute(browseId, params, shelfTitle)
    is ShelfMore.Category -> MoodCategoryRoute(params, shelfTitle)
    is ShelfMore.Grid -> CardGridRoute(browseId, params, shelfTitle)
}

// --- shelf layout ---

enum class ShelfLayout {
    /** Song rows: a short list that can be expanded. */
    SONG_LIST,

    /** A horizontal row of cards. */
    CARDS,
}

/** A shelf whose items are all songs is a list of song rows; any other shelf is a row of cards. */
fun shelfLayout(shelf: Shelf): ShelfLayout =
    if (shelf.items.all { it is Song }) ShelfLayout.SONG_LIST else ShelfLayout.CARDS

/** Song rows a song shelf shows before it is expanded. */
const val SHORT_SONG_SHELF = 4

/** The songs a song shelf shows: the first [SHORT_SONG_SHELF], or all of them when [expanded]. */
fun visibleShelfSongs(shelf: Shelf, expanded: Boolean): List<Song> {
    val songs = shelf.items.filterIsInstance<Song>()
    return if (expanded) songs else songs.take(SHORT_SONG_SHELF)
}

/** What a song row on a shelf of one page leaves out of its menu ("Go to" the page itself). */
data class SongRowContext(val pageArtistId: String? = null, val pageAlbumId: String? = null)

/**
 * The items of one shelf. A song shelf gives a header, its rows and a "Show more" toggle; a card
 * shelf gives one item, its header above a horizontal row of cards. [keyPrefix] must be unique
 * on the page.
 */
fun LazyListScope.shelfItems(
    shelf: Shelf,
    keyPrefix: String,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    favoriteIds: Set<String>,
    rowContext: SongRowContext,
    onOpen: (Any) -> Unit,
    onPlay: (List<Song>, Int) -> Unit,
) {
    when (shelfLayout(shelf)) {
        ShelfLayout.SONG_LIST -> {
            val all = shelf.items.filterIsInstance<Song>()
            val shown = visibleShelfSongs(shelf, expanded)
            item(key = "$keyPrefix-header", contentType = "shelf-header") {
                ShelfHeader(shelf.title, onShowAll = shelf.more?.let { more -> { onOpen(more.route(shelf.title)) } })
            }
            itemsIndexed(
                shown,
                key = { i, _ -> "$keyPrefix-song-$i" },
                contentType = { _, _ -> "song" },
            ) { index, song ->
                SongRow(
                    song = song,
                    liked = song.videoId in favoriteIds,
                    onClick = { onPlay(all, index) },
                    goToArtist = rowContext.pageArtistId == null || song.artistId != rowContext.pageArtistId,
                    goToAlbum = rowContext.pageAlbumId == null || song.albumId != rowContext.pageAlbumId,
                )
            }
            if (all.size > SHORT_SONG_SHELF) {
                item(key = "$keyPrefix-toggle", contentType = "shelf-toggle") {
                    TextButton(onClick = onToggleExpanded, modifier = Modifier.padding(horizontal = 8.dp)) {
                        Text(stringResource(if (expanded) R.string.show_less else R.string.show_more))
                    }
                }
            }
        }
        ShelfLayout.CARDS -> item(key = "$keyPrefix-cards", contentType = "shelf-cards") {
            Column {
                ShelfHeader(shelf.title, onShowAll = shelf.more?.let { more -> { onOpen(more.route(shelf.title)) } })
                val songs = remember(shelf) { shelf.items.filterIsInstance<Song>() }
                LazyRow(
                    // Saved with the page, so a shelf keeps its position when the user comes back.
                    state = rememberLazyListState(),
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(shelf.items, key = { i, _ -> i }) { _, item ->
                        CatalogCard(item, modifier = Modifier.width(CardWidth), onClick = {
                            val route = item.route()
                            if (route != null) {
                                onOpen(route)
                            } else if (item is Song) {
                                onPlay(songs, songs.indexOf(item).coerceAtLeast(0))
                            }
                        })
                    }
                }
            }
        }
    }
}

@Composable
fun ShelfHeader(title: String, onShowAll: (() -> Unit)?) {
    // An untitled grid (the mix at the top of the new releases) gets a gap, not an empty heading.
    if (title.isBlank() && onShowAll == null) {
        Spacer(Modifier.height(16.dp))
        return
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 16.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (onShowAll != null) {
            TextButton(onClick = onShowAll) { Text(stringResource(R.string.show_all)) }
        }
    }
}

// --- cards ---

val CardWidth = 144.dp

/**
 * One card: artwork and up to two lines of text under it. [modifier] sets its width (a shelf's
 * fixed [CardWidth], or a grid cell's); [artworkSize] is the size the artwork is requested at.
 */
@Composable
fun CatalogCard(
    item: CatalogItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    artworkSize: Dp = CardWidth,
) {
    when (item) {
        is AlbumItem -> SquareCard(
            item.thumbnailUrl, item.title,
            listOfNotNull(item.type, item.year, item.artists).filter { it.isNotBlank() }.joinToString(" • "),
            onClick, modifier, artworkSize,
        )
        is PlaylistItem -> SquareCard(item.thumbnailUrl, item.title, item.subtitle, onClick, modifier, artworkSize)
        is Song -> SquareCard(item.thumbnailUrl, item.title, item.artists, onClick, modifier, artworkSize)
        is ArtistItem -> ArtistCard(item, onClick, modifier, artworkSize)
    }
}

@Composable
private fun SquareCard(
    thumbnailUrl: String?,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    modifier: Modifier,
    artworkSize: Dp,
) {
    Column(modifier.clickable(role = Role.Button, onClick = onClick).padding(bottom = 8.dp)) {
        Artwork(thumbnailUrl, displaySize = artworkSize, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
        CardText(title, subtitle, TextAlign.Start)
    }
}

@Composable
private fun ArtistCard(item: ArtistItem, onClick: () -> Unit, modifier: Modifier, artworkSize: Dp) {
    Column(
        modifier.clickable(role = Role.Button, onClick = onClick).padding(bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Artwork(
            item.thumbnailUrl,
            displaySize = artworkSize,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
            shape = CircleShape,
        )
        CardText(item.name, item.subtitle, TextAlign.Center)
    }
}

@Composable
private fun CardText(title: String, subtitle: String?, align: TextAlign) {
    Text(
        title,
        style = MaterialTheme.typography.bodyMedium,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        textAlign = align,
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
    )
    if (!subtitle.isNullOrBlank()) {
        Text(
            subtitle,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = align,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

// --- the artist banner ---

/** Width to height of an artist page's banner. */
const val BANNER_ASPECT = 2.4f

/**
 * [url] resized for a banner [widthPx] wide: [thumbnailUrl] asks for a square, so the height
 * option is set back to the banner's proportion. URLs it does not rewrite come back unchanged.
 */
fun bannerUrl(url: String?, widthPx: Int): String? {
    val resized = thumbnailUrl(url, widthPx) ?: return null
    if (resized == url) return url
    val eq = resized.lastIndexOf('=')
    val options = resized.substring(eq + 1).split('-')
    val width = options.firstOrNull { it.matches(WIDTH_OPTION) }?.drop(1)?.toIntOrNull() ?: return resized
    val height = (width / BANNER_ASPECT).roundToInt().coerceAtLeast(1)
    return resized.substring(0, eq + 1) +
        options.joinToString("-") { if (it.matches(HEIGHT_OPTION)) "h$height" else it }
}

private val WIDTH_OPTION = Regex("""^w\d+$""")
private val HEIGHT_OPTION = Regex("""^h\d+$""")

/**
 * An artist's wide banner across the full width; in landscape it is cropped to at most
 * [MaxBannerHeight] so the page's content stays in view.
 */
@Composable
fun ArtistBanner(url: String?, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val height = min(maxWidth / BANNER_ASPECT, MaxBannerHeight)
        val px = with(LocalDensity.current) { maxWidth.roundToPx() }
        val model = remember(url, px) { bannerUrl(url, ArtworkSizes.bucketFor(px)) }
        AsyncImage(
            model = model,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .height(height)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
    }
}

private val MaxBannerHeight = 240.dp

// --- states shared by the pages ---

/** A spinner in the middle of the page. */
@Composable
fun PageLoading(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
}

/** Why a page could not be loaded, with "Retry". */
@Composable
fun PageError(failed: PageState.Failed, onRetry: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            if (failed.isNetwork) stringResource(R.string.page_error_network)
            else stringResource(R.string.page_error_generic, failed.detail),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRetry) { Text(stringResource(R.string.retry)) }
    }
}

/** The end of a list that loads more: a spinner while loading, "Retry" after a failure. */
@Composable
fun LoadMoreFooter(loading: Boolean, failed: Boolean, onRetry: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
        when {
            loading -> CircularProgressIndicator(Modifier.size(32.dp))
            failed -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.load_more_failed),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f, fill = false),
                )
                TextButton(onClick = onRetry) { Text(stringResource(R.string.retry)) }
            }
        }
    }
}

/**
 * Calls [onNearEnd] whenever the last [threshold] items are in view, again after the list grew;
 * the caller ignores calls while it is already loading.
 */
@Composable
fun LoadMoreEffect(listState: LazyListState, itemCount: Int, threshold: Int = 10, onNearEnd: () -> Unit) {
    val nearEnd by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && last >= info.totalItemsCount - threshold
        }
    }
    LaunchedEffect(nearEnd, itemCount) { if (nearEnd) onNearEnd() }
}

/** Text shortened to [collapsedLines] that opens up on a tap ("Show more" / "Show less"). */
@Composable
fun ExpandableText(text: String, modifier: Modifier = Modifier, collapsedLines: Int = 3) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var overflows by remember(text) { mutableStateOf(false) }
    Column(modifier) {
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = if (expanded) Int.MAX_VALUE else collapsedLines,
            overflow = TextOverflow.Ellipsis,
            onTextLayout = { if (!expanded) overflows = it.hasVisualOverflow },
        )
        if (overflows || expanded) {
            TextButton(onClick = { expanded = !expanded }) {
                Text(stringResource(if (expanded) R.string.show_less else R.string.show_more))
            }
        }
    }
}
