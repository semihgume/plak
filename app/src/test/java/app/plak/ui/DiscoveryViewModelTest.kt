package app.plak.ui

import app.plak.innertube.AlbumItem
import app.plak.innertube.MoodCategory
import app.plak.innertube.MoodSection
import app.plak.innertube.MoodsPage
import app.plak.innertube.NetworkException
import app.plak.innertube.ParseException
import app.plak.innertube.PlaylistItem
import app.plak.innertube.ShelfMore
import app.plak.innertube.ShelvesPage
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DiscoveryViewModelTest {
    private val catalog = FakeCatalog()

    private fun page(title: String) = ShelvesPage(title, listOf(shelf("s", PlaylistItem("PL1", "P", null, null))))

    @Test
    fun `moods index loads once and retries after a failure`() {
        var fail = true
        val moods = MoodsPage("Moods", listOf(MoodSection("Genres", listOf(MoodCategory("Pop", "p1", null)))))
        catalog.moodsHandler = { if (fail) throw NetworkException("offline") else moods }
        val vm = MoodsViewModel(catalog, testScope())
        assertTrue((vm.state.value as PageState.Failed).isNetwork)

        fail = false
        vm.retry()
        assertEquals(PageState.Loaded(moods), vm.state.value)
        // A loaded page is not loaded again by retry.
        vm.retry()
        assertEquals(listOf("moods", "moods"), catalog.calls)
    }

    @Test
    fun `category, charts and new releases ask for their own page`() {
        catalog.shelvesHandler = { what -> page(what) }
        val category = ShelvesPageViewModel.category(catalog, "ggMP", testScope())
        val charts = ShelvesPageViewModel.charts(catalog, testScope())
        val releases = ShelvesPageViewModel.newReleases(catalog, testScope())
        assertEquals("category:ggMP", (category.state.value as PageState.Loaded).page.title)
        assertEquals("charts", (charts.state.value as PageState.Loaded).page.title)
        assertEquals("new releases", (releases.state.value as PageState.Loaded).page.title)
        assertEquals(listOf("category:ggMP", "charts", "new releases"), catalog.calls)
    }

    @Test
    fun `a page served from the cache does not ask the service again`() {
        var now = 0L
        val cache = DiscoveryCache({ now })
        catalog.shelvesHandler = { what -> page(what) }
        val first = ShelvesPageViewModel.charts(catalog, testScope(), cache)
        val second = ShelvesPageViewModel.charts(catalog, testScope(), cache)
        assertEquals(first.state.value, second.state.value)
        assertEquals(listOf("charts"), catalog.calls)

        now += DiscoveryCache.MAX_AGE_MS
        ShelvesPageViewModel.charts(catalog, testScope(), cache)
        assertEquals(listOf("charts", "charts"), catalog.calls)
    }

    @Test
    fun `a page stays loading until its answer arrives, an unreadable one fails without network blame`() {
        val gate = CompletableDeferred<ShelvesPage>()
        catalog.shelvesHandler = { gate.await() }
        val vm = ShelvesPageViewModel.charts(catalog, testScope())
        assertEquals(PageState.Loading, vm.state.value)
        gate.completeExceptionally(ParseException("changed"))
        val failed = vm.state.value as PageState.Failed
        assertEquals(false, failed.isNetwork)
    }

    @Test
    fun `card grid loads the grid behind the shelf`() {
        val albums = listOf(AlbumItem("MPREb_1", "A", "X", null, "Single", null))
        catalog.gridHandler = { more -> if (more.browseId == "FEmusic_new_releases_albums") albums else emptyList() }
        val vm = CardGridViewModel(catalog, ShelfMore.Grid("FEmusic_new_releases_albums", null), testScope())
        assertEquals(PageState.Loaded(albums), vm.state.value)
    }

    @Test
    fun `the page title replaces the one it was opened with once loaded`() {
        assertEquals("Chill", discoveryTitle("Chill", PageState.Loading))
        assertEquals("Chill", discoveryTitle("Chill", PageState.Loaded(ShelvesPage("", emptyList()))))
        assertEquals("Gevşeme", discoveryTitle("Chill", PageState.Loaded(ShelvesPage("Gevşeme", emptyList()))))
        assertEquals("Chill", discoveryTitle("Chill", PageState.Failed(true, "x")))
    }

    @Test
    fun `a grid tap opens pages and plays songs from the tapped one`() {
        val album = AlbumItem("MPREb_1", "A", "X", null, null, null)
        val items = listOf(catalogSong(1), album, catalogSong(2), catalogSong(3))
        assertEquals(CardTap.Open(AlbumRoute("MPREb_1")), cardTap(items, 1))
        assertEquals(CardTap.Play(songs(1..3), 1), cardTap(items, 2))
        assertEquals(CardTap.Play(songs(1..3), 0), cardTap(items, 0))
    }

    @Test
    fun `show all of discovery shelves opens a category or a card grid`() {
        assertEquals(MoodCategoryRoute("ggMP", "Feeling sad"), ShelfMore.Category("ggMP").route("Feeling sad"))
        assertEquals(
            CardGridRoute("FEmusic_new_releases_videos", null, "Music videos"),
            ShelfMore.Grid("FEmusic_new_releases_videos", null).route("Music videos"),
        )
    }

    @Test
    fun `the Explore tab leads to the three discovery pages`() {
        assertEquals(listOf(MoodsRoute, ChartsRoute, NewReleasesRoute), DiscoveryEntries.map { it.second })
    }
}
