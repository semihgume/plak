package app.plak.releases

import app.plak.innertube.AlbumItem
import app.plak.innertube.CatalogApi
import app.plak.innertube.releases
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * The releases of each followed artist, kept in memory for [maxAgeMs] so that leaving the
 * "new from your artists" page and coming back does not ask the service again. One artist page
 * per artist; at most [parallelism] of them are requested at the same time, however many
 * artists are followed. Nothing is requested in the background: only [releases] asks.
 *
 * A failed load is not kept; the next call tries again. Entries older than [maxAgeMs] are dropped
 * whenever the cache is used, so artists no longer followed do not stay for long.
 *
 * Main thread only (the thread of the callers' coroutines); the requests themselves run off it.
 */
class ArtistReleaseCache(
    private val catalog: CatalogApi,
    private val clock: () -> Long,
    private val maxAgeMs: Long = MAX_AGE_MS,
    parallelism: Int = PARALLELISM,
) {
    private class Entry(val releases: List<AlbumItem>, val loadedAt: Long)

    private val entries = HashMap<String, Entry>()
    private val permits = Semaphore(parallelism)

    /**
     * The artist's albums, singles and EPs in page order: from memory when loaded less than
     * [maxAgeMs] ago, unless [refresh]. Throws what [CatalogApi.artist] throws.
     */
    suspend fun releases(artistId: String, refresh: Boolean = false): List<AlbumItem> {
        val now = clock()
        entries.values.removeAll { now - it.loadedAt > maxAgeMs }
        if (!refresh) entries[artistId]?.let { return it.releases }
        val releases = permits.withPermit { catalog.artist(artistId) }.releases()
        entries[artistId] = Entry(releases, clock())
        return releases
    }

    companion object {
        const val MAX_AGE_MS = 30 * 60_000L

        /** Artist pages requested at once; a few, so following many artists does not flood the service. */
        const val PARALLELISM = 3
    }
}
