package app.plak.auto

import app.plak.catalog.collectPlaylistSongs
import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistItem
import app.plak.innertube.CatalogApi
import app.plak.innertube.CatalogItem
import app.plak.innertube.NetworkException
import app.plak.innertube.PlaylistItem
import app.plak.innertube.SearchFilter
import app.plak.innertube.Shelf
import app.plak.innertube.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import kotlin.coroutines.CoroutineContext

/** A catalog folder as loaded: what the car shows in it, in order. */
data class CatalogContent(
    val title: String,
    val subtitle: String?,
    val thumbnailUrl: String?,
    val entries: List<Entry>,
) {
    /** One child; [group] is the title it is shown under in the car (an artist's shelves), if any. */
    data class Entry(val item: CatalogItem, val group: String? = null)

    /** The songs among [entries], in order: what tapping one of them queues. */
    val songs: List<Song> = entries.mapNotNull { it.item as? Song }

    companion object {
        val EMPTY = CatalogContent("", null, null, emptyList())

        fun of(shelf: Shelf) = CatalogContent(shelf.title, null, coverOf(shelf), shelf.items.map { Entry(it) })

        /**
         * The thumbnail of the first item of [shelf] the car can show. An item whose picture is on
         * a host the artwork provider refuses would leave the shelf without one; the next item's
         * cover is taken instead.
         */
        fun coverOf(shelf: Shelf): String? =
            shelf.items.firstNotNullOfOrNull { item -> thumbnailOf(item)?.takeIf { ArtworkUris.isAllowed(it) } }

        fun thumbnailOf(item: CatalogItem): String? = when (item) {
            is Song -> item.thumbnailUrl
            is AlbumItem -> item.thumbnailUrl
            is ArtistItem -> item.thumbnailUrl
            is PlaylistItem -> item.thumbnailUrl
        }
    }
}

/**
 * The catalog requests the car makes, shaped for the car; an interface so the logic using it can
 * be tested with fakes. Every function throws an [IOException] when the catalog cannot be read,
 * [CatalogTimeoutException] when it takes longer than the car should wait. Items the car could
 * not address again (an id of an unexpected shape) are left out.
 */
interface CarCatalog {
    /**
     * The shelves of the home page: the first page, followed by more pages while there are fewer
     * than [MIN_HOME_SHELVES] (at most [MAX_HOME_REQUESTS] requests). A later page that fails or
     * comes too late is left out; only the first page's failure fails the call.
     */
    suspend fun homeShelves(): List<Shelf>

    suspend fun album(browseId: String): CatalogContent

    /** Every item of every shelf of the artist's page, in page order, grouped under the shelf titles. */
    suspend fun artist(browseId: String): CatalogContent

    /** A service playlist with its songs: the first page and the next ones up to [PLAYLIST_SONG_LIMIT]. */
    suspend fun playlist(playlistId: String): CatalogContent

    /** The first page of search results of one kind. */
    suspend fun search(query: String, filter: SearchFilter): List<CatalogItem>

    companion object {
        /** The home page's first page has about three shelves; more are loaded until there are this many. */
        const val MIN_HOME_SHELVES = 8

        /** The home page's first page and at most two more. */
        const val MAX_HOME_REQUESTS = 3

        /** The most songs the car shows (and queues) of one service playlist. */
        const val PLAYLIST_SONG_LIMIT = 500

        /** A folder that takes longer than this to load fails; the car shows "no connection". */
        const val TIMEOUT_MS = 15_000L

        /** True if the car can address [item] again after a process restart. */
        fun isUsable(item: CatalogItem): Boolean = when (item) {
            is Song -> BrowseId.isVideoId(item.videoId)
            is AlbumItem -> BrowseId.isCatalogId(item.browseId)
            is ArtistItem -> BrowseId.isCatalogId(item.browseId)
            is PlaylistItem -> BrowseId.isCatalogId(item.playlistId)
        }

        /**
         * The car's catalog over [api]. Requests run in [ioContext]; each call gives up after
         * [timeoutMs]. [log] gets short notes without titles, ids or tokens.
         */
        fun of(
            api: CatalogApi,
            ioContext: CoroutineContext = Dispatchers.IO,
            timeoutMs: Long = TIMEOUT_MS,
            log: (String) -> Unit = {},
        ): CarCatalog = object : CarCatalog {
            override suspend fun homeShelves(): List<Shelf> = withContext(ioContext) {
                val shelves = ArrayList<Shelf>()
                var firstLoaded = false
                val finished = withTimeoutOrNull(timeoutMs) {
                    val first = api.home()
                    shelves += first.shelves.mapNotNull(::usable)
                    firstLoaded = true
                    var next = first.continuation
                    var requests = 1
                    while (shelves.size < MIN_HOME_SHELVES && next != null && requests < MAX_HOME_REQUESTS) {
                        requests++
                        val page = try {
                            api.homeContinuation(next)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            log("home continuation failed, showing ${shelves.size} shelves: ${e.javaClass.simpleName}")
                            break
                        }
                        shelves += page.shelves.mapNotNull(::usable)
                        next = page.continuation
                    }
                    true
                }
                if (finished == null) {
                    if (!firstLoaded) throw CatalogTimeoutException()
                    log("home continuation timed out, showing ${shelves.size} shelves")
                }
                shelves
            }

            override suspend fun album(browseId: String): CatalogContent = call {
                val page = api.album(browseId)
                CatalogContent(page.title, page.artists.ifEmpty { null }, page.thumbnailUrl, page.songs.filter(::isUsable).map { CatalogContent.Entry(it) })
            }

            override suspend fun artist(browseId: String): CatalogContent = call {
                val page = api.artist(browseId)
                val entries = page.shelves.flatMap { shelf ->
                    shelf.items.filter(::isUsable).map { CatalogContent.Entry(it, group = shelf.title) }
                }
                CatalogContent(page.name, page.subtitle, page.thumbnailUrl, entries)
            }

            override suspend fun playlist(playlistId: String): CatalogContent = call {
                val page = api.playlist(playlistId)
                val collected = collectPlaylistSongs(api, page.songs, page.continuation, PLAYLIST_SONG_LIMIT)
                if (collected.truncated) log("service playlist cut at $PLAYLIST_SONG_LIMIT songs")
                val songs = collected.songs.filter(::isUsable)
                // An album's own audio playlist comes without a header: name it after the album.
                CatalogContent(
                    title = page.title.ifEmpty { songs.firstOrNull()?.album.orEmpty() },
                    subtitle = page.owner,
                    thumbnailUrl = page.thumbnailUrl ?: songs.firstOrNull()?.thumbnailUrl,
                    entries = songs.map { CatalogContent.Entry(it) },
                )
            }

            override suspend fun search(query: String, filter: SearchFilter): List<CatalogItem> =
                call { api.search(query, filter).items.filter(::isUsable) }

            private fun usable(shelf: Shelf): Shelf? =
                shelf.copy(items = shelf.items.filter(::isUsable)).takeIf { it.items.isNotEmpty() }

            private suspend fun <T : Any> call(block: suspend () -> T): T =
                withContext(ioContext) { withTimeoutOrNull(timeoutMs) { block() } } ?: throw CatalogTimeoutException()
        }
    }
}

/** A catalog request took longer than the car should wait; treated like a network failure. */
class CatalogTimeoutException : IOException("Catalog request timed out")

/** How a failed catalog load is shown in the car. */
enum class LoadFailure {
    /** "No internet connection": the service could not be reached in time. */
    NO_CONNECTION,

    /** Anything else, for example an error status or an answer that could not be understood. */
    FAILED,
    ;

    companion object {
        fun of(error: Throwable): LoadFailure = when (error) {
            is NetworkException -> if (error.httpCode == null) NO_CONNECTION else FAILED
            is CatalogTimeoutException, is SearchTimeoutException -> NO_CONNECTION
            else -> FAILED
        }
    }
}
