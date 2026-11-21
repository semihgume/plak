package app.plak.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.plak.innertube.thumbnailUrl
import coil3.compose.AsyncImage

/**
 * The few image sizes the UI asks for. Rounding every request up to one of them keeps the
 * number of distinct URLs (and so Coil cache entries) per song small: a song shown in the
 * search list, the queue and the mini player is downloaded once.
 */
object ArtworkSizes {
    /** Rows and the mini player (44–56 dp, up to ~3x density). */
    const val SMALL_PX = 160

    /** Mid-sized use; also what the notification asks for. */
    const val MEDIUM_PX = 544

    /** The full player's artwork; about a phone's width. */
    const val LARGE_PX = 1080

    private val BUCKETS = intArrayOf(SMALL_PX, MEDIUM_PX, LARGE_PX)

    /** The smallest bucket at least [displayPx] wide, or the largest one. */
    fun bucketFor(displayPx: Int): Int = BUCKETS.firstOrNull { it >= displayPx } ?: BUCKETS.last()
}

/**
 * Square artwork for [url], requested at the size bucket that covers [displaySize]. Non-square
 * images (16:9 video thumbnails) are cropped to their centre. Shows a plain tile while loading
 * or when there is no image.
 */
@Composable
fun Artwork(
    url: String?,
    displaySize: Dp,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(6.dp),
) {
    val px = with(LocalDensity.current) { displaySize.roundToPx() }
    val model = remember(url, px) { thumbnailUrl(url, ArtworkSizes.bucketFor(px)) }
    AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant),
    )
}
