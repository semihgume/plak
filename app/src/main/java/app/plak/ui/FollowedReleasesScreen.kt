package app.plak.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.releases.FollowedRelease
import app.plak.releases.ReleaseFeed

/**
 * The recent albums and singles of the followed artists, newest year first, filled in as each
 * artist's page arrives (a bar under the top bar shows how far). [feed] is null while the followed
 * list is read; [savedAlbumIds] (null while loading) marks the releases already in the library.
 * "Refresh" asks for every artist again; artists that failed get their own "Retry".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FollowedReleasesScreen(
    feed: ReleaseFeed?,
    savedAlbumIds: Set<String>?,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onRetryFailed: () -> Unit,
    onOpen: (browseId: String) -> Unit,
) {
    val loading = feed != null && feed.loadingCount > 0
    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(stringResource(R.string.followed_releases), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { BackButton(onBack) },
                    actions = {
                        if (feed != null && feed.artistCount > 0) {
                            IconButton(onClick = onRefresh, enabled = !loading) {
                                Icon(painterResource(R.drawable.ic_refresh), stringResource(R.string.refresh))
                            }
                        }
                    },
                )
                if (loading) {
                    LinearProgressIndicator(
                        progress = { feed.doneCount.toFloat() / feed.artistCount },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
    ) { padding ->
        when {
            feed == null -> Unit
            feed.artistCount == 0 ->
                EmptyMessage(stringResource(R.string.followed_releases_none_followed), Modifier.padding(padding))
            feed.releases.isEmpty() && loading -> Column(Modifier.padding(padding)) {
                ProgressNote(feed)
                PageLoading(Modifier.weight(1f))
            }
            feed.releases.isEmpty() && feed.failures.size == feed.artistCount -> {
                val first = feed.failures.first()
                PageError(
                    PageState.Failed(isNetwork = feed.failures.any { it.isNetwork }, detail = first.detail),
                    onRetry = onRetryFailed,
                    modifier = Modifier.padding(padding),
                )
            }
            else -> ReleaseList(feed, savedAlbumIds, loading, onRetryFailed, onOpen, padding)
        }
    }
}

@Composable
private fun ReleaseList(
    feed: ReleaseFeed,
    savedAlbumIds: Set<String>?,
    loading: Boolean,
    onRetryFailed: () -> Unit,
    onOpen: (browseId: String) -> Unit,
    padding: PaddingValues,
) {
    LazyColumn(
        state = rememberLazyListState(),
        modifier = Modifier.fillMaxSize(),
        contentPadding = padding.plusBottom(8.dp),
    ) {
        item(key = "note", contentType = "note") {
            if (loading) ProgressNote(feed) else Note(stringResource(R.string.followed_releases_years, feed.fromYear, feed.fromYear + 1))
        }
        if (feed.failures.isNotEmpty()) {
            item(key = "failed", contentType = "failed") {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        pluralStringResource(R.plurals.followed_releases_failed, feed.failures.size, feed.failures.size),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onRetryFailed) { Text(stringResource(R.string.retry)) }
                }
            }
        }
        if (feed.releases.isEmpty() && !loading) {
            item(key = "empty", contentType = "empty") {
                Note(stringResource(R.string.followed_releases_empty, feed.fromYear, feed.fromYear + 1))
            }
        }
        items(feed.releases, key = { it.browseId }, contentType = { "release" }) { release ->
            ReleaseRow(
                release = release,
                saved = savedAlbumIds?.contains(release.browseId) == true,
                onClick = { onOpen(release.browseId) },
                modifier = Modifier.animateItem(),
            )
        }
    }
}

/** A release: cover, title, then kind, artists and year; a tick at the end when it is in the library. */
@Composable
private fun ReleaseRow(release: FollowedRelease, saved: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    CatalogRow(
        thumbnailUrl = release.thumbnailUrl,
        title = release.title,
        details = listOf(
            release.type ?: stringResource(R.string.release_kind_album),
            release.artists.joinToString(", "),
            release.year.toString(),
        ),
        onClick = onClick,
        modifier = modifier,
        trailing = if (saved) {
            {
                Icon(
                    painterResource(R.drawable.ic_check),
                    contentDescription = stringResource(R.string.album_in_library),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        } else {
            null
        },
    )
}

@Composable
private fun ProgressNote(feed: ReleaseFeed) {
    Note(pluralStringResource(R.plurals.followed_releases_progress, feed.artistCount, feed.doneCount, feed.artistCount))
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
