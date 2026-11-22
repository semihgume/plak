package app.plak.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.innertube.Song
import app.plak.library.FollowedArtist
import app.plak.library.SavedAlbum
import app.plak.library.SavedAlbumSummary
import app.plak.sorting.AlbumSort
import app.plak.sorting.AlbumSortKey
import app.plak.sorting.ArtistSort
import app.plak.sorting.ArtistSortKey

/*
 * The library's saved albums and followed artists: the two lists, and a saved album as stored
 * (it opens without a network). An artist is only a bookmark; it opens the artist's catalog page.
 */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CollectionScaffold(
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

// --- saved albums ---

/** The saved albums, already in [sort] order; [albums] is null while loading. */
@Composable
fun SavedAlbumsScreen(
    albums: List<SavedAlbumSummary>?,
    sort: AlbumSort,
    onSelectSort: (AlbumSortKey) -> Unit,
    onBack: () -> Unit,
    onOpen: (browseId: String) -> Unit,
) {
    CollectionScaffold(
        title = stringResource(R.string.saved_albums),
        onBack = onBack,
        actions = { if (!albums.isNullOrEmpty()) AlbumSortButton(sort, onSelectSort) },
    ) { padding ->
        when {
            albums == null -> Unit
            albums.isEmpty() -> EmptyMessage(stringResource(R.string.saved_albums_empty), Modifier.padding(padding))
            else -> {
                val listState = rememberLazyListState()
                ScrollToTopOnChange(listState, sort)
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = padding.plusBottom(8.dp)) {
                    items(albums, key = { it.browseId }) { album ->
                        CatalogRow(
                            thumbnailUrl = album.thumbnailUrl,
                            title = album.title,
                            details = listOfNotNull(
                                album.artists,
                                album.year,
                                pluralStringResource(R.plurals.song_count, album.songCount, album.songCount),
                            ),
                            onClick = { onOpen(album.browseId) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * One saved album as stored in the library: cover, title, artists (opening the artist page when
 * the album names one) and year, the download switch, "Play" and "Shuffle", then its songs.
 * [album] is null while loading. The top bar's menu shares the album, or removes it after asking.
 */
@Composable
fun SavedAlbumScreen(
    album: SavedAlbum?,
    favoriteIds: Set<String>,
    onBack: () -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onShuffle: (List<Song>) -> Unit,
    onOpenArtist: (browseId: String) -> Unit,
    /** Whether the whole album is kept for offline play. */
    downloadPinned: Boolean,
    onDownloadChange: (Boolean) -> Unit,
    onRemove: () -> Unit,
) {
    var confirmingRemove by rememberSaveable { mutableStateOf(false) }
    if (album != null && confirmingRemove) {
        RemoveAlbumDialog(
            title = album.details.title,
            onConfirm = {
                confirmingRemove = false
                onRemove()
            },
            onDismiss = { confirmingRemove = false },
        )
    }
    CollectionScaffold(
        title = "",
        onBack = onBack,
        actions = {
            if (album != null) {
                val context = LocalContext.current
                val details = album.details
                val share = ShareContent.album(details.title, details.artists, details.browseId, details.playlistId)
                SavedAlbumMenu(
                    onShare = share?.let { { shareLink(context, it) } },
                    onRemove = { confirmingRemove = true },
                )
            }
        },
    ) { padding ->
        if (album == null) return@CollectionScaffold
        val details = album.details
        val songs = album.songs
        LazyColumn(
            state = rememberLazyListState(),
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding.plusBottom(8.dp),
        ) {
            item(key = "header", contentType = "header") {
                val artistId = details.artistId
                PageHeader(
                    thumbnailUrl = details.thumbnailUrl,
                    title = details.title,
                    link = details.artists.takeIf { it.isNotBlank() },
                    onLink = artistId?.let { id -> { onOpenArtist(id) } },
                    lines = listOf(
                        listOfNotNull(details.year, pluralStringResource(R.plurals.song_count, songs.size, songs.size))
                            .filter { it.isNotBlank() }
                            .joinToString(" • "),
                    ),
                )
            }
            item(key = "download", contentType = "download") {
                val ids = remember(songs) { songs.map { it.videoId }.distinct() }
                DownloadToggleRow(
                    title = stringResource(R.string.download),
                    checked = downloadPinned,
                    videoIds = ids,
                    onCheckedChange = onDownloadChange,
                    confirmOffText = stringResource(R.string.remove_album_downloads_text, details.title),
                )
            }
            if (songs.isNotEmpty()) {
                item(key = "buttons", contentType = "buttons") {
                    PlayShuffleButtons(onPlay = { onPlay(songs, 0) }, onShuffle = { onShuffle(songs) })
                }
            }
            itemsIndexed(songs, key = { i, _ -> "song-$i" }, contentType = { _, _ -> "song" }) { index, song ->
                SongRow(
                    song = song,
                    liked = song.videoId in favoriteIds,
                    onClick = { onPlay(songs, index) },
                    showAlbum = false,
                    goToAlbum = false,
                )
            }
        }
    }
}

@Composable
private fun SavedAlbumMenu(onShare: (() -> Unit)?, onRemove: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.more_options))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (onShare != null) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.share)) },
                    onClick = {
                        expanded = false
                        onShare()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.remove_from_library)) },
                onClick = {
                    expanded = false
                    onRemove()
                },
            )
        }
    }
}

// --- followed artists ---

/** The followed artists, already in [sort] order; [artists] is null while loading. */
@Composable
fun FollowedArtistsScreen(
    artists: List<FollowedArtist>?,
    sort: ArtistSort,
    onSelectSort: (ArtistSortKey) -> Unit,
    onBack: () -> Unit,
    onOpen: (browseId: String) -> Unit,
    onUnfollow: (FollowedArtist) -> Unit,
) {
    CollectionScaffold(
        title = stringResource(R.string.followed_artists),
        onBack = onBack,
        actions = { if (!artists.isNullOrEmpty()) ArtistSortButton(sort, onSelectSort) },
    ) { padding ->
        when {
            artists == null -> Unit
            artists.isEmpty() -> EmptyMessage(stringResource(R.string.followed_artists_empty), Modifier.padding(padding))
            else -> {
                val listState = rememberLazyListState()
                ScrollToTopOnChange(listState, sort)
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = padding.plusBottom(8.dp)) {
                    items(artists, key = { it.browseId }) { artist ->
                        CatalogRow(
                            thumbnailUrl = artist.thumbnailUrl,
                            title = artist.name,
                            details = emptyList(),
                            onClick = { onOpen(artist.browseId) },
                            modifier = Modifier.animateItem(),
                            artworkShape = CircleShape,
                            trailing = { ArtistMenu(onUnfollow = { onUnfollow(artist) }) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistMenu(onUnfollow: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.more_options))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.unfollow)) },
                onClick = {
                    expanded = false
                    onUnfollow()
                },
            )
        }
    }
}
