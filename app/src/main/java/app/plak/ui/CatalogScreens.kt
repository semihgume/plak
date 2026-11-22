package app.plak.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.innertube.AlbumItem
import app.plak.innertube.AlbumPage
import app.plak.innertube.ArtistPage
import app.plak.innertube.Song

/*
 * The catalog pages: an album, an artist, a service playlist and an artist's full album list.
 * Each shows a spinner while loading and the reason with "Retry" when loading failed. Songs
 * behave as in the user's own lists: a tap plays the page's songs from that one, and the song
 * menu is the usual one.
 */

private val CoverSize = 140.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CatalogScaffold(
    title: String,
    onBack: () -> Unit,
    actions: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { BackButton(onBack) },
                actions = { actions() },
            )
        },
        content = content,
    )
}

/** The loaded page of [state], or null while it is loading or after it failed. */
private val <T> PageState<T>.loadedPage: T? get() = (this as? PageState.Loaded)?.page

/**
 * The top bar's menu of a catalog page, holding "Share"; shown only once there is something to
 * share ([share] is null while the page loads, or when its id is not one a link can be built from).
 */
@Composable
private fun CatalogPageMenu(share: ShareContent?) {
    if (share == null) return
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.more_options))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.share)) },
                onClick = {
                    expanded = false
                    shareLink(context, share)
                },
            )
        }
    }
}

/** Loading, failed or loaded: the first two are handled here, [loaded] draws the page. */
@Composable
private fun <T> PageContent(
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

// --- album ---

@Composable
fun AlbumScreen(
    state: PageState<AlbumPage>,
    favoriteIds: Set<String>,
    /** Whether the album is saved in the library; null while that is not known yet. */
    saved: Boolean?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (route: Any) -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onShuffle: (List<Song>) -> Unit,
    /** Saves the album with its songs to the library (or saves it again). */
    onSave: (AlbumPage) -> Unit,
    onRemove: (AlbumPage) -> Unit,
) {
    val share = state.loadedPage?.let { ShareContent.album(it.title, it.artists, it.browseId, it.audioPlaylistId) }
    CatalogScaffold(title = "", onBack = onBack, actions = { CatalogPageMenu(share) }) { padding ->
        PageContent(state, padding, onRetry) { album ->
            LazyColumn(
                state = rememberLazyListState(),
                modifier = Modifier.fillMaxSize(),
                contentPadding = padding.plusBottom(8.dp),
            ) {
                item(key = "header", contentType = "header") {
                    val artistId = album.artistId
                    PageHeader(
                        thumbnailUrl = album.thumbnailUrl,
                        title = album.title,
                        link = album.artists.takeIf { it.isNotBlank() },
                        onLink = artistId?.let { id -> { onOpen(ArtistRoute(id)) } },
                        lines = listOf(
                            listOfNotNull(album.type, album.year).filter { it.isNotBlank() }.joinToString(" • "),
                            album.summary.orEmpty(),
                        ),
                    )
                }
                album.description?.takeIf { it.isNotBlank() }?.let { description ->
                    item(key = "description", contentType = "description") {
                        ExpandableText(description, Modifier.padding(horizontal = 16.dp))
                    }
                }
                // The album page has every song of the album (it is not paged), so that is what is saved.
                songsSection(
                    songs = album.songs,
                    onPlay = onPlay,
                    onShuffle = onShuffle,
                    saveControl = { modifier ->
                        AlbumLibraryToggle(
                            title = album.title,
                            saved = saved,
                            onSave = { onSave(album) },
                            onRemove = { onRemove(album) },
                            modifier = modifier,
                        )
                    },
                )
                itemsIndexed(album.songs, key = { i, _ -> "song-$i" }, contentType = { _, _ -> "song" }) { index, song ->
                    SongRow(
                        song = song,
                        liked = song.videoId in favoriteIds,
                        onClick = { onPlay(album.songs, index) },
                        showAlbum = false,
                        goToAlbum = song.albumId != album.browseId,
                    )
                }
            }
        }
    }
}

/** "Play", "Shuffle" and [saveControl] ("Save to library"), or a note when there is nothing to play. */
private fun LazyListScope.songsSection(
    songs: List<Song>,
    onPlay: (List<Song>, Int) -> Unit,
    onShuffle: (List<Song>) -> Unit,
    saveControl: @Composable (Modifier) -> Unit,
    /** Further pages exist, so "Save" has something to copy even while [songs] is empty. */
    hasMore: Boolean = false,
    /** "Shuffle" is loading the songs it needs; see [PlayShuffleButtons]. */
    shuffling: Boolean = false,
) {
    if (songs.isEmpty() && !hasMore) {
        item(key = "no-songs", contentType = "empty") {
            Text(
                stringResource(R.string.catalog_no_songs),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
            )
        }
        return
    }
    item(key = "buttons", contentType = "buttons") {
        Column {
            PlayShuffleButtons(
                onPlay = { onPlay(songs, 0) },
                onShuffle = { onShuffle(songs) },
                enabled = songs.isNotEmpty(),
                shuffling = shuffling,
            )
            saveControl(Modifier.padding(horizontal = 16.dp))
        }
    }
}

@Composable
private fun SaveToLibraryButton(saving: Boolean, onSave: () -> Unit, modifier: Modifier = Modifier) {
    OutlinedButton(
        onClick = onSave,
        enabled = !saving,
        modifier = modifier.fillMaxWidth(),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        if (saving) {
            CircularProgressIndicator(Modifier.size(ButtonDefaults.IconSize), strokeWidth = 2.dp)
        } else {
            Icon(
                painterResource(R.drawable.ic_playlist_add),
                contentDescription = null,
                modifier = Modifier.size(ButtonDefaults.IconSize),
            )
        }
        Text(
            stringResource(if (saving) R.string.saving_to_library else R.string.save_to_library),
            Modifier.padding(start = ButtonDefaults.IconSpacing),
        )
    }
}

/**
 * An album's place in the library: "Save to library" while it is not saved, "In your library"
 * once it is; pressing that asks before removing the album (and its download). Disabled while
 * [saved] is not known.
 */
@Composable
private fun AlbumLibraryToggle(
    title: String,
    saved: Boolean?,
    onSave: () -> Unit,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var confirmingRemove by rememberSaveable { mutableStateOf(false) }
    if (confirmingRemove) {
        RemoveAlbumDialog(
            title = title,
            onConfirm = {
                confirmingRemove = false
                onRemove()
            },
            onDismiss = { confirmingRemove = false },
        )
    }
    val inLibrary = saved == true
    val label = stringResource(if (inLibrary) R.string.album_in_library else R.string.save_to_library)
    OutlinedButton(
        onClick = { if (inLibrary) confirmingRemove = true else onSave() },
        enabled = saved != null,
        modifier = modifier.fillMaxWidth(),
        contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
    ) {
        Icon(
            painterResource(if (inLibrary) R.drawable.ic_check else R.drawable.ic_add),
            contentDescription = null,
            modifier = Modifier.size(ButtonDefaults.IconSize),
        )
        Text(label, Modifier.padding(start = ButtonDefaults.IconSpacing))
    }
}

/** Asks before a saved album is removed from the library; names what happens to its download. */
@Composable
fun RemoveAlbumDialog(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ConfirmDialog(
        title = stringResource(R.string.remove_album_title),
        text = stringResource(R.string.remove_album_text, title),
        confirmLabel = stringResource(R.string.remove),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}

/**
 * Cover, title and up to three short lines beside it. [link] is shown in the accent colour and
 * opens [onLink] when that is set (an album's artists).
 */
@Composable
internal fun PageHeader(
    thumbnailUrl: String?,
    title: String,
    link: String?,
    onLink: (() -> Unit)?,
    lines: List<String>,
    coverSize: Dp = CoverSize,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(thumbnailUrl, displaySize = coverSize, modifier = Modifier.size(coverSize))
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            if (title.isNotBlank()) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            if (link != null) {
                val linkModifier = if (onLink != null) {
                    Modifier.clickable(role = Role.Button, onClick = onLink).heightIn(min = 48.dp)
                } else {
                    Modifier.padding(top = 4.dp)
                }
                Box(linkModifier, contentAlignment = Alignment.CenterStart) {
                    Text(
                        link,
                        style = MaterialTheme.typography.titleMedium,
                        color = if (onLink != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            lines.filter { it.isNotBlank() }.forEach { line ->
                Text(
                    line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

// --- artist ---

@Composable
fun ArtistScreen(
    state: PageState<ArtistPage>,
    favoriteIds: Set<String>,
    /** Whether the artist is followed; null while that is not known yet. */
    followed: Boolean?,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (route: Any) -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onFollow: (ArtistPage) -> Unit,
    onUnfollow: (ArtistPage) -> Unit,
) {
    val share = state.loadedPage?.let { ShareContent.artist(it.name, it.browseId) }
    CatalogScaffold(title = "", onBack = onBack, actions = { CatalogPageMenu(share) }) { padding ->
        PageContent(state, padding, onRetry) { artist ->
            // Indexes of the expanded song shelves; a list so that it can be saved.
            var expanded by rememberSaveable { mutableStateOf(listOf<Int>()) }
            val rowContext = remember(artist.browseId) { SongRowContext(pageArtistId = artist.browseId) }
            LazyColumn(
                state = rememberLazyListState(),
                modifier = Modifier.fillMaxSize(),
                contentPadding = padding.plusBottom(8.dp),
            ) {
                item(key = "banner", contentType = "banner") {
                    if (artist.thumbnailUrl != null) ArtistBanner(artist.thumbnailUrl)
                }
                item(key = "name", contentType = "name") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
                        Text(
                            artist.name,
                            style = MaterialTheme.typography.headlineMedium,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                        artist.subtitle?.takeIf { it.isNotBlank() }?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        FollowButton(
                            followed = followed,
                            onClick = { if (followed == true) onUnfollow(artist) else onFollow(artist) },
                            modifier = Modifier.padding(top = 8.dp),
                        )
                    }
                }
                artist.description?.takeIf { it.isNotBlank() }?.let { description ->
                    item(key = "description", contentType = "description") {
                        ExpandableText(description, Modifier.padding(horizontal = 16.dp))
                    }
                }
                artist.shelves.forEachIndexed { index, shelf ->
                    shelfItems(
                        shelf = shelf,
                        keyPrefix = "shelf-$index",
                        expanded = index in expanded,
                        onToggleExpanded = { expanded = if (index in expanded) expanded - index else expanded + index },
                        favoriteIds = favoriteIds,
                        rowContext = rowContext,
                        onOpen = onOpen,
                        onPlay = onPlay,
                    )
                }
            }
        }
    }
}

/** "Follow" or "Following" (pressing it unfollows); disabled while [followed] is not known. */
@Composable
private fun FollowButton(followed: Boolean?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val following = followed == true
    val label = stringResource(if (following) R.string.following else R.string.follow)
    val content: @Composable RowScope.() -> Unit = {
        if (following) {
            Icon(painterResource(R.drawable.ic_check), contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        }
        Text(label, Modifier.padding(start = if (following) ButtonDefaults.IconSpacing else 0.dp))
    }
    if (following) {
        OutlinedButton(onClick = onClick, modifier = modifier, contentPadding = ButtonDefaults.ButtonWithIconContentPadding, content = content)
    } else {
        Button(onClick = onClick, enabled = followed != null, modifier = modifier, content = content)
    }
}

// --- service playlist ---

/**
 * A service playlist (also an artist's "show all" songs). Play, Shuffle and a tap on a song get
 * the content as loaded so far, with its continuation, so that the whole list can be queued.
 */
@Composable
fun CatalogPlaylistScreen(
    state: PageState<PlaylistContent>,
    favoriteIds: Set<String>,
    saving: Boolean,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    /** Loads the next page; also the "retry" of a failed one. */
    onLoadMore: () -> Unit,
    /** The end of the list is in view: load the next page unless the last attempt failed. */
    onNearEnd: () -> Unit,
    onPlay: (content: PlaylistContent, index: Int) -> Unit,
    onShuffle: (PlaylistContent) -> Unit,
    onSave: (PlaylistContent) -> Unit,
) {
    val share = state.loadedPage?.header?.let { ShareContent.playlist(it.title, it.playlistId) }
    CatalogScaffold(title = "", onBack = onBack, actions = { CatalogPageMenu(share) }) { padding ->
        PageContent(state, padding, onRetry) { content ->
            val header = content.header
            val songs = content.songs
            val listState = rememberLazyListState()
            LoadMoreEffect(listState, itemCount = songs.size, onNearEnd = onNearEnd)
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = padding.plusBottom(8.dp),
            ) {
                item(key = "header", contentType = "header") {
                    PageHeader(
                        thumbnailUrl = header.thumbnailUrl,
                        title = header.title,
                        link = header.owner?.takeIf { it.isNotBlank() },
                        onLink = null,
                        lines = listOf(header.summary.orEmpty()),
                    )
                }
                header.description?.takeIf { it.isNotBlank() }?.let { description ->
                    item(key = "description", contentType = "description") {
                        ExpandableText(description, Modifier.padding(horizontal = 16.dp))
                    }
                }
                if (content.unavailableCount > 0) {
                    item(key = "unavailable", contentType = "unavailable") {
                        Text(
                            pluralStringResource(
                                R.plurals.unavailable_songs,
                                content.unavailableCount,
                                content.unavailableCount,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                }
                songsSection(
                    songs = songs,
                    onPlay = { _, index -> onPlay(content, index) },
                    onShuffle = { onShuffle(content) },
                    saveControl = { modifier -> SaveToLibraryButton(saving, { onSave(content) }, modifier) },
                    hasMore = content.continuation != null,
                    shuffling = content.shuffling,
                )
                itemsIndexed(songs, key = { i, _ -> "song-$i" }, contentType = { _, _ -> "song" }) { index, song ->
                    SongRow(
                        song = song,
                        liked = song.videoId in favoriteIds,
                        onClick = { onPlay(content, index) },
                    )
                }
                if (content.continuation != null) {
                    item(key = "more", contentType = "more") {
                        LoadMoreFooter(loading = content.loadingMore, failed = content.moreFailed, onRetry = onLoadMore)
                    }
                }
            }
        }
    }
}

// --- an artist's albums ---

@Composable
fun ArtistAlbumsScreen(
    title: String,
    state: PageState<List<AlbumItem>>,
    onBack: () -> Unit,
    onRetry: () -> Unit,
    onOpen: (route: Any) -> Unit,
) {
    CatalogScaffold(title = title, onBack = onBack) { padding ->
        PageContent(state, padding, onRetry) { albums ->
            if (albums.isEmpty()) {
                EmptyMessage(stringResource(R.string.explore_empty), Modifier.padding(padding))
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = CardWidth),
                    state = rememberLazyGridState(),
                    modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
                    contentPadding = padding.plusBottom(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(albums, key = { i, _ -> i }) { _, album ->
                        CatalogCard(
                            album,
                            onClick = { onOpen(AlbumRoute(album.browseId)) },
                            modifier = Modifier.fillMaxWidth(),
                            artworkSize = CardWidth * 1.5f,
                        )
                    }
                }
            }
        }
    }
}
