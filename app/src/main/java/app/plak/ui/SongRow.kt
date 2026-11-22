package app.plak.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.innertube.Song

/**
 * What a song's overflow menu can do, provided once for the whole app through [LocalSongActions]
 * so that every list shows the same menu without threading four callbacks through each screen.
 */
@Immutable
class SongActions(
    val playNext: (Song) -> Unit,
    val addToQueue: (Song) -> Unit,
    /** Opens the "add to playlist" picker for the song. */
    val addToPlaylist: (Song) -> Unit,
    val setLiked: (Song, Boolean) -> Unit,
    /** Pins ("Download") or unpins ("Remove download") the song on its own. */
    val setDownloaded: (Song, Boolean) -> Unit,
    /** Opens the artist page of a browse id; null hides "Go to artist" everywhere. */
    val goToArtist: ((String) -> Unit)? = null,
    /** Opens the album page of a browse id; null hides "Go to album" everywhere. */
    val goToAlbum: ((String) -> Unit)? = null,
    /** Replaces the queue with the song and its radio; null hides "Start radio" everywhere. */
    val startRadio: ((Song) -> Unit)? = null,
    /** Shares the song's link; null hides "Share" everywhere. */
    val share: ((Song) -> Unit)? = null,
)

val LocalSongActions = staticCompositionLocalOf<SongActions> { error("No SongActions provided") }

/** An extra, row-specific menu entry such as "Remove from playlist". */
@Immutable
data class RowAction(val label: String, val onClick: () -> Unit)

/**
 * The one song row of the app: artwork, title, details and the overflow menu. [trailing] adds
 * controls after the menu (a drag handle). [onClick] null makes the row not clickable. A small
 * mark before the details shows the song's download state (see [DownloadBadge]).
 *
 * @param queueActions show "Play next" and "Add to queue" in the menu.
 * @param extraActions shown after the common entries.
 * @param removeAction shown last in the menu.
 * @param goToArtist offer "Go to artist" when the song has an artist id (false on that artist's own page).
 * @param goToAlbum offer "Go to album" when the song has an album id (false on that album's own page).
 * @param downloadDetails say the download's size or state in words next to its mark (Downloads screen).
 * @param downloadedBytes the size shown with [downloadDetails] once the song is downloaded.
 */
@Composable
fun SongRow(
    song: Song,
    liked: Boolean,
    onClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    isCurrent: Boolean = false,
    enabled: Boolean = true,
    elevation: Dp = 0.dp,
    artworkSize: Dp = 52.dp,
    showAlbum: Boolean = true,
    queueActions: Boolean = true,
    extraActions: List<RowAction> = emptyList(),
    removeAction: RowAction? = null,
    goToArtist: Boolean = true,
    goToAlbum: Boolean = true,
    downloadDetails: Boolean = false,
    downloadedBytes: Long? = null,
    accessibilityActions: List<CustomAccessibilityAction> = emptyList(),
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val nowPlaying = stringResource(R.string.now_playing)
    Surface(
        color = if (isCurrent) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        shadowElevation = elevation,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
                .semantics {
                    if (isCurrent) stateDescription = nowPlaying
                    if (accessibilityActions.isNotEmpty()) customActions = accessibilityActions
                }
                .padding(start = 16.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Artwork(song.thumbnailUrl, displaySize = artworkSize, modifier = Modifier.size(artworkSize))
            Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                Text(
                    song.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isCurrent) FontWeight.SemiBold else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // Reads only this song's download state, so progress ticks recompose the mark alone.
                    DownloadBadge(song.videoId, showText = downloadDetails, bytes = downloadedBytes)
                    Text(
                        listOfNotNull(song.artists, song.album.takeIf { showAlbum }, song.durationText)
                            .filter { it.isNotBlank() }
                            .joinToString(" • "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            SongMenu(song, liked, enabled, queueActions, removeAction, extraActions, goToArtist, goToAlbum)
            trailing()
        }
    }
}

/** The per-song overflow menu; its actions come from [LocalSongActions]. */
@Composable
fun SongMenu(
    song: Song,
    liked: Boolean,
    enabled: Boolean = true,
    queueActions: Boolean = true,
    removeAction: RowAction? = null,
    extraActions: List<RowAction> = emptyList(),
    goToArtist: Boolean = true,
    goToAlbum: Boolean = true,
) {
    val actions = LocalSongActions.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.more_options))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val close = { expanded = false }
            if (queueActions) {
                MenuEntry(stringResource(R.string.play_next), close) { actions.playNext(song) }
                MenuEntry(stringResource(R.string.add_to_queue), close) { actions.addToQueue(song) }
            }
            actions.startRadio?.let { startRadio ->
                MenuEntry(stringResource(R.string.start_radio), close) { startRadio(song) }
            }
            MenuEntry(stringResource(R.string.add_to_playlist), close) { actions.addToPlaylist(song) }
            MenuEntry(stringResource(if (liked) R.string.unlike else R.string.like), close) {
                actions.setLiked(song, !liked)
            }
            DownloadMenuEntry(song, liked, close, actions)
            val artistId = song.artistId
            val openArtist = actions.goToArtist
            if (goToArtist && artistId != null && openArtist != null) {
                MenuEntry(stringResource(R.string.go_to_artist), close) { openArtist(artistId) }
            }
            val albumId = song.albumId
            val openAlbum = actions.goToAlbum
            if (goToAlbum && albumId != null && openAlbum != null) {
                MenuEntry(stringResource(R.string.go_to_album), close) { openAlbum(albumId) }
            }
            actions.share?.let { share -> MenuEntry(stringResource(R.string.share), close) { share(song) } }
            extraActions.forEach { MenuEntry(it.label, close, it.onClick) }
            if (removeAction != null) {
                HorizontalDivider()
                MenuEntry(removeAction.label, close, removeAction.onClick)
            }
        }
    }
}

/**
 * "Download" or "Remove download" for the song's own pin. A song kept through a downloaded
 * playlist or album, or the liked songs has no pin to remove, so the entry says why it is kept instead
 * (disabled) rather than offering a removal that would do nothing.
 */
@Composable
private fun DownloadMenuEntry(song: Song, liked: Boolean, close: () -> Unit, actions: SongActions) {
    val action by rememberSongDownloadAction(song.videoId, liked)
    when (action) {
        SongDownloadAction.DOWNLOAD -> MenuEntry(stringResource(R.string.download), close) { actions.setDownloaded(song, true) }
        SongDownloadAction.REMOVE ->
            MenuEntry(stringResource(R.string.remove_download), close) { actions.setDownloaded(song, false) }
        SongDownloadAction.KEPT_WITH_LIKED ->
            DropdownMenuItem(text = { Text(stringResource(R.string.kept_with_liked)) }, onClick = {}, enabled = false)
        SongDownloadAction.KEPT_WITH_ALBUM ->
            DropdownMenuItem(text = { Text(stringResource(R.string.kept_with_album)) }, onClick = {}, enabled = false)
        SongDownloadAction.KEPT_WITH_PLAYLIST ->
            DropdownMenuItem(text = { Text(stringResource(R.string.kept_with_playlist)) }, onClick = {}, enabled = false)
    }
}

@Composable
private fun MenuEntry(label: String, close: () -> Unit, action: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = {
            close()
            action()
        },
    )
}
