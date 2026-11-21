package app.plak.auto

import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistItem
import app.plak.innertube.CatalogItem
import app.plak.innertube.PlaylistItem
import app.plak.innertube.SearchFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/**
 * What the car's search shows after the songs: a few albums, artists and playlists. One request
 * per kind, started together with the song search and run in parallel; at most [perKind] items
 * of each. A kind that fails or takes longer than [timeoutMs] is left out, so it never fails the
 * search and never holds the songs back for longer than that: [start] never fails.
 *
 * Results are shared per query like [LibrarySessionCallback.SongSearch] (the car's search, its
 * result pages); a result that misses a kind is kept only for [partialMaxAgeMs], so a search
 * made while the network was gone does not stay incomplete.
 *
 * Voice requests do not use this: "play X" still plays the best song.
 *
 * Main thread only (the thread [scope] runs on).
 */
class CatalogSearch(
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val search: suspend (String, SearchFilter) -> List<CatalogItem>,
    private val timeoutMs: Long = TIMEOUT_MS,
    private val perKind: Int = PER_KIND,
    private val maxAgeMs: Long = MAX_AGE_MS,
    private val partialMaxAgeMs: Long = PARTIAL_MAX_AGE_MS,
    /** Called with the kind ("albums", "artists", "playlists") and the error, null for a timeout. */
    private val onFailure: (kind: String, error: Throwable?) -> Unit = { _, _ -> },
) {
    data class Results(
        val albums: List<AlbumItem>,
        val artists: List<ArtistItem>,
        val playlists: List<PlaylistItem>,
        /** False when a kind failed or timed out. */
        val complete: Boolean = true,
    ) {
        val size: Int get() = albums.size + artists.size + playlists.size

        companion object {
            val EMPTY = Results(emptyList(), emptyList(), emptyList())
        }
    }

    private class Entry(val startedAt: Long) {
        lateinit var results: Deferred<Results>

        /** Set when the results arrived without one of the kinds. */
        var partial = false
    }

    private val entries = LinkedHashMap<String, Entry>()

    fun start(query: String): Deferred<Results> {
        val key = query.trim()
        if (key.isEmpty()) return CompletableDeferred(Results.EMPTY)
        val now = clock()
        entries.entries.removeAll { (_, e) -> now - e.startedAt > (if (e.partial) partialMaxAgeMs else maxAgeMs) }
        entries[key]?.let { return it.results }
        val entry = Entry(now)
        entry.results = scope.async(start = CoroutineStart.LAZY) {
            val albums = async { kind("albums", key, SearchFilter.ALBUMS) }
            val artists = async { kind("artists", key, SearchFilter.ARTISTS) }
            val playlists = async { kind("playlists", key, SearchFilter.FEATURED_PLAYLISTS) }
            val a = albums.await()
            val b = artists.await()
            val c = playlists.await()
            Results(
                albums = a.orEmpty().filterIsInstance<AlbumItem>().distinctBy { it.browseId }.take(perKind),
                artists = b.orEmpty().filterIsInstance<ArtistItem>().distinctBy { it.browseId }.take(perKind),
                playlists = c.orEmpty().filterIsInstance<PlaylistItem>().distinctBy { it.playlistId }.take(perKind),
                complete = a != null && b != null && c != null,
            ).also { entry.partial = !it.complete }
        }
        entries[key] = entry
        while (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
        entry.results.start()
        return entry.results
    }

    /** The items of one kind, or null if they failed or did not come in time. */
    private suspend fun kind(name: String, query: String, filter: SearchFilter): List<CatalogItem>? = try {
        withTimeoutOrNull(timeoutMs) { search(query, filter) }.also { if (it == null) onFailure(name, null) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        onFailure(name, e)
        null
    }

    companion object {
        /** Each kind may take this long; the songs are not held back any longer than that. */
        const val TIMEOUT_MS = 4_000L

        /** Items of each kind after the songs. */
        const val PER_KIND = 4

        const val MAX_AGE_MS = 5 * 60_000L
        const val PARTIAL_MAX_AGE_MS = 30_000L
        private const val MAX_ENTRIES = 8
    }
}
