package app.plak.catalog

import app.plak.innertube.CatalogApi
import app.plak.innertube.Song

/*
 * Reading a whole service playlist. A playlist comes in pages of about 100 songs; saving a copy
 * and queueing the whole list (on the phone and in the car) need all of them.
 */

/** The most songs taken from one service playlist, whether it is saved or queued. */
const val PLAYLIST_SONG_LIMIT = 2_000

/** The songs of a service playlist, all pages loaded; [truncated] when it was cut at the limit. */
data class CollectedSongs(val songs: List<Song>, val truncated: Boolean)

/**
 * Loads the pages after [continuation] and appends them to [songs], stopping at [limit] songs.
 * Throws whatever [CatalogApi.playlistContinuation] throws, so a partial list is never returned.
 */
suspend fun collectPlaylistSongs(
    catalog: CatalogApi,
    songs: List<Song>,
    continuation: String?,
    limit: Int = PLAYLIST_SONG_LIMIT,
): CollectedSongs {
    val all = songs.toMutableList()
    var next = continuation
    while (next != null && all.size < limit) {
        val page = catalog.playlistContinuation(next)
        all += page.songs
        next = page.continuation
        // A page that adds nothing but points on would otherwise loop forever.
        if (page.songs.isEmpty() && page.unavailableCount == 0) break
    }
    val truncated = all.size > limit || (next != null && all.size >= limit)
    return CollectedSongs(all.take(limit), truncated)
}
