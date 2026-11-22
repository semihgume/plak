package app.plak.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.library.PlaylistSummary
import app.plak.sorting.PlaylistSort
import app.plak.sorting.PlaylistSortKey

/**
 * The Library tab: liked songs, recently played, downloads, saved albums, followed artists and their new releases, then the playlists with "New playlist" at
 * their head; the top bar's sort button orders the playlists. [likedCount] and [playlists] are
 * null while loading.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    likedCount: Int?,
    /** Already in [playlistSort] order. */
    playlists: List<PlaylistSummary>?,
    playlistSort: PlaylistSort,
    onSelectPlaylistSort: (PlaylistSortKey) -> Unit,
    onOpenLiked: () -> Unit,
    onOpenRecentlyPlayed: () -> Unit,
    /** Kept songs in any state; null while loading. */
    downloadCount: Int?,
    onOpenDownloads: () -> Unit,
    /** Saved albums; null while loading. */
    albumCount: Int?,
    onOpenAlbums: () -> Unit,
    /** Followed artists; null while loading. */
    artistCount: Int?,
    onOpenArtists: () -> Unit,
    /** The recent releases of the followed artists; its row shows only while some artist is followed. */
    onOpenReleases: () -> Unit,
    onOpenPlaylist: (Long) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenStats: () -> Unit,
) {
    var creating by rememberSaveable { mutableStateOf(false) }
    if (creating) {
        PlaylistNameDialog(
            title = stringResource(R.string.new_playlist),
            confirmLabel = stringResource(R.string.create),
            onConfirm = {
                creating = false
                onCreatePlaylist(it)
            },
            onDismiss = { creating = false },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.tab_library)) },
                actions = {
                    if (!playlists.isNullOrEmpty()) PlaylistSortButton(playlistSort, onSelectPlaylistSort)
                    SettingsButton(onOpenSettings)
                },
            )
        },
    ) { padding ->
        LazyColumn(
            state = rememberLazyListState(),
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding.plusBottom(8.dp),
        ) {
            item(key = "liked") {
                LibraryRow(
                    title = stringResource(R.string.liked_songs),
                    subtitle = likedCount?.let { pluralStringResource(R.plurals.song_count, it, it) },
                    onClick = onOpenLiked,
                ) { IconTile(R.drawable.ic_favorite, highlighted = true) }
            }
            item(key = "recent") {
                LibraryRow(
                    title = stringResource(R.string.recently_played),
                    subtitle = null,
                    onClick = onOpenRecentlyPlayed,
                ) { IconTile(R.drawable.ic_history) }
            }
            item(key = "downloads") {
                LibraryRow(
                    title = stringResource(R.string.downloads),
                    subtitle = downloadCount?.let { pluralStringResource(R.plurals.song_count, it, it) },
                    onClick = onOpenDownloads,
                ) { IconTile(R.drawable.ic_download) }
            }
            item(key = "albums") {
                LibraryRow(
                    title = stringResource(R.string.saved_albums),
                    subtitle = albumCount?.let { pluralStringResource(R.plurals.album_count, it, it) },
                    onClick = onOpenAlbums,
                ) { IconTile(R.drawable.ic_album) }
            }
            item(key = "artists") {
                LibraryRow(
                    title = stringResource(R.string.followed_artists),
                    subtitle = artistCount?.let { pluralStringResource(R.plurals.artist_count, it, it) },
                    onClick = onOpenArtists,
                ) { IconTile(R.drawable.ic_artist) }
            }
            if (artistCount != null && artistCount > 0) {
                item(key = "releases") {
                    LibraryRow(
                        title = stringResource(R.string.followed_releases),
                        subtitle = null,
                        onClick = onOpenReleases,
                    ) { IconTile(R.drawable.ic_new_releases) }
                }
            }
            item(key = "stats") {
                LibraryRow(
                    title = stringResource(R.string.stats),
                    subtitle = null,
                    onClick = onOpenStats,
                ) { IconTile(R.drawable.ic_stats) }
            }
            item(key = "playlists-header") {
                Column {
                    HorizontalDivider(Modifier.padding(top = 8.dp))
                    Text(
                        stringResource(R.string.playlists),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
                    )
                }
            }
            item(key = "new-playlist") {
                LibraryRow(
                    title = stringResource(R.string.new_playlist),
                    subtitle = null,
                    onClick = { creating = true },
                ) { IconTile(R.drawable.ic_add) }
            }
            if (playlists != null && playlists.isEmpty()) {
                item(key = "no-playlists") {
                    Text(
                        stringResource(R.string.playlists_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
            items(playlists.orEmpty(), key = { it.id }) { playlist ->
                LibraryRow(
                    title = playlist.name,
                    subtitle = pluralStringResource(R.plurals.song_count, playlist.songCount, playlist.songCount),
                    onClick = { onOpenPlaylist(playlist.id) },
                ) { PlaylistCover(playlist.thumbnailUrls, size = 56.dp) }
            }
        }
    }
}

@Composable
private fun LibraryRow(
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
    leading: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leading()
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** The gear that opens settings, on both tabs' top bars. */
@Composable
fun SettingsButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings))
    }
}

/** A square tile with an icon, the size of a playlist cover. */
@Composable
fun IconTile(@DrawableRes icon: Int, size: Dp = 56.dp, highlighted: Boolean = false) {
    Box(
        Modifier
            .size(size)
            .clip(RoundedCornerShape(6.dp))
            .background(
                if (highlighted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            tint = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** A playlist's cover: a 2x2 collage of its first four distinct thumbnails, one image, or a note. */
@Composable
fun PlaylistCover(thumbnailUrls: List<String>, size: Dp) {
    when (coverLayout(thumbnailUrls.size)) {
        CoverLayout.PLACEHOLDER -> IconTile(R.drawable.ic_music_note, size)
        CoverLayout.SINGLE -> Artwork(thumbnailUrls.first(), displaySize = size, modifier = Modifier.size(size))
        CoverLayout.GRID -> {
            val half = size / 2
            Column(Modifier.size(size).clip(RoundedCornerShape(6.dp))) {
                for (row in 0 until 2) {
                    Row {
                        for (column in 0 until 2) {
                            Artwork(
                                thumbnailUrls[row * 2 + column],
                                displaySize = half,
                                modifier = Modifier.size(half),
                                shape = RectangleShape,
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * A Scaffold's content padding as a list's content padding, with [extra] space after the last
 * item. [includeTop] false when the list applies the top inset as plain padding instead.
 */
@Composable
fun PaddingValues.plusBottom(extra: Dp, includeTop: Boolean = true): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = calculateStartPadding(direction),
        top = if (includeTop) calculateTopPadding() else 0.dp,
        end = calculateEndPadding(direction),
        bottom = calculateBottomPadding() + extra,
    )
}
