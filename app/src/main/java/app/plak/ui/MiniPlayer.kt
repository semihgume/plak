package app.plak.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.playback.PlayerUiState

/**
 * What every mini player needs from the activity, provided once through [LocalMiniPlayerHost]
 * so that screens which only pass play/pause (settings) get the rest too. The mini player
 * reports its height here so the app-wide snackbar can sit above it.
 */
class MiniPlayerHost(val onOpen: () -> Unit, val onNext: () -> Unit) {
    /** Height in pixels of the mini player on screen (navigation bar included), or 0. */
    var heightPx by mutableIntStateOf(0)
}

val LocalMiniPlayerHost = staticCompositionLocalOf<MiniPlayerHost?> { null }

@Composable
fun MiniPlayer(
    state: PlayerUiState,
    onTogglePlayPause: () -> Unit,
    host: MiniPlayerHost? = LocalMiniPlayerHost.current,
) {
    if (host != null) {
        DisposableEffect(host) { onDispose { host.heightPx = 0 } }
    }
    Surface(
        tonalElevation = 3.dp,
        modifier = if (host != null) Modifier.onSizeChanged { host.heightPx = it.height } else Modifier,
    ) {
        Column(Modifier.navigationBarsPadding()) {
            val progress = if (state.durationMs > 0) {
                (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
            } else 0f
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                drawStopIndicator = {},
                gapSize = 0.dp,
            )
            val openLabel = stringResource(R.string.open_player)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(
                        if (host != null) Modifier.clickable(onClickLabel = openLabel, onClick = host.onOpen)
                        else Modifier,
                    )
                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Artwork(
                    url = state.current?.thumbnailUrl ?: state.artworkUri,
                    displaySize = 44.dp,
                    modifier = Modifier.size(44.dp),
                )
                Column(Modifier.padding(horizontal = 12.dp).weight(1f)) {
                    Text(
                        state.title.orEmpty(),
                        style = MaterialTheme.typography.bodyLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        state.artist.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                    if (state.isBuffering) {
                        CircularProgressIndicator(Modifier.size(40.dp), strokeWidth = 2.dp)
                    }
                    IconButton(onClick = onTogglePlayPause) {
                        if (state.isPlaying) {
                            Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause))
                        } else {
                            Icon(painterResource(R.drawable.ic_play), stringResource(R.string.play))
                        }
                    }
                }
                if (host != null) {
                    IconButton(onClick = host.onNext, enabled = state.hasNext) {
                        Icon(painterResource(R.drawable.ic_skip_next), stringResource(R.string.next))
                    }
                }
            }
        }
    }
}
