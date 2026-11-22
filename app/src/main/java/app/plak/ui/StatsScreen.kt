package app.plak.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.innertube.Song
import app.plak.library.PeriodStats
import app.plak.library.RankedGroup
import app.plak.library.StatsPeriod

/**
 * Listening statistics: period chips, a summary line, then the top songs, artists and albums of
 * the period. A song plays the top-songs list from it; an artist or album opens its page when its
 * id is known and is otherwise plain text.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    state: StatsUiState,
    favoriteIds: Set<String>,
    onSelectPeriod: (StatsPeriod) -> Unit,
    onBack: () -> Unit,
    onPlay: (songs: List<Song>, index: Int) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenAlbum: (String) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.stats)) },
                navigationIcon = { BackButton(onBack) },
            )
        },
    ) { padding ->
        val stats = state.stats
        LazyColumn(Modifier.fillMaxSize(), contentPadding = padding.plusBottom(8.dp)) {
            item(key = "periods", contentType = "periods") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (period in StatsPeriod.entries) {
                        FilterChip(
                            selected = state.period == period,
                            onClick = { onSelectPeriod(period) },
                            label = { Text(stringResource(period.label())) },
                        )
                    }
                }
            }
            when {
                stats == null -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
                stats.plays == 0 -> item(key = "empty") {
                    Text(
                        stringResource(R.string.stats_empty),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.fillMaxWidth().padding(32.dp),
                    )
                }
                else -> statsSections(stats, favoriteIds, onPlay, onOpenArtist, onOpenAlbum)
            }
        }
    }
}

private fun StatsPeriod.label(): Int = when (this) {
    StatsPeriod.WEEK -> R.string.stats_period_week
    StatsPeriod.MONTH -> R.string.stats_period_month
    StatsPeriod.ALL -> R.string.stats_period_all
}

private fun androidx.compose.foundation.lazy.LazyListScope.statsSections(
    stats: PeriodStats,
    favoriteIds: Set<String>,
    onPlay: (List<Song>, Int) -> Unit,
    onOpenArtist: (String) -> Unit,
    onOpenAlbum: (String) -> Unit,
) {
    item(key = "summary", contentType = "summary") { Summary(stats) }

    item(key = "songs-header", contentType = "header") { SectionHeader(R.string.stats_top_songs) }
    val songs = stats.topSongs.map { it.song }
    itemsIndexed(stats.topSongs, key = { _, it -> "song:" + it.song.videoId }, contentType = { _, _ -> "song" }) { index, ranked ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlayCount(ranked.plays, Modifier.padding(start = 16.dp))
            SongRow(
                song = ranked.song,
                liked = ranked.song.videoId in favoriteIds,
                onClick = { onPlay(songs, index) },
                modifier = Modifier.weight(1f),
            )
        }
    }

    if (stats.topArtists.isNotEmpty()) {
        item(key = "artists-header", contentType = "header") { SectionHeader(R.string.stats_top_artists) }
        itemsIndexed(stats.topArtists, key = { i, _ -> "artist:$i" }, contentType = { _, _ -> "group" }) { _, artist ->
            GroupRow(artist, round = true, onOpen = onOpenArtist)
        }
    }
    if (stats.topAlbums.isNotEmpty()) {
        item(key = "albums-header", contentType = "header") { SectionHeader(R.string.stats_top_albums) }
        itemsIndexed(stats.topAlbums, key = { i, _ -> "album:$i" }, contentType = { _, _ -> "group" }) { _, album ->
            GroupRow(album, round = false, onOpen = onOpenAlbum)
        }
    }
}

@Composable
private fun Summary(stats: PeriodStats) {
    val (hours, minutes) = remember(stats.listeningSeconds) { listeningHoursMinutes(stats.listeningSeconds) }
    val time = if (hours > 0) stringResource(R.string.stats_time_hours_minutes, hours, minutes)
    else stringResource(R.string.stats_time_minutes, minutes)
    Text(
        stringResource(R.string.stats_summary, pluralStringResource(R.plurals.stats_plays, stats.plays, stats.plays), time),
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun SectionHeader(title: Int) {
    Text(
        stringResource(title),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 4.dp),
    )
}

/** The play count in front of a song row; spoken as a whole ("12 plays"). */
@Composable
private fun PlayCount(plays: Int, modifier: Modifier = Modifier) {
    val spoken = pluralStringResource(R.plurals.stats_plays, plays, plays)
    Text(
        plays.toString(),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        maxLines = 1,
        modifier = modifier.size(width = 36.dp, height = 24.dp).semantics { contentDescription = spoken },
    )
}

/** An artist or album: artwork, name, the album's artists, and the play count; clickable only with a [RankedGroup.browseId]. */
@Composable
private fun GroupRow(group: RankedGroup, round: Boolean, onOpen: (String) -> Unit) {
    val id = group.browseId
    val plays = pluralStringResource(R.plurals.stats_plays, group.plays, group.plays)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (id != null) Modifier.clickable { onOpen(id) } else Modifier)
            .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Artwork(
            group.thumbnailUrl,
            displaySize = 52.dp,
            modifier = Modifier.size(52.dp),
            shape = if (round) CircleShape else RoundedCornerShape(6.dp),
        )
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Text(group.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(group.detail, plays).joinToString(" • "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
