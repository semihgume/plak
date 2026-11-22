package app.plak.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistItem
import app.plak.innertube.PlaylistItem

/*
 * List rows for the catalog items that are not songs. They follow SongRow: artwork at the start,
 * a title line and a details line; the whole row opens the item.
 */

@Composable
fun AlbumRow(album: AlbumItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    CatalogRow(
        thumbnailUrl = album.thumbnailUrl,
        title = album.title,
        details = listOfNotNull(album.type, album.artists, album.year),
        onClick = onClick,
        modifier = modifier,
    )
}

/** An artist, with round artwork as artists are shown everywhere. */
@Composable
fun ArtistRow(artist: ArtistItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    CatalogRow(
        thumbnailUrl = artist.thumbnailUrl,
        title = artist.name,
        details = listOfNotNull(artist.subtitle),
        onClick = onClick,
        modifier = modifier,
        artworkShape = CircleShape,
    )
}

@Composable
fun PlaylistRow(playlist: PlaylistItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    CatalogRow(
        thumbnailUrl = playlist.thumbnailUrl,
        title = playlist.title,
        details = listOfNotNull(playlist.subtitle),
        onClick = onClick,
        modifier = modifier,
    )
}

/** The shared row; [trailing] adds controls at the end (a menu), which then takes the end padding. */
@Composable
internal fun CatalogRow(
    thumbnailUrl: String?,
    title: String,
    details: List<String>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    artworkShape: Shape = RoundedCornerShape(6.dp),
    artworkSize: Dp = 52.dp,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = if (trailing != null) 0.dp else 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(thumbnailUrl, displaySize = artworkSize, modifier = Modifier.size(artworkSize), shape = artworkShape)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val detailText = details.filter { it.isNotBlank() }.joinToString(" • ")
            if (detailText.isNotEmpty()) {
                Text(
                    detailText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        trailing?.invoke()
    }
}

@Preview(showBackground = true)
@Composable
private fun CatalogRowsPreview() {
    MaterialTheme {
        Column {
            AlbumRow(AlbumItem("MPREb_1", "Watch the Throne", "JAY-Z & Kanye West", "2011", "Album", null), onClick = {})
            ArtistRow(ArtistItem("UC1", "Kanye West", "65.2M monthly audience", null), onClick = {})
            PlaylistRow(PlaylistItem("PL1", "Hip-hop classics", "Plak • 120 songs", null), onClick = {})
        }
    }
}
