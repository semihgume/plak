package app.plak.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.downloads.DownloadState
import app.plak.downloads.DownloadStatus

/**
 * Download state for every song row, provided once for the whole app through [LocalDownloadUi].
 * It holds [State]s, not values: [states] changes on every progress tick, and each row reads only
 * its own entry through [rememberDownloadState], so a tick recomposes the one indicator it
 * concerns instead of every list on screen.
 */
@Stable
class DownloadUi(
    val states: State<Map<String, DownloadState>>,
    val pinnedSongIds: State<Set<String>>,
    /** The "download liked songs" setting. */
    val downloadLiked: State<Boolean>,
    /** Songs of downloaded saved albums. */
    val pinnedAlbumSongIds: State<Set<String>> = mutableStateOf(emptySet()),
)

/** Defaults to "nothing kept", so previews and tests need not provide it. */
val LocalDownloadUi = staticCompositionLocalOf {
    DownloadUi(mutableStateOf(emptyMap()), mutableStateOf(emptySet()), mutableStateOf(false))
}

/** The state of one song; changes only when that song's entry changes. Null when it is not kept. */
@Composable
fun rememberDownloadState(videoId: String?): State<DownloadState?> {
    val ui = LocalDownloadUi.current
    return remember(ui, videoId) { derivedStateOf { videoId?.let { ui.states.value[it] } } }
}

/** How far [videoIds] are downloaded; changes only when a count changes, not on progress ticks. */
@Composable
fun rememberDownloadProgress(videoIds: List<String>): State<DownloadProgress> {
    val ui = LocalDownloadUi.current
    return remember(ui, videoIds) { derivedStateOf { downloadProgress(videoIds, ui.states.value) } }
}

/** What a song's download entry should offer right now (see [songDownloadAction]). */
@Composable
fun rememberSongDownloadAction(videoId: String, liked: Boolean): State<SongDownloadAction> {
    val ui = LocalDownloadUi.current
    return remember(ui, videoId, liked) {
        derivedStateOf {
            songDownloadAction(
                pinned = videoId in ui.pinnedSongIds.value,
                kept = videoId in ui.states.value,
                liked = liked,
                downloadLiked = ui.downloadLiked.value,
                inPinnedAlbum = videoId in ui.pinnedAlbumSongIds.value,
            )
        }
    }
}

/** A size formatted for the UI's locale. */
@Composable
fun formatSize(bytes: Long): String = formatBytes(bytes, Locale.current.platformLocale)

@Composable
private fun downloadStateLabel(state: DownloadState): String = when (state.status) {
    DownloadStatus.DOWNLOADED -> stringResource(R.string.download_state_downloaded)
    DownloadStatus.DOWNLOADING -> stringResource(R.string.download_state_downloading, state.percent.coerceIn(0, 100))
    DownloadStatus.QUEUED -> stringResource(R.string.download_state_queued)
    DownloadStatus.FAILED -> stringResource(R.string.download_state_failed)
}

/**
 * The small mark before a song row's details: a tick when downloaded, a progress ring while
 * downloading, a muted arrow while waiting, a red mark when it failed; nothing when not kept.
 * With [showText] it also says the size (when downloaded, from [bytes]) or the state in words,
 * for the Downloads screen.
 */
@Composable
fun DownloadBadge(videoId: String, showText: Boolean = false, bytes: Long? = null) {
    val state by rememberDownloadState(videoId)
    val current = state ?: return
    val label = downloadStateLabel(current)
    val size = Modifier.size(14.dp)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 6.dp)) {
        when (current.status) {
            DownloadStatus.DOWNLOADED ->
                Icon(painterResource(R.drawable.ic_download_done), label, size, tint = MaterialTheme.colorScheme.primary)
            DownloadStatus.DOWNLOADING -> CircularProgressIndicator(
                progress = { current.percent.coerceIn(0, 100) / 100f },
                modifier = size.padding(1.dp).semantics { contentDescription = label },
                strokeWidth = 2.dp,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
            DownloadStatus.QUEUED ->
                Icon(painterResource(R.drawable.ic_download), label, size, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            DownloadStatus.FAILED ->
                Icon(painterResource(R.drawable.ic_error), label, size, tint = MaterialTheme.colorScheme.error)
        }
        if (showText) {
            val text = when (current.status) {
                DownloadStatus.DOWNLOADED -> bytes?.let { formatSize(it) }
                DownloadStatus.DOWNLOADING -> stringResource(R.string.download_percent, current.percent.coerceIn(0, 100))
                DownloadStatus.QUEUED -> stringResource(R.string.download_waiting)
                DownloadStatus.FAILED -> stringResource(R.string.download_failed_short)
            }
            if (text != null) {
                Text(
                    text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (current.status == DownloadStatus.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
    }
}

/**
 * The full player's download button for the current song: an arrow when it is not kept, a tick
 * when downloaded, a ring while downloading, a red mark when it failed. What a tap does is
 * decided by [DownloadsViewModel.toggleSong].
 */
@Composable
fun PlayerDownloadButton(videoId: String?, onClick: () -> Unit) {
    val state by rememberDownloadState(videoId)
    val current = state
    val label = stringResource(R.string.download)
    val stateLabel = current?.let { downloadStateLabel(it) } ?: stringResource(R.string.download_state_none)
    IconButton(
        onClick = onClick,
        enabled = videoId != null,
        modifier = Modifier.semantics { stateDescription = stateLabel },
    ) {
        when (current?.status) {
            null -> Icon(painterResource(R.drawable.ic_download), label)
            DownloadStatus.DOWNLOADED ->
                Icon(painterResource(R.drawable.ic_download_done), label, tint = MaterialTheme.colorScheme.primary)
            DownloadStatus.DOWNLOADING -> Box(contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    progress = { current.percent.coerceIn(0, 100) / 100f },
                    modifier = Modifier.size(28.dp),
                    strokeWidth = 2.dp,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                )
                Icon(painterResource(R.drawable.ic_download), label, Modifier.size(16.dp))
            }
            DownloadStatus.QUEUED ->
                Icon(painterResource(R.drawable.ic_download), label, tint = MaterialTheme.colorScheme.primary)
            DownloadStatus.FAILED ->
                Icon(painterResource(R.drawable.ic_error), label, tint = MaterialTheme.colorScheme.error)
        }
    }
}

/** The summary line under a "Download" toggle, in words. */
@Composable
fun downloadSummaryText(summary: DownloadSummary): String = when (summary) {
    DownloadSummary.Hint -> stringResource(R.string.download_summary_hint)
    is DownloadSummary.AllDone -> pluralStringResource(R.plurals.download_summary_all, summary.total, summary.total)
    is DownloadSummary.Partial -> {
        val counts = pluralStringResource(R.plurals.download_summary_partial, summary.total, summary.downloaded, summary.total)
        if (summary.failed == 0) {
            counts
        } else {
            stringResource(
                R.string.download_summary_with_failed,
                counts,
                pluralStringResource(R.plurals.download_summary_failed, summary.failed, summary.failed),
            )
        }
    }
}

/**
 * "Download" for a whole set of songs (a playlist, the liked songs): a switch with a summary of how
 * far [videoIds] are downloaded. Turning it off asks first when something would be deleted.
 */
@Composable
fun DownloadToggleRow(
    title: String,
    checked: Boolean,
    videoIds: List<String>,
    onCheckedChange: (Boolean) -> Unit,
    confirmOffText: String,
) {
    val progress by rememberDownloadProgress(videoIds)
    var confirming by rememberSaveable { mutableStateOf(false) }
    if (confirming) {
        ConfirmDialog(
            title = stringResource(R.string.remove_downloads_title),
            text = confirmOffText,
            confirmLabel = stringResource(R.string.remove),
            onConfirm = {
                confirming = false
                onCheckedChange(false)
            },
            onDismiss = { confirming = false },
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Switch) { on ->
                if (!on && confirmTurningOff(progress)) confirming = true else onCheckedChange(on)
            }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painterResource(if (checked) R.drawable.ic_download_done else R.drawable.ic_download),
            contentDescription = null,
            tint = if (checked) MaterialTheme.colorScheme.primary else LocalContentColor.current,
        )
        Column(Modifier.weight(1f).padding(horizontal = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                downloadSummaryText(downloadSummary(progress, checked)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // The row handles the toggle, so the switch itself is display-only.
        Switch(checked = checked, onCheckedChange = null)
    }
}
