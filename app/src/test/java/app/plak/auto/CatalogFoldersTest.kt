package app.plak.auto

import app.plak.innertube.NetworkException
import app.plak.innertube.Shelf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CatalogFoldersTest {
    private val catalog = FakeCarCatalog()
    private var now = 0L
    private val notes = mutableListOf<String>()
    private val folders = CatalogFolders(catalog, unconfinedScope(), clock = { now }, maxEntries = 3, log = { notes += it })

    private val album = BrowseId.Album("MPREb_a")

    init {
        catalog.albums["MPREb_a"] = songsContent("A", 1, 2, 3)
        catalog.albums["MPREb_b"] = songsContent("B", 4)
        catalog.albums["MPREb_c"] = songsContent("C", 5)
        catalog.albums["MPREb_d"] = songsContent("D", 6)
        catalog.artists["UCx"] = songsContent("Singer", 7)
        catalog.playlists["PLx"] = songsContent("Mix", 8, 9)
        catalog.home = { listOf(Shelf("One", listOf(testSong(1), albumItem(1), testSong(2))), Shelf("Two", listOf(artistItem(1)))) }
    }

    private fun content(folder: BrowseId.CatalogFolder) = runBlocking { folders.content(folder) }

    private fun shelves(refresh: Boolean = false) = runBlocking { folders.shelves(refresh) }.map { it.title }

    @Test
    fun aFolderIsLoadedOnceForSubscribingPagingAndTapping() {
        val first = content(album)
        assertEquals("A", first.title)
        assertSame(first, content(album))
        assertEquals((1..3).map(::testSong), runBlocking { folders.songsOf(album) })
        assertEquals(listOf("album"), catalog.calls)
        assertEquals("Singer", content(BrowseId.Artist("UCx")).title)
        assertEquals(2, content(BrowseId.ServicePlaylist("PLx")).songs.size)
        assertEquals(listOf("album", "artist", "playlist"), catalog.calls)
    }

    @Test
    fun aFolderOlderThanTheAgeLimitIsLoadedAgain() {
        content(album)
        now += CatalogFolders.MAX_AGE_MS
        content(album)
        assertEquals(1, catalog.calls.size)
        now += 1
        catalog.albums["MPREb_a"] = songsContent("A, remastered", 1)
        assertEquals("A, remastered", content(album).title)
        assertEquals(2, catalog.calls.size)
    }

    @Test
    fun aFailedLoadIsNotKept() {
        catalog.error = NetworkException("offline")
        try {
            content(album)
            fail("expected a failure")
        } catch (_: NetworkException) {
            // expected
        }
        catalog.error = null
        assertEquals("A", content(album).title)
        assertEquals(2, catalog.calls.size)
    }

    @Test
    fun requestsForAFolderThatIsStillLoadingShareTheLoad() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        catalog.gate = gate
        val a = async(start = CoroutineStart.UNDISPATCHED) { folders.content(album) }
        val b = async(start = CoroutineStart.UNDISPATCHED) { folders.content(album) }
        val c = async(start = CoroutineStart.UNDISPATCHED) { folders.songsOf(album) }
        gate.complete(Unit)
        assertSame(a.await(), b.await())
        assertEquals(3, c.await().size)
        assertEquals(listOf("album"), catalog.calls)
    }

    @Test
    fun theLeastRecentlyUsedFolderIsDroppedFirst() {
        content(album)
        content(BrowseId.Album("MPREb_b"))
        content(BrowseId.Album("MPREb_c"))
        // Used again: now the most recent.
        content(album)
        content(BrowseId.Album("MPREb_d"))
        assertEquals(4, catalog.calls.size)
        content(album)
        assertEquals(4, catalog.calls.size)
        content(BrowseId.Album("MPREb_b"))
        assertEquals(5, catalog.calls.size)
    }

    @Test
    fun shelvesAreAnsweredFromTheHomePageInMemory() {
        assertEquals(listOf("One", "Two"), shelves())
        val shelf = content(BrowseId.HomeShelf(0))
        assertEquals("One", shelf.title)
        assertEquals(3, shelf.entries.size)
        // The songs of a mixed shelf, without its album.
        assertEquals(listOf(testSong(1), testSong(2)), shelf.songs)
        assertEquals("Two", content(BrowseId.HomeShelf(1)).title)
        assertEquals(listOf("home"), catalog.calls)
    }

    @Test
    fun aShelfCoverSkipsItemsWhoseThumbnailTheCarCannotShow() {
        val foreign = playlistItem(1).copy(thumbnailUrl = "https://example.com/mix.jpg")
        assertEquals(albumItem(2).thumbnailUrl, CatalogContent.of(Shelf("S", listOf(foreign, albumItem(2)))).thumbnailUrl)
        assertEquals(null, CatalogContent.of(Shelf("S", listOf(foreign))).thumbnailUrl)
        assertEquals(testSong(1).thumbnailUrl, CatalogContent.of(Shelf("S", listOf(testSong(1), albumItem(2)))).thumbnailUrl)
    }

    @Test
    fun aShelfPastTheEndIsEmpty() {
        assertEquals(CatalogContent.EMPTY, content(BrowseId.HomeShelf(2)))
        assertEquals(emptyList<Any>(), runBlocking { folders.songsOf(BrowseId.HomeShelf(5)) })
    }

    @Test
    fun withoutAHomePageInMemoryAShelfLoadsANewOne() {
        // As after a process restart: the shelf is answered from whatever the home page is now.
        assertEquals("Two", content(BrowseId.HomeShelf(1)).title)
        assertEquals(listOf("home"), catalog.calls)
    }

    @Test
    fun onlyTheExploreTabRefreshesTheHomePageAndOnlyWhenItIsOld() {
        shelves(refresh = true)
        catalog.home = { listOf(Shelf("New", listOf(testSong(5)))) }
        now += CatalogFolders.HOME_MAX_AGE_MS
        assertEquals(listOf("One", "Two"), shelves(refresh = true))
        now += 1
        // A shelf, or a later page of the tab, keeps the page the car shows.
        assertEquals(listOf("One", "Two"), shelves(refresh = false))
        assertEquals("Two", content(BrowseId.HomeShelf(1)).title)
        assertEquals(1, catalog.calls.size)
        assertEquals(listOf("New"), shelves(refresh = true))
        assertEquals("New", content(BrowseId.HomeShelf(0)).title)
        assertEquals(CatalogContent.EMPTY, content(BrowseId.HomeShelf(1)))
        assertEquals(2, catalog.calls.size)
    }

    @Test
    fun aFailedRefreshKeepsThePreviousHomePage() {
        shelves()
        now += CatalogFolders.HOME_MAX_AGE_MS + 1
        catalog.error = NetworkException("offline")
        assertEquals(listOf("One", "Two"), shelves(refresh = true))
        assertTrue(notes.single().startsWith("home page refresh failed"))
        assertTrue(notes.single().endsWith("NetworkException"))
        // Tried again on the next visit.
        catalog.error = null
        catalog.home = { listOf(Shelf("New", listOf(testSong(5)))) }
        assertEquals(listOf("New"), shelves(refresh = true))
    }

    @Test
    fun withoutAnyHomePageAFailureIsAnErrorAndIsTriedAgain() {
        catalog.error = NetworkException("offline")
        for (attempt in 1..2) {
            try {
                shelves(refresh = true)
                fail("expected a failure")
            } catch (_: NetworkException) {
                // expected
            }
        }
        try {
            content(BrowseId.HomeShelf(0))
            fail("expected a failure")
        } catch (_: NetworkException) {
            // expected
        }
        catalog.error = null
        assertEquals(listOf("One", "Two"), shelves())
        assertEquals(4, catalog.calls.size)
    }

    @Test
    fun concurrentHomeRequestsShareOneLoad() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        catalog.gate = gate
        val tab = async(start = CoroutineStart.UNDISPATCHED) { folders.shelves(refresh = true) }
        val shelf = async(start = CoroutineStart.UNDISPATCHED) { folders.content(BrowseId.HomeShelf(1)) }
        gate.complete(Unit)
        assertEquals(2, tab.await().size)
        assertEquals("Two", shelf.await().title)
        assertEquals(listOf("home"), catalog.calls)
    }
}
