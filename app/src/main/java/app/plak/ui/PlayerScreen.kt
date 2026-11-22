package app.plak.ui

import androidx.compose.animation.core.animate
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import app.plak.R
import app.plak.playback.PlayerUiState
import app.plak.playback.RepeatMode
import app.plak.playback.SleepTimerState

/** Height of the player's top row (collapse and queue buttons), status bar excluded. */
val PlayerHeaderHeight = 52.dp

/** How far the player must be pulled down, or how fast flung, to close on release. */
private val DismissDistance = 120.dp
private val DismissVelocityPerSecond = 1000.dp

/**
 * The full-screen player. It can be closed with [onCollapse] from the collapse button, from
 * back (handled by the caller) or by pulling the top part (header and artwork) down; the seek
 * bar and the buttons below are left out of that gesture so they never compete with it.
 */
@Composable
fun PlayerScreen(
    state: PlayerUiState,
    onCollapse: () -> Unit,
    onOpenQueue: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onShuffleUpcoming: () -> Unit,
    onCycleRepeat: () -> Unit,
    /** Whether the current song is liked. */
    liked: Boolean,
    onToggleLike: () -> Unit,
    onAddToPlaylist: () -> Unit,
    /** Download or remove the current song; see [DownloadsViewModel.toggleSong]. */
    onDownload: () -> Unit,
    modifier: Modifier = Modifier,
    /** Opens the current song's artist page; null when the song has no artist id. */
    onGoToArtist: (() -> Unit)? = null,
    /** Opens the current song's album page; null when the song has no album id. */
    onGoToAlbum: (() -> Unit)? = null,
    sleepTimer: SleepTimerState = SleepTimerState.Off,
    /** The sleep timer and the speed are offered (in the overflow menu) only when both are given. */
    sleepTimerActions: SleepTimerActions? = null,
    onSetSpeed: ((Float) -> Unit)? = null,
    /** Replaces the queue with the current song, playing on, and its radio; null when there is no song. */
    onStartRadio: (() -> Unit)? = null,
    /** Shares the current song's link; null when there is no song. */
    onShare: (() -> Unit)? = null,
) {
    val density = LocalDensity.current
    var pullDown by remember { mutableFloatStateOf(0f) }
    val dragState = rememberDraggableState { delta -> pullDown = (pullDown + delta).coerceAtLeast(0f) }
    val dismissDrag = Modifier.draggable(
        state = dragState,
        orientation = Orientation.Vertical,
        onDragStopped = { velocity ->
            val far = pullDown > with(density) { DismissDistance.toPx() }
            val fast = velocity > with(density) { DismissVelocityPerSecond.toPx() }
            if (far || fast) onCollapse() else animate(pullDown, 0f) { value, _ -> pullDown = value }
        },
    )

    var sleepTimerDialog by rememberSaveable { mutableStateOf(false) }
    var speedDialog by rememberSaveable { mutableStateOf(false) }
    val extras = sleepTimerActions != null && onSetSpeed != null
    if (sleepTimerDialog && sleepTimerActions != null) {
        SleepTimerDialog(sleepTimer, sleepTimerActions, onDismiss = { sleepTimerDialog = false })
    }
    if (speedDialog && onSetSpeed != null) {
        SpeedDialog(state.speed, onSetSpeed, onDismiss = { speedDialog = false })
    }

    Surface(modifier.fillMaxSize().graphicsLayer { translationY = pullDown }) {
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)),
        ) {
            val artworkUrl = state.current?.thumbnailUrl ?: state.artworkUri
            val artworkSize = min(maxWidth, maxHeight)
            val header = @Composable {
                Header(
                    state.current?.videoId, onCollapse, onDownload, onAddToPlaylist, onOpenQueue,
                    SongMenuActions(
                        onStartRadio, onShare, onGoToArtist, onGoToAlbum,
                        // A timer that is set can be looked at and turned off even with nothing loaded.
                        sleepTimer = { sleepTimerDialog = true }.takeIf {
                            extras && (state.hasMedia || sleepTimer != SleepTimerState.Off)
                        },
                        speed = { speedDialog = true }.takeIf { extras && state.hasMedia },
                        speedValue = state.speed,
                    ),
                )
            }
            val details = @Composable {
                Details(
                    state, liked, onToggleLike, onTogglePlayPause, onSkipPrevious, onSkipNext, onSeek, onShuffleUpcoming,
                    onCycleRepeat,
                )
                if (extras) {
                    PlayerActiveExtras(
                        sleepTimer, state.speed,
                        onOpenSleepTimer = { sleepTimerDialog = true },
                        onOpenSpeed = { speedDialog = true },
                    )
                }
            }
            if (maxWidth > maxHeight) {
                // Landscape: artwork on the left, everything else on the right (scrolls if it must).
                Row(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                    Column(Modifier.fillMaxHeight().weight(1f).then(dismissDrag)) {
                        header()
                        ArtworkBox(artworkUrl, artworkSize, Modifier.weight(1f).padding(bottom = 16.dp))
                    }
                    Box(
                        Modifier.fillMaxHeight().weight(1f).padding(start = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp)) {
                            details()
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
                    Column(Modifier.weight(1f).then(dismissDrag)) {
                        header()
                        ArtworkBox(artworkUrl, artworkSize, Modifier.weight(1f).padding(vertical = 16.dp))
                    }
                    details()
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun Header(
    videoId: String?,
    onCollapse: () -> Unit,
    onDownload: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onOpenQueue: () -> Unit,
    menu: SongMenuActions,
) {
    Row(
        Modifier.fillMaxWidth().height(PlayerHeaderHeight).padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onCollapse) {
            Icon(painterResource(R.drawable.ic_expand_more), stringResource(R.string.collapse_player))
        }
        Spacer(Modifier.weight(1f))
        PlayerDownloadButton(videoId, onDownload)
        IconButton(onClick = onAddToPlaylist, enabled = videoId != null) {
            Icon(painterResource(R.drawable.ic_playlist_add), stringResource(R.string.add_to_playlist))
        }
        IconButton(onClick = onOpenQueue) {
            Icon(painterResource(R.drawable.ic_queue), stringResource(R.string.open_queue))
        }
        if (menu.any) SongMoreMenu(menu)
    }
}

/** The entries of the player's overflow menu for the current song; a null one is left out. */
private class SongMenuActions(
    val startRadio: (() -> Unit)?,
    val share: (() -> Unit)?,
    val goToArtist: (() -> Unit)?,
    val goToAlbum: (() -> Unit)?,
    /** Opens the sleep timer's dialog. */
    val sleepTimer: (() -> Unit)?,
    /** Opens the playback speed's dialog; [speedValue] is shown next to the entry. */
    val speed: (() -> Unit)?,
    val speedValue: Float,
) {
    val any: Boolean
        get() = startRadio != null || share != null || goToArtist != null || goToAlbum != null ||
            sleepTimer != null || speed != null
}

/**
 * "Start radio", "Go to artist", "Go to album" and "Share" for the current song, then the sleep
 * timer and the playback speed, behind an overflow button.
 */
@Composable
private fun SongMoreMenu(menu: SongMenuActions) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.more_options))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            val entries = listOf(
                R.string.start_radio to menu.startRadio,
                R.string.go_to_artist to menu.goToArtist,
                R.string.go_to_album to menu.goToAlbum,
                R.string.share to menu.share,
            )
            for ((label, action) in entries) {
                if (action == null) continue
                DropdownMenuItem(
                    text = { Text(stringResource(label)) },
                    onClick = {
                        expanded = false
                        action()
                    },
                )
            }
            menu.sleepTimer?.let { open ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sleep_timer)) },
                    onClick = {
                        expanded = false
                        open()
                    },
                )
            }
            menu.speed?.let { open ->
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.playback_speed)) },
                    trailingIcon = {
                        Text(
                            playbackSpeedLabel(menu.speedValue),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    },
                    onClick = {
                        expanded = false
                        open()
                    },
                )
            }
        }
    }
}

/** The largest square that fits in the space it is given, centred. */
@Composable
private fun ArtworkBox(url: String?, displaySize: Dp, modifier: Modifier) {
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Artwork(url, displaySize, Modifier.aspectRatio(1f), shape = RoundedCornerShape(12.dp))
    }
}

@Composable
private fun Details(
    state: PlayerUiState,
    liked: Boolean,
    onToggleLike: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onShuffleUpcoming: () -> Unit,
    onCycleRepeat: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    state.title.orEmpty(),
                    style = MaterialTheme.typography.headlineSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle =
                    listOfNotNull(state.artist, state.current?.album).filter { it.isNotBlank() }.joinToString(" • ")
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            LikeButton(liked, enabled = state.current != null, onToggle = onToggleLike)
        }
        Spacer(Modifier.height(16.dp))
        SeekBar(state, onSeek)
        Spacer(Modifier.height(8.dp))
        Controls(state, onTogglePlayPause, onSkipPrevious, onSkipNext, onShuffleUpcoming, onCycleRepeat)
    }
}

/**
 * While the finger is on the slider its value is local and the player's position updates are
 * ignored; the seek is sent once, on release. A song change drops an unfinished drag.
 */
@Composable
private fun SeekBar(state: PlayerUiState, onSeek: (Long) -> Unit) {
    val duration = state.durationMs
    var scrubbing by remember(state.currentIndex, state.current?.videoId) { mutableStateOf<Float?>(null) }
    val end = duration.coerceAtLeast(1L).toFloat()
    // The duration is unknown until the song is prepared (for example right after the queue was
    // restored); the thumb then stays at the start instead of jumping to the end.
    val shown = if (duration > 0) (scrubbing ?: state.positionMs.toFloat()).coerceIn(0f, end) else 0f
    val elapsed = formatPlaybackTime(if (duration > 0) shown.toLong() else state.positionMs)
    val total = if (duration > 0) formatPlaybackTime(duration) else state.current?.durationText ?: formatPlaybackTime(0)
    val label = stringResource(R.string.song_position)
    val position = stringResource(R.string.time_of, elapsed, total)
    Slider(
        value = shown,
        onValueChange = { scrubbing = it },
        onValueChangeFinished = {
            scrubbing?.let { onSeek(it.toLong()) }
            scrubbing = null
        },
        valueRange = 0f..end,
        enabled = duration > 0,
        modifier = Modifier.fillMaxWidth().semantics {
            contentDescription = label
            stateDescription = position
        },
    )
    Row(Modifier.fillMaxWidth()) {
        val style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Text(elapsed, style = style, color = color)
        Spacer(Modifier.weight(1f))
        Text(total, style = style, color = color)
    }
}

/** A heart that is filled while the song is liked; announced as a toggle. */
@Composable
private fun LikeButton(liked: Boolean, enabled: Boolean, onToggle: () -> Unit) {
    IconToggleButton(checked = liked, onCheckedChange = { onToggle() }, enabled = enabled) {
        Icon(
            painterResource(if (liked) R.drawable.ic_favorite else R.drawable.ic_favorite_border),
            stringResource(R.string.like),
            tint = if (liked && enabled) MaterialTheme.colorScheme.primary else LocalContentColor.current,
        )
    }
}

@Composable
private fun Controls(
    state: PlayerUiState,
    onTogglePlayPause: () -> Unit,
    onSkipPrevious: () -> Unit,
    onSkipNext: () -> Unit,
    onShuffleUpcoming: () -> Unit,
    onCycleRepeat: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        val upcoming = state.queue.size - state.currentIndex - 1
        IconButton(onClick = onShuffleUpcoming, enabled = state.currentIndex >= 0 && upcoming >= 2) {
            Icon(painterResource(R.drawable.ic_shuffle), stringResource(R.string.shuffle_upcoming))
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onSkipPrevious, enabled = state.hasMedia, modifier = Modifier.size(56.dp)) {
            Icon(painterResource(R.drawable.ic_skip_previous), stringResource(R.string.previous), Modifier.size(32.dp))
        }
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(80.dp), contentAlignment = Alignment.Center) {
            if (state.isBuffering) {
                CircularProgressIndicator(Modifier.size(80.dp), strokeWidth = 3.dp)
            }
            FilledIconButton(onClick = onTogglePlayPause, enabled = state.hasMedia, modifier = Modifier.size(68.dp)) {
                if (state.isPlaying) {
                    Icon(painterResource(R.drawable.ic_pause), stringResource(R.string.pause), Modifier.size(36.dp))
                } else {
                    Icon(painterResource(R.drawable.ic_play), stringResource(R.string.play), Modifier.size(36.dp))
                }
            }
        }
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onSkipNext, enabled = state.hasNext, modifier = Modifier.size(56.dp)) {
            Icon(painterResource(R.drawable.ic_skip_next), stringResource(R.string.next), Modifier.size(32.dp))
        }
        Spacer(Modifier.weight(1f))
        val (icon, description) = when (state.repeat) {
            RepeatMode.OFF -> R.drawable.ic_repeat to R.string.repeat_off
            RepeatMode.ALL -> R.drawable.ic_repeat to R.string.repeat_all
            RepeatMode.ONE -> R.drawable.ic_repeat_one to R.string.repeat_one
        }
        IconButton(onClick = onCycleRepeat, enabled = state.hasMedia) {
            Icon(
                painterResource(icon),
                stringResource(description),
                tint = when {
                    !state.hasMedia -> LocalContentColor.current // the button's disabled colour
                    state.repeat == RepeatMode.OFF -> MaterialTheme.colorScheme.onSurfaceVariant
                    else -> MaterialTheme.colorScheme.primary
                },
            )
        }
    }
}
