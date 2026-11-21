package app.plak.ui

import app.plak.innertube.AlbumItem
import app.plak.innertube.AlbumPage
import app.plak.innertube.ArtistPage
import app.plak.innertube.CatalogApi
import app.plak.innertube.HomePage
import app.plak.innertube.PlaylistPage
import app.plak.innertube.SearchFilter
import app.plak.innertube.SearchPage
import app.plak.innertube.SearchSuggestions
import app.plak.innertube.Shelf
import app.plak.innertube.ShelfMore
import app.plak.innertube.Song
import app.plak.innertube.SongsPage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * A [CatalogApi] whose answers the test sets. Each handler can suspend (on a
 * `CompletableDeferred`) to hold a request open. Calls are counted per function.
 */
internal class FakeCatalog : CatalogApi {
    var albumHandler: suspend (String) -> AlbumPage = { error("album not set") }
    var playlistHandler: suspend (String, String?) -> PlaylistPage = { _, _ -> error("playlist not set") }
    var continuationHandler: suspend (String) -> SongsPage = { error("continuation not set") }
    var homeHandler: suspend () -> HomePage = { error("home not set") }
    var homeContinuationHandler: suspend (String) -> HomePage = { error("home continuation not set") }

    val calls = mutableListOf<String>()

    override suspend fun search(query: String, filter: SearchFilter): SearchPage = error("unused")
    override suspend fun searchContinuation(continuation: String): SearchPage = error("unused")
    override suspend fun searchSuggestions(input: String): SearchSuggestions = error("unused")
    override suspend fun artist(browseId: String): ArtistPage = error("unused")
    override suspend fun artistAlbums(more: ShelfMore.Albums): List<AlbumItem> = error("unused")

    override suspend fun album(browseId: String): AlbumPage {
        calls += "album:$browseId"
        return albumHandler(browseId)
    }

    override suspend fun playlist(playlistId: String, params: String?): PlaylistPage {
        calls += "playlist:$playlistId:$params"
        return playlistHandler(playlistId, params)
    }

    override suspend fun playlistContinuation(continuation: String): SongsPage {
        calls += "continuation:$continuation"
        return continuationHandler(continuation)
    }

    override suspend fun home(): HomePage {
        calls += "home"
        return homeHandler()
    }

    override suspend fun homeContinuation(continuation: String): HomePage {
        calls += "home:$continuation"
        return homeContinuationHandler(continuation)
    }
}

/** Runs launched coroutines on the calling thread up to their first real suspension. */
internal fun testScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

internal fun catalogSong(n: Int) = Song(
    videoId = "v$n",
    title = "Song $n",
    artists = "Artist",
    album = null,
    durationText = "3:00",
    thumbnailUrl = null,
)

internal fun songs(range: IntRange) = range.map(::catalogSong)

internal fun playlistPage(songs: List<Song>, continuation: String?, unavailable: Int = 0, title: String = "Mix") =
    PlaylistPage(
        playlistId = "PL1",
        title = title,
        owner = "Owner",
        summary = null,
        description = null,
        thumbnailUrl = null,
        songs = songs,
        unavailableCount = unavailable,
        continuation = continuation,
    )

internal fun shelf(title: String, vararg items: app.plak.innertube.CatalogItem, more: ShelfMore? = null) =
    Shelf(title, items.toList(), more)
