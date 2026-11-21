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
)

val LocalSongActions = staticCompositionLocalOf<SongActions> { error("No SongActions provided") }

/** An extra, row-specific menu entry such as "Remove from playlist". */
@Immutable
data class RowAction(val label: String, val onClick: () -> Unit)

/**
 * The one song row of the app: artwork, title, details and the overflow menu. [trailing] adds
 * controls after the menu (a drag handle). [onClick] null makes the row not clickable.
 *
 * @param queueActions show "Play next" and "Add to queue" in the menu.
 * @param removeAction shown last in the menu.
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
    removeAction: RowAction? = null,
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
            SongMenu(song, liked, enabled, queueActions, removeAction)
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
            MenuEntry(stringResource(R.string.add_to_playlist), close) { actions.addToPlaylist(song) }
            MenuEntry(stringResource(if (liked) R.string.unlike else R.string.like), close) {
                actions.setLiked(song, !liked)
            }
            if (removeAction != null) {
                HorizontalDivider()
                MenuEntry(removeAction.label, close, removeAction.onClick)
            }
        }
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
