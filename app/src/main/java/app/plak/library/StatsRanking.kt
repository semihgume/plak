package app.plak.library

import app.plak.innertube.Song
import app.plak.sorting.parseDurationSeconds

/** How many entries each ranking keeps. */
const val STATS_TOP_COUNT = 20

/** A song with its play count in the period. */
data class RankedSong(val song: Song, val plays: Int, val lastPlayedAt: Long)

/**
 * An artist or an album with the plays of all its songs. [browseId] is set when a catalog id is
 * known (so the page can be opened), null when the group was made from text only.
 * [detail] is the album's artists; artists have none.
 */
data class RankedGroup(
    val name: String,
    val detail: String?,
    val thumbnailUrl: String?,
    val browseId: String?,
    val plays: Int,
    val lastPlayedAt: Long,
)

/** Everything the statistics screen shows for one period. */
data class PeriodStats(
    val plays: Int,
    /** Approximate: the sum of the played songs' durations, a song without a readable duration counting zero. */
    val listeningSeconds: Long,
    val topSongs: List<RankedSong>,
    val topArtists: List<RankedGroup>,
    val topAlbums: List<RankedGroup>,
) {
    companion object {
        val EMPTY = PeriodStats(0, 0, emptyList(), emptyList(), emptyList())
    }
}

/**
 * Ranks the per-song [rows] of one period. Most plays first, ties broken by the most recent play.
 *
 * - Artists group by artist id when the song has one, else by the artists text. The name shown is
 *   the shortest artists text of the group, which is the solo name when some songs carry a
 *   feature list ("A" rather than "A & B"). Songs with neither are left out.
 * - Albums group by album id when present, else by album title and artists. Songs without an
 *   album are left out.
 */
internal fun rankStats(rows: List<SongPlays>, top: Int = STATS_TOP_COUNT): PeriodStats {
    if (rows.isEmpty()) return PeriodStats.EMPTY
    val songs = rows.map { RankedSong(it.toSong(), it.plays, it.lastPlayedAt) }
    return PeriodStats(
        plays = rows.sumOf { it.plays },
        listeningSeconds = rows.sumOf { (parseDurationSeconds(it.durationText) ?: 0L) * it.plays },
        topSongs = songs.sortedWith(SONG_RANKING).take(top),
        topArtists = rankGroups(
            rows,
            top,
            keyOf = { r ->
                r.artistId?.let { "id:$it" } ?: r.artists.trim().takeIf { it.isNotEmpty() }?.let { "t:$it" }
            },
            build = { members ->
                val name = members.map { it.artists.trim() }.filter { it.isNotEmpty() }.minByOrNull { it.length }
                    ?: members.first().artists
                group(members, name, detail = null, browseId = members.firstNotNullOfOrNull { it.artistId })
            },
        ),
        topAlbums = rankGroups(
            rows,
            top,
            keyOf = { r ->
                val album = r.album?.trim().orEmpty()
                if (album.isEmpty()) null else r.albumId?.let { "id:$it" } ?: "t:$album\u0000${r.artists.trim()}"
            },
            build = { members ->
                val newest = members.maxBy { it.lastPlayedAt }
                group(
                    members,
                    name = newest.album.orEmpty().trim(),
                    detail = newest.artists.trim().ifEmpty { null },
                    browseId = newest.albumId,
                )
            },
        ),
    )
}

private val SONG_RANKING: Comparator<RankedSong> =
    compareByDescending<RankedSong> { it.plays }.thenByDescending { it.lastPlayedAt }

private val GROUP_RANKING: Comparator<RankedGroup> =
    compareByDescending<RankedGroup> { it.plays }.thenByDescending { it.lastPlayedAt }

private fun rankGroups(
    rows: List<SongPlays>,
    top: Int,
    keyOf: (SongPlays) -> String?,
    build: (List<SongPlays>) -> RankedGroup,
): List<RankedGroup> =
    rows.mapNotNull { row -> keyOf(row)?.let { it to row } }
        .groupBy({ it.first }, { it.second })
        .values
        .map(build)
        .sortedWith(GROUP_RANKING)
        .take(top)

private fun group(members: List<SongPlays>, name: String, detail: String?, browseId: String?): RankedGroup {
    val newest = members.maxBy { it.lastPlayedAt }
    return RankedGroup(
        name = name,
        detail = detail,
        thumbnailUrl = newest.thumbnailUrl ?: members.firstNotNullOfOrNull { it.thumbnailUrl },
        browseId = browseId,
        plays = members.sumOf { it.plays },
        lastPlayedAt = newest.lastPlayedAt,
    )
}

private fun SongPlays.toSong() = Song(
    videoId = videoId,
    title = title,
    artists = artists,
    album = album,
    durationText = durationText,
    thumbnailUrl = thumbnailUrl,
    artistId = artistId,
    albumId = albumId,
)
