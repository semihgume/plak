package app.plak.auto

import app.plak.innertube.AlbumItem
import app.plak.innertube.AlbumPage
import app.plak.innertube.ArtistItem
import app.plak.innertube.ArtistPage
import app.plak.innertube.CatalogApi
import app.plak.innertube.HomePage
import app.plak.innertube.NetworkException
import app.plak.innertube.ParseException
import app.plak.innertube.PlaylistItem
import app.plak.innertube.PlaylistPage
import app.plak.innertube.SearchFilter
import app.plak.innertube.SearchPage
import app.plak.innertube.SearchSuggestions
import app.plak.innertube.Shelf
import app.plak.innertube.ShelfMore
import app.plak.innertube.Song
import app.plak.innertube.SongsPage
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import kotlin.coroutines.EmptyCoroutineContext

class CarCatalogTest {
    private val api = FakeCatalogApi()
    private val notes = mutableListOf<String>()

    /** On the test's own dispatcher, so timeouts run on virtual time. */
    private val catalog = CarCatalog.of(api, ioContext = EmptyCoroutineContext, timeoutMs = 15_000L, log = { notes += it })

    private fun shelves(count: Int, from: Int = 0) = (from until from + count).map { Shelf("S$it", listOf(testSong(it))) }

    private suspend fun expectFailure(block: suspend () -> Unit): Exception {
        try {
            block()
        } catch (e: Exception) {
            return e
        }
        fail("expected a failure")
        error("unreachable")
    }

    // --- home page ---

    @Test
    fun theHomePageIsExtendedWhileItHasFewShelvesWithAtMostThreeRequests() = runTest {
        api.home = { HomePage(shelves(3), "c1") }
        api.homeMore = { c ->
            when (c) {
                "c1" -> HomePage(shelves(3, from = 3), "c2")
                "c2" -> HomePage(shelves(3, from = 6), "c3")
                else -> error("a fourth request: $c")
            }
        }
        assertEquals((0 until 9).map { "S$it" }, catalog.homeShelves().map { it.title })
        assertEquals(listOf("home", "home:c1", "home:c2"), api.calls)
    }

    @Test
    fun theHomePageIsNotExtendedWhenItHasEnoughShelvesOrNoMore() = runTest {
        api.home = { HomePage(shelves(CarCatalog.MIN_HOME_SHELVES), "c1") }
        assertEquals(CarCatalog.MIN_HOME_SHELVES, catalog.homeShelves().size)
        api.home = { HomePage(shelves(2), null) }
        assertEquals(2, catalog.homeShelves().size)
        api.home = { HomePage(shelves(3), "c1") }
        api.homeMore = { HomePage(shelves(6, from = 3), "c2") }
        assertEquals(9, catalog.homeShelves().size)
        assertEquals(listOf("home", "home", "home", "home:c1"), api.calls)
    }

    @Test
    fun aFailedOrLateContinuationKeepsTheShelvesAlreadyLoaded() = runTest {
        api.home = { HomePage(shelves(3), "c1") }
        api.homeMore = { throw NetworkException("offline") }
        assertEquals(3, catalog.homeShelves().size)
        assertEquals("home continuation failed, showing 3 shelves: NetworkException", notes.single())
        notes.clear()
        api.homeMore = {
            delay(60_000)
            HomePage(shelves(3, from = 3), null)
        }
        assertEquals(3, catalog.homeShelves().size)
        assertEquals("home continuation timed out, showing 3 shelves", notes.single())
        assertEquals(15_000L, testScheduler.currentTime)
    }

    @Test
    fun aFailedOrLateFirstPageFailsTheHomePage() = runTest {
        api.home = { throw NetworkException("offline") }
        assertTrue(expectFailure { catalog.homeShelves() } is NetworkException)
        api.home = {
            delay(60_000)
            HomePage(shelves(3), null)
        }
        val late = expectFailure { catalog.homeShelves() }
        assertTrue(late is CatalogTimeoutException)
        assertEquals(LoadFailure.NO_CONNECTION, LoadFailure.of(late))
    }

    @Test
    fun itemsTheCarCannotAddressAreLeftOutAndEmptyShelvesDropped() = runTest {
        api.home = {
            HomePage(
                listOf(
                    Shelf("Mixed", listOf(testSong(1), testSong(2).copy(videoId = "short"), AlbumItem("bad id", "A", "", null, null, null), albumItem(1))),
                    Shelf("Broken", listOf(ArtistItem("UC/x", "B", null, null), PlaylistItem("", "C", null, null))),
                    Shelf("Fine", listOf(artistItem(1), playlistItem(1))),
                ),
                null,
            )
        }
        val home = catalog.homeShelves()
        assertEquals(listOf("Mixed", "Fine"), home.map { it.title })
        assertEquals(listOf(testSong(1), albumItem(1)), home[0].items)
    }

    // --- folders ---

    @Test
    fun anAlbumListsItsSongs() = runTest {
        api.album = { id -> AlbumPage(id, "Big Album", "Band", "UCband", "Album", "2020", null, null, "https://i.ytimg.com/vi/x/hq.jpg", listOf(testSong(1), testSong(2))) }
        val album = catalog.album("MPREb_x")
        assertEquals("Big Album", album.title)
        assertEquals("Band", album.subtitle)
        assertEquals(listOf(testSong(1), testSong(2)), album.songs)
        assertEquals(listOf("album:MPREb_x"), api.calls)
    }

    @Test
    fun anArtistListsEveryShelfInOrderUnderItsTitle() = runTest {
        api.artist = { id ->
            ArtistPage(
                id, "Singer", "1M", null, null,
                listOf(
                    Shelf("Top songs", listOf(testSong(1), testSong(2)), more = ShelfMore.Playlist("OLAK5uy_x", "p")),
                    Shelf("Albums", listOf(albumItem(1)), more = ShelfMore.Albums("MPADx", "p")),
                    Shelf("Fans might also like", listOf(artistItem(2))),
                ),
            )
        }
        val artist = catalog.artist("UCx")
        assertEquals("Singer", artist.title)
        assertEquals(
            listOf(
                CatalogContent.Entry(testSong(1), "Top songs"),
                CatalogContent.Entry(testSong(2), "Top songs"),
                CatalogContent.Entry(albumItem(1), "Albums"),
                CatalogContent.Entry(artistItem(2), "Fans might also like"),
            ),
            artist.entries,
        )
        // "Show all" behind a shelf is not offered: the artist page is the only request.
        assertEquals(listOf("artist:UCx"), api.calls)
    }

    @Test
    fun aServicePlaylistIsReadUpToTheCarLimit() = runTest {
        var next = 100
        api.playlist = { id -> playlistPage(id, (1..100).map(::testSong), "c") }
        api.playlistMore = {
            val page = (next + 1..next + 100).map(::testSong)
            next += 100
            SongsPage(page, 0, "c")
        }
        val playlist = catalog.playlist("PLx")
        assertEquals(CarCatalog.PLAYLIST_SONG_LIMIT, playlist.songs.size)
        assertEquals((1..CarCatalog.PLAYLIST_SONG_LIMIT).map(::testSong), playlist.songs)
        // The first page and four more; nothing past the limit is loaded.
        assertEquals(5, api.calls.size)
        assertEquals("service playlist cut at 500 songs", notes.single())
        assertEquals("Mix", playlist.title)
    }

    @Test
    fun anUntitledPlaylistIsNamedAfterItsAlbum() = runTest {
        api.playlist = { id -> playlistPage(id, listOf(testSong(1)), null, title = "") }
        val playlist = catalog.playlist("OLAK5uy_x")
        assertEquals("Album 1", playlist.title)
        assertEquals(testSong(1).thumbnailUrl, playlist.thumbnailUrl)
        assertEquals(listOf("playlist:OLAK5uy_x"), api.calls)
        assertTrue(notes.isEmpty())
    }

    @Test
    fun aPlaylistWhoseLaterPageFailsFailsAsAWhole() = runTest {
        api.playlist = { id -> playlistPage(id, (1..100).map(::testSong), "c") }
        api.playlistMore = { throw NetworkException("offline") }
        assertTrue(expectFailure { catalog.playlist("PLx") } is NetworkException)
    }

    @Test
    fun aFolderThatTakesTooLongFails() = runTest {
        api.album = {
            delay(20_000)
            error("too late")
        }
        assertTrue(expectFailure { catalog.album("MPREb_x") } is CatalogTimeoutException)
        assertEquals(15_000L, testScheduler.currentTime)
    }

    @Test
    fun searchReturnsTheUsableItemsOfOneKind() = runTest {
        api.search = { _, filter ->
            assertEquals(SearchFilter.ALBUMS, filter)
            SearchPage(listOf(albumItem(1), AlbumItem("", "x", "", null, null, null), albumItem(2)), "more")
        }
        assertEquals(listOf(albumItem(1), albumItem(2)), catalog.search("q", SearchFilter.ALBUMS))
    }

    @Test
    fun failuresAreShownAsNoConnectionOnlyWhenTheServiceWasNotReached() {
        assertEquals(LoadFailure.NO_CONNECTION, LoadFailure.of(NetworkException("offline")))
        assertEquals(LoadFailure.NO_CONNECTION, LoadFailure.of(CatalogTimeoutException()))
        assertEquals(LoadFailure.NO_CONNECTION, LoadFailure.of(SearchTimeoutException()))
        // The service answered, with an error status.
        assertEquals(LoadFailure.FAILED, LoadFailure.of(NetworkException("HTTP 500", httpCode = 500)))
        assertEquals(LoadFailure.FAILED, LoadFailure.of(ParseException("odd answer")))
        assertEquals(LoadFailure.FAILED, LoadFailure.of(IOException("disk")))
        assertEquals(LoadFailure.FAILED, LoadFailure.of(IllegalStateException("bug")))
    }

    private fun playlistPage(id: String, songs: List<Song>, continuation: String?, title: String = "Mix") =
        PlaylistPage(id, title, "Owner", null, null, null, songs, 0, continuation)
}

/** A [CatalogApi] whose answers the test sets; calls are recorded with their argument. */
internal class FakeCatalogApi : CatalogApi {
    var home: suspend () -> HomePage = { error("home not set") }
    var homeMore: suspend (String) -> HomePage = { error("home continuation not set") }
    var album: suspend (String) -> AlbumPage = { error("album not set") }
    var artist: suspend (String) -> ArtistPage = { error("artist not set") }
    var playlist: suspend (String) -> PlaylistPage = { error("playlist not set") }
    var playlistMore: suspend (String) -> SongsPage = { error("playlist continuation not set") }
    var search: suspend (String, SearchFilter) -> SearchPage = { _, _ -> error("search not set") }
    val calls = mutableListOf<String>()

    override suspend fun search(query: String, filter: SearchFilter): SearchPage = search.invoke(query, filter).also { calls += "search" }
    override suspend fun searchContinuation(continuation: String): SearchPage = error("unused")
    override suspend fun searchSuggestions(input: String): SearchSuggestions = error("unused")
    override suspend fun artistAlbums(more: ShelfMore.Albums): List<AlbumItem> = error("unused")

    override suspend fun album(browseId: String): AlbumPage {
        calls += "album:$browseId"
        return album.invoke(browseId)
    }

    override suspend fun artist(browseId: String): ArtistPage {
        calls += "artist:$browseId"
        return artist.invoke(browseId)
    }

    override suspend fun playlist(playlistId: String, params: String?): PlaylistPage {
        calls += "playlist:$playlistId"
        return playlist.invoke(playlistId)
    }

    override suspend fun playlistContinuation(continuation: String): SongsPage {
        calls += "playlist:$continuation"
        return playlistMore(continuation)
    }

    override suspend fun home(): HomePage {
        calls += "home"
        return home.invoke()
    }

    override suspend fun homeContinuation(continuation: String): HomePage {
        calls += "home:$continuation"
        return homeMore(continuation)
    }

    override suspend fun moodsAndGenres(): app.plak.innertube.MoodsPage = error("unused")
    override suspend fun moodCategory(params: String): app.plak.innertube.ShelvesPage = error("unused")
    override suspend fun charts(): app.plak.innertube.ShelvesPage = error("unused")
    override suspend fun newReleases(): app.plak.innertube.ShelvesPage = error("unused")
    override suspend fun cardGrid(more: ShelfMore.Grid): List<app.plak.innertube.CatalogItem> = error("unused")
}
