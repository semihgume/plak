package app.plak.auto

import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistItem
import app.plak.innertube.CatalogItem
import app.plak.innertube.PlaylistItem
import app.plak.innertube.SearchFilter
import app.plak.innertube.Shelf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

internal fun albumItem(n: Int) = AlbumItem("MPREb_album$n", "Album $n", "Artist $n", "2020", "Album", "https://i.ytimg.com/vi/a$n/hq.jpg")

internal fun artistItem(n: Int) = ArtistItem("UCartist$n", "Artist $n", "$n listeners", "https://lh3.googleusercontent.com/a$n=w120-h120")

internal fun playlistItem(n: Int) = PlaylistItem("RDCLAK5uy_list$n", "Mix $n", "Plak", "https://i.ytimg.com/vi/p$n/hq.jpg")

internal fun songsContent(title: String, vararg songs: Int) =
    CatalogContent(title, "Artist", "https://i.ytimg.com/vi/c/hq.jpg", songs.map { CatalogContent.Entry(testSong(it)) })

/** Runs launched coroutines on the calling thread up to their first real suspension. */
internal fun unconfinedScope() = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

/**
 * A [CarCatalog] whose answers the test sets. Calls are recorded; [gate], when set, holds every
 * load open until it is completed; [error], when set, fails every load.
 */
internal class FakeCarCatalog : CarCatalog {
    var home: () -> List<Shelf> = { emptyList() }
    val albums = mutableMapOf<String, CatalogContent>()
    val artists = mutableMapOf<String, CatalogContent>()
    val playlists = mutableMapOf<String, CatalogContent>()
    var searchResults: (String, SearchFilter) -> List<CatalogItem> = { _, _ -> emptyList() }
    var error: Exception? = null
    var gate: CompletableDeferred<Unit>? = null
    val calls = mutableListOf<String>()

    private suspend fun <T> answer(call: String, value: () -> T): T {
        calls += call
        gate?.await()
        error?.let { throw it }
        return value()
    }

    override suspend fun homeShelves() = answer("home") { home() }
    override suspend fun album(browseId: String) = answer("album") { albums.getValue(browseId) }
    override suspend fun artist(browseId: String) = answer("artist") { artists.getValue(browseId) }
    override suspend fun playlist(playlistId: String) = answer("playlist") { playlists.getValue(playlistId) }
    override suspend fun search(query: String, filter: SearchFilter): List<CatalogItem> =
        answer("search ${filter.name}") { searchResults(query, filter) }
}
