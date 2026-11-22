package app.plak.ui

import app.plak.innertube.AlbumItem
import app.plak.innertube.AlbumPage
import app.plak.innertube.ArtistPage
import app.plak.innertube.CatalogApi
import app.plak.innertube.CatalogItem
import app.plak.innertube.HomePage
import app.plak.innertube.NetworkException
import app.plak.innertube.ParseException
import app.plak.innertube.PlaylistItem
import app.plak.innertube.PlaylistPage
import app.plak.innertube.SearchFilter
import app.plak.innertube.SearchPage
import app.plak.innertube.SearchSuggestions
import app.plak.innertube.ShelfMore
import app.plak.innertube.Song
import app.plak.innertube.SongsPage
import app.plak.search.SearchHistory
import app.plak.search.SearchHistoryStorage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val catalog = FakeCatalog()
    private val storage = MemoryStorage()
    private var historyEnabled = true
    private val history = SearchHistory(storage) { historyEnabled }
    private lateinit var vm: SearchViewModel

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        vm = SearchViewModel(catalog, history)
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun test(block: suspend TestScope.() -> Unit) = runTest(dispatcher) { block() }

    private fun SearchViewModel.tab(tab: SearchTab) = results.value!!.tab(tab)

    private fun SearchViewModel.items(tab: SearchTab) = (tab(tab) as TabState.Loaded).items

    @Test
    fun `only the selected tab loads, and a loaded tab is not requested again`() = test {
        catalog.pages[SearchFilter.SONGS to "q"] = { SearchPage(listOf(song("a")), null) }
        catalog.pages[SearchFilter.ALBUMS to "q"] = { SearchPage(listOf(album("x")), null) }
        vm.onQueryChange("q")
        vm.search()
        advanceUntilIdle()
        assertEquals(listOf(SearchFilter.SONGS to "q"), catalog.searches)
        assertEquals(TabState.NotLoaded, vm.tab(SearchTab.ALBUMS))
        assertEquals(listOf(song("a")), vm.items(SearchTab.SONGS))

        vm.selectTab(SearchTab.ALBUMS)
        assertEquals(TabState.Loading, vm.tab(SearchTab.ALBUMS))
        advanceUntilIdle()
        assertEquals(listOf(album("x")), vm.items(SearchTab.ALBUMS))

        vm.selectTab(SearchTab.SONGS)
        vm.selectTab(SearchTab.ALBUMS)
        advanceUntilIdle()
        assertEquals(2, catalog.searches.size)
        assertEquals(SearchTab.ALBUMS, vm.results.value!!.selectedTab)
    }

    @Test
    fun `a new search keeps the selected tab, resets the others and gets a new id`() = test {
        catalog.pages[SearchFilter.SONGS to "one"] = { SearchPage(listOf(song("a")), null) }
        catalog.pages[SearchFilter.ARTISTS to "one"] = { SearchPage(emptyList(), null) }
        catalog.pages[SearchFilter.ARTISTS to "two"] = { SearchPage(emptyList(), null) }
        vm.search("one")
        advanceUntilIdle()
        vm.selectTab(SearchTab.ARTISTS)
        advanceUntilIdle()
        val firstId = vm.results.value!!.id

        vm.search("two")
        advanceUntilIdle()
        val results = vm.results.value!!
        assertTrue(results.id != firstId)
        assertEquals("two", results.query)
        assertEquals("two", vm.query.value)
        assertEquals(SearchTab.ARTISTS, results.selectedTab)
        assertEquals(TabState.NotLoaded, results.tab(SearchTab.SONGS))
        assertEquals(TabState.Loaded(emptyList(), null, MoreState.NONE), results.tab(SearchTab.ARTISTS))
    }

    @Test
    fun `more pages load on request, repeats are dropped and the end is reported`() = test {
        catalog.pages[SearchFilter.SONGS to "q"] = { SearchPage(listOf(song("a"), song("b")), "c1") }
        val gate = CompletableDeferred<Unit>()
        catalog.continuations["c1"] = {
            gate.await()
            SearchPage(listOf(song("b"), song("c")), null)
        }
        vm.search("q")
        advanceUntilIdle()
        assertEquals(MoreState.AVAILABLE, (vm.tab(SearchTab.SONGS) as TabState.Loaded).more)

        vm.loadMore(SearchTab.SONGS)
        runCurrent()
        assertEquals(MoreState.LOADING, (vm.tab(SearchTab.SONGS) as TabState.Loaded).more)
        // Asking again while a page is on its way does nothing.
        vm.loadMore(SearchTab.SONGS)
        gate.complete(Unit)
        advanceUntilIdle()
        val loaded = vm.tab(SearchTab.SONGS) as TabState.Loaded
        assertEquals(listOf(song("a"), song("b"), song("c")), loaded.items)
        assertEquals(MoreState.NONE, loaded.more)

        // Nothing more to load: no further request.
        vm.loadMore(SearchTab.SONGS)
        advanceUntilIdle()
        assertEquals(listOf("c1"), catalog.continuationsAsked)
    }

    @Test
    fun `a page of repeats is followed by the next one at once`() = test {
        catalog.pages[SearchFilter.SONGS to "q"] = { SearchPage(listOf(song("a"), song("b")), "c1") }
        catalog.continuations["c1"] = { SearchPage(listOf(song("a"), song("b")), "c2") }
        catalog.continuations["c2"] = { SearchPage(listOf(song("d")), "c3") }
        vm.search("q")
        advanceUntilIdle()
        vm.loadMore(SearchTab.SONGS)
        advanceUntilIdle()
        val loaded = vm.tab(SearchTab.SONGS) as TabState.Loaded
        assertEquals(listOf(song("a"), song("b"), song("d")), loaded.items)
        assertEquals(MoreState.AVAILABLE, loaded.more)
        assertEquals(listOf("c1", "c2"), catalog.continuationsAsked)
    }

    @Test
    fun `a failed page can be retried`() = test {
        var fail = true
        catalog.pages[SearchFilter.SONGS to "q"] = { SearchPage(listOf(song("a")), "c1") }
        catalog.continuations["c1"] = {
            if (fail) throw NetworkException("offline") else SearchPage(listOf(song("b")), null)
        }
        vm.search("q")
        advanceUntilIdle()
        vm.loadMore(SearchTab.SONGS)
        advanceUntilIdle()
        val failed = vm.tab(SearchTab.SONGS) as TabState.Loaded
        assertEquals(MoreState.FAILED, failed.more)
        assertEquals(listOf(song("a")), failed.items)

        fail = false
        vm.loadMore(SearchTab.SONGS)
        advanceUntilIdle()
        assertEquals(listOf(song("a"), song("b")), vm.items(SearchTab.SONGS))
    }

    @Test
    fun `a failed tab shows the error and retries`() = test {
        var fail = true
        catalog.pages[SearchFilter.SONGS to "q"] = {
            if (fail) throw NetworkException("offline") else SearchPage(listOf(song("a")), null)
        }
        vm.search("q")
        advanceUntilIdle()
        assertEquals(TabState.Failed(SearchError(isNetwork = true, detail = "offline")), vm.tab(SearchTab.SONGS))

        fail = false
        vm.retry(SearchTab.SONGS)
        advanceUntilIdle()
        assertEquals(listOf(song("a")), vm.items(SearchTab.SONGS))
    }

    @Test
    fun `answers to an earlier search are discarded`() = test {
        val slow = CompletableDeferred<SearchPage>()
        catalog.pages[SearchFilter.SONGS to "old"] = { slow.await() }
        catalog.pages[SearchFilter.SONGS to "new"] = { SearchPage(listOf(song("n")), null) }
        vm.search("old")
        runCurrent()
        vm.search("new")
        advanceUntilIdle()
        slow.complete(SearchPage(listOf(song("o")), null))
        advanceUntilIdle()
        assertEquals("new", vm.results.value!!.query)
        assertEquals(listOf(song("n")), vm.items(SearchTab.SONGS))
    }

    @Test
    fun `the corrected query is passed on`() = test {
        catalog.pages[SearchFilter.SONGS to "beatls"] = { SearchPage(listOf(song("a")), null, correctedQuery = "beatles") }
        vm.search("beatls")
        advanceUntilIdle()
        assertEquals("beatles", (vm.tab(SearchTab.SONGS) as TabState.Loaded).correctedQuery)
    }

    @Test
    fun `featured playlists come first and community playlists follow when they are complete`() = test {
        catalog.pages[SearchFilter.FEATURED_PLAYLISTS to "q"] = { SearchPage(listOf(playlist("f1")), "fc") }
        catalog.pages[SearchFilter.COMMUNITY_PLAYLISTS to "q"] = { SearchPage(listOf(playlist("c1"), playlist("f1")), "cc") }
        catalog.continuations["fc"] = { SearchPage(listOf(playlist("f2")), null) }
        catalog.continuations["cc"] = { SearchPage(listOf(playlist("c2")), null) }
        vm.search("q")
        vm.selectTab(SearchTab.PLAYLISTS)
        advanceUntilIdle()
        // Both first pages were requested; only the featured ones show while they have more.
        assertTrue((SearchFilter.COMMUNITY_PLAYLISTS to "q") in catalog.searches)
        assertEquals(listOf(playlist("f1")), vm.items(SearchTab.PLAYLISTS))

        vm.loadMore(SearchTab.PLAYLISTS)
        advanceUntilIdle()
        assertEquals(listOf(playlist("f1"), playlist("f2"), playlist("c1")), vm.items(SearchTab.PLAYLISTS))
        assertEquals(MoreState.AVAILABLE, (vm.tab(SearchTab.PLAYLISTS) as TabState.Loaded).more)

        vm.loadMore(SearchTab.PLAYLISTS)
        advanceUntilIdle()
        val loaded = vm.tab(SearchTab.PLAYLISTS) as TabState.Loaded
        assertEquals(listOf(playlist("f1"), playlist("f2"), playlist("c1"), playlist("c2")), loaded.items)
        assertEquals(MoreState.NONE, loaded.more)
    }

    @Test
    fun `one failing playlist source does not hide the other`() = test {
        catalog.pages[SearchFilter.FEATURED_PLAYLISTS to "q"] = { throw ParseException("bad") }
        catalog.pages[SearchFilter.COMMUNITY_PLAYLISTS to "q"] = { SearchPage(listOf(playlist("c1")), null) }
        catalog.pages[SearchFilter.FEATURED_PLAYLISTS to "r"] = { SearchPage(listOf(playlist("f1")), null) }
        catalog.pages[SearchFilter.COMMUNITY_PLAYLISTS to "r"] = { throw NetworkException("offline") }
        vm.selectTab(SearchTab.PLAYLISTS)
        vm.search("q")
        advanceUntilIdle()
        assertEquals(SearchTab.SONGS, vm.results.value!!.selectedTab)
        vm.selectTab(SearchTab.PLAYLISTS)
        advanceUntilIdle()
        assertEquals(listOf(playlist("c1")), vm.items(SearchTab.PLAYLISTS))

        vm.search("r")
        advanceUntilIdle()
        val loaded = vm.tab(SearchTab.PLAYLISTS) as TabState.Loaded
        assertEquals(listOf(playlist("f1")), loaded.items)
        assertEquals(MoreState.NONE, loaded.more)
    }

    @Test
    fun `the playlists tab fails only when both sources fail`() = test {
        catalog.pages[SearchFilter.SONGS to "q"] = { SearchPage(emptyList(), null) }
        catalog.pages[SearchFilter.FEATURED_PLAYLISTS to "q"] = { throw ParseException("bad") }
        catalog.pages[SearchFilter.COMMUNITY_PLAYLISTS to "q"] = { throw NetworkException("offline") }
        vm.search("q")
        vm.selectTab(SearchTab.PLAYLISTS)
        advanceUntilIdle()
        assertEquals(TabState.Failed(SearchError(isNetwork = false, detail = "bad")), vm.tab(SearchTab.PLAYLISTS))
    }

    @Test
    fun `suggestions are requested after a pause in typing`() = test {
        catalog.suggestions["ab"] = { SearchSuggestions(listOf("abba", "ABBA", "abc"), listOf(album("x"))) }
        vm.onQueryChange("a")
        advanceTimeBy(SearchViewModel.SUGGESTION_DELAY_MS - 100)
        vm.onQueryChange("ab")
        advanceTimeBy(SearchViewModel.SUGGESTION_DELAY_MS - 1)
        runCurrent()
        assertTrue(catalog.suggestionsAsked.isEmpty())
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf("ab"), catalog.suggestionsAsked)
        assertEquals(SuggestionsUi("ab", listOf("abba", "abc"), listOf(album("x"))), vm.suggestions.value)

        // Focusing the field again with the same text asks nothing new.
        vm.onFieldFocused()
        advanceUntilIdle()
        assertEquals(listOf("ab"), catalog.suggestionsAsked)
    }

    @Test
    fun `a suggestion answer for text no longer in the field is dropped`() = test {
        val slow = CompletableDeferred<SearchSuggestions>()
        catalog.suggestions["ab"] = { slow.await() }
        vm.onQueryChange("ab")
        advanceTimeBy(SearchViewModel.SUGGESTION_DELAY_MS + 1)
        runCurrent()
        vm.onQueryChange("")
        slow.complete(SearchSuggestions(listOf("abba"), emptyList()))
        advanceUntilIdle()
        assertNull(vm.suggestions.value)
    }

    @Test
    fun `failed suggestions show nothing`() = test {
        catalog.suggestions["ab"] = { throw NetworkException("offline") }
        vm.onQueryChange("ab")
        advanceUntilIdle()
        assertEquals(SuggestionsUi("ab", emptyList(), emptyList()), vm.suggestions.value)
    }

    @Test
    fun `submitted searches go to the history unless it is off`() = test {
        catalog.pages[SearchFilter.SONGS to "one"] = { SearchPage(emptyList(), null) }
        catalog.pages[SearchFilter.SONGS to "Two"] = { SearchPage(emptyList(), null) }
        catalog.pages[SearchFilter.SONGS to "two"] = { SearchPage(emptyList(), null) }
        catalog.pages[SearchFilter.SONGS to "three"] = { SearchPage(emptyList(), null) }
        vm.onQueryChange("  one ")
        vm.search()
        vm.search("Two")
        vm.search("two")
        advanceUntilIdle()
        assertEquals(listOf("two", "one"), vm.history.value)
        assertEquals(listOf("two", "one"), storage.stored)

        historyEnabled = false
        vm.search("three")
        advanceUntilIdle()
        assertEquals(listOf("two", "one"), vm.history.value)

        vm.removeFromHistory("one")
        assertEquals(listOf("two"), vm.history.value)
        vm.clearHistory()
        assertEquals(emptyList<String>(), storage.stored)
    }

    @Test
    fun `a blank query is not searched`() = test {
        vm.onQueryChange("   ")
        vm.search()
        advanceUntilIdle()
        assertNull(vm.results.value)
        assertTrue(catalog.searches.isEmpty())
        assertTrue(vm.history.value.isEmpty())
    }

    @Test
    fun `a pasted link is returned to be opened, not searched, suggested or remembered`() = test {
        val pasted = "Gidiyorum - Sezen Aksu https://music.youtube.com/watch?v=5cLimFRY88U&si=x"
        vm.onQueryChange(pasted)
        advanceUntilIdle()
        assertTrue(catalog.suggestionsAsked.isEmpty())
        assertNull(vm.suggestions.value)

        assertEquals(app.plak.innertube.ServiceLink.SongLink("5cLimFRY88U"), vm.search())
        assertEquals(
            app.plak.innertube.ServiceLink.ArtistLink("UCNaGLJRPE3ohleIDM7RFtlQ"),
            vm.search("https://music.youtube.com/channel/UCNaGLJRPE3ohleIDM7RFtlQ"),
        )
        advanceUntilIdle()
        assertNull(vm.results.value)
        assertTrue(catalog.searches.isEmpty())
        assertTrue(vm.history.value.isEmpty())
    }

    @Test
    fun `a look-alike link is searched as text`() = test {
        val text = "https://music.youtube.com.evil.example/watch?v=5cLimFRY88U"
        catalog.pages[SearchFilter.SONGS to text] = { SearchPage(emptyList(), null) }
        vm.onQueryChange(text)
        assertNull(vm.search())
        advanceUntilIdle()
        assertEquals(listOf(SearchFilter.SONGS to text), catalog.searches)
    }

    private class MemoryStorage : SearchHistoryStorage {
        var stored: List<String> = emptyList()
        override fun read() = stored
        override fun write(entries: List<String>) {
            stored = entries
        }
    }

    private class FakeCatalog : CatalogApi {
        val pages = HashMap<Pair<SearchFilter, String>, suspend () -> SearchPage>()
        val continuations = HashMap<String, suspend () -> SearchPage>()
        val suggestions = HashMap<String, suspend () -> SearchSuggestions>()
        val searches = ArrayList<Pair<SearchFilter, String>>()
        val continuationsAsked = ArrayList<String>()
        val suggestionsAsked = ArrayList<String>()

        override suspend fun search(query: String, filter: SearchFilter): SearchPage {
            searches += filter to query
            return pages.getValue(filter to query)()
        }

        override suspend fun searchContinuation(continuation: String): SearchPage {
            continuationsAsked += continuation
            return continuations.getValue(continuation)()
        }

        override suspend fun searchSuggestions(input: String): SearchSuggestions {
            suggestionsAsked += input
            return suggestions.getValue(input)()
        }

        override suspend fun album(browseId: String): AlbumPage = error("unused")
        override suspend fun artist(browseId: String): ArtistPage = error("unused")
        override suspend fun artistAlbums(more: ShelfMore.Albums): List<AlbumItem> = error("unused")
        override suspend fun playlist(playlistId: String, params: String?): PlaylistPage = error("unused")
        override suspend fun playlistContinuation(continuation: String): SongsPage = error("unused")
        override suspend fun home(): HomePage = error("unused")
        override suspend fun homeContinuation(continuation: String): HomePage = error("unused")
        override suspend fun moodsAndGenres(): app.plak.innertube.MoodsPage = error("unused")
        override suspend fun moodCategory(params: String): app.plak.innertube.ShelvesPage = error("unused")
        override suspend fun charts(): app.plak.innertube.ShelvesPage = error("unused")
        override suspend fun newReleases(): app.plak.innertube.ShelvesPage = error("unused")
        override suspend fun cardGrid(more: ShelfMore.Grid): List<CatalogItem> = error("unused")
    }

    private companion object {
        fun song(id: String) = Song(id, "Song $id", "Artist", null, null, null)
        fun album(id: String): CatalogItem = AlbumItem(id, "Album $id", "Artist", null, null, null)
        fun playlist(id: String): CatalogItem = PlaylistItem(id, "List $id", null, null)
    }
}
