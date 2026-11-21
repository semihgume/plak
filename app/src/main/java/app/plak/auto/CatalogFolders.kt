package app.plak.auto

import app.plak.innertube.Shelf
import app.plak.innertube.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async

/**
 * The catalog folders of the car's browse tree, kept in memory for a while. The car reads a
 * folder itself when it subscribes to it, then its children in pages, and asks again when a song
 * in it is tapped; all of that is answered from one load, so paging is consistent and what a
 * folder shows is what gets queued. A folder is loaded again once it is older than [maxAgeMs]; at
 * most [maxEntries] folders are kept (the least recently used go first). A load that fails is
 * not kept: the next request tries again. Requests for a folder that is still loading share
 * that load.
 *
 * The home page cannot be loaded again by an id (it changes from one request to the next), so the
 * last one stays in memory for as long as the process lives and every shelf is answered from it.
 * Only the Explore tab itself loads it anew ([shelves] with `refresh`), once it is older than
 * [homeMaxAgeMs]; if that fails, the previous one is kept. When there is none (after a process
 * restart) a shelf is answered from a newly loaded home page.
 *
 * Main thread only (the thread [scope] runs on).
 */
class CatalogFolders(
    private val catalog: CarCatalog,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val maxAgeMs: Long = MAX_AGE_MS,
    private val maxEntries: Int = MAX_ENTRIES,
    private val homeMaxAgeMs: Long = HOME_MAX_AGE_MS,
    /** Gets short notes without titles, ids or tokens. */
    private val log: (String) -> Unit = {},
) {
    private class Home(val shelves: List<Shelf>, val loadedAt: Long)

    private class Entry(val content: Deferred<CatalogContent>, val startedAt: Long)

    private var home: Home? = null
    private var homeLoad: Deferred<Home>? = null

    /** In access order, so the least recently used folder is first. */
    private val entries = LinkedHashMap<BrowseId.CatalogFolder, Entry>(16, 0.75f, true)

    /**
     * The shelves of the home page: the one in memory, loaded if there is none. With [refresh] (the
     * Explore tab's first page) a home page older than [homeMaxAgeMs] is replaced by a new one.
     */
    suspend fun shelves(refresh: Boolean = false): List<Shelf> {
        val current = home ?: return loadHome().await().shelves
        if (!refresh || clock() - current.loadedAt <= homeMaxAgeMs) return current.shelves
        return try {
            loadHome().await().shelves
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("home page refresh failed, kept the previous one: ${e.javaClass.simpleName}")
            current.shelves
        }
    }

    /**
     * What [folder] shows. A shelf index past the end of the home page is an empty folder: the
     * page in memory may be newer than the one the car still shows.
     */
    suspend fun content(folder: BrowseId.CatalogFolder): CatalogContent = when (folder) {
        is BrowseId.HomeShelf -> shelves().getOrNull(folder.index)?.let(CatalogContent::of) ?: CatalogContent.EMPTY
        is BrowseId.Album, is BrowseId.Artist, is BrowseId.ServicePlaylist -> cached(folder).await()
    }

    /** The songs of [folder] in the order it shows them. */
    suspend fun songsOf(folder: BrowseId.CatalogFolder): List<Song> = content(folder).songs

    private fun loadHome(): Deferred<Home> {
        homeLoad?.takeIf { !it.isCompleted }?.let { return it }
        val load = scope.async(start = CoroutineStart.LAZY) {
            Home(catalog.homeShelves(), clock()).also { home = it }
        }
        homeLoad = load
        load.start()
        return load
    }

    private fun cached(folder: BrowseId.CatalogFolder): Deferred<CatalogContent> {
        val now = clock()
        entries.entries.removeAll { (_, e) -> now - e.startedAt > maxAgeMs }
        entries[folder]?.let { return it.content }
        lateinit var entry: Entry
        val content = scope.async(start = CoroutineStart.LAZY) {
            try {
                load(folder)
            } catch (e: Throwable) {
                if (entries[folder] === entry) entries.remove(folder)
                throw e
            }
        }
        entry = Entry(content, now)
        entries[folder] = entry
        while (entries.size > maxEntries) entries.remove(entries.keys.first())
        content.start()
        return content
    }

    private suspend fun load(folder: BrowseId.CatalogFolder): CatalogContent = when (folder) {
        is BrowseId.Album -> catalog.album(folder.browseId)
        is BrowseId.Artist -> catalog.artist(folder.browseId)
        is BrowseId.ServicePlaylist -> catalog.playlist(folder.playlistId)
        is BrowseId.HomeShelf -> error("Shelves come from the home page")
    }

    companion object {
        const val MAX_AGE_MS = 10 * 60_000L
        const val MAX_ENTRIES = 12

        /** The Explore tab shows a new home page when the one in memory is older than this. */
        const val HOME_MAX_AGE_MS = 30 * 60_000L
    }
}
