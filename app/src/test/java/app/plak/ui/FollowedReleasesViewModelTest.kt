package app.plak.ui

import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistPage
import app.plak.innertube.NetworkException
import app.plak.innertube.Shelf
import app.plak.innertube.ShelfMore
import app.plak.library.FollowedArtist
import app.plak.releases.ArtistReleaseCache
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class FollowedReleasesViewModelTest {
    private val catalog = FakeCatalog()
    private val cache = ArtistReleaseCache(catalog, { 0L })
    private val followed = MutableStateFlow<List<FollowedArtist>?>(null)

    private fun artist(id: String) = FollowedArtist(id, "Artist $id", null, 0L)

    private fun page(id: String, vararg years: String) = ArtistPage(
        id, "Page $id", null, null, null,
        listOf(
            Shelf(
                "Albums",
                years.mapIndexed { i, year -> AlbumItem("MPREb_$id$i", "T", "", year, null, null) },
                ShelfMore.Albums("MPAD$id", "p"),
            ),
        ),
    )

    private fun viewModel(): FollowedReleasesViewModel {
        val flow = kotlinx.coroutines.flow.flow { followed.collect { if (it != null) emit(it) } }
        return FollowedReleasesViewModel(flow, cache, currentYear = { 2026 }, scope = testScope())
    }

    @Test
    fun `releases show as each artist arrives, and a failed artist can be retried`() {
        val gates = mapOf("A" to CompletableDeferred<Unit>(), "B" to CompletableDeferred())
        var failB = true
        catalog.artistHandler = { id ->
            gates.getValue(id).await()
            if (id == "B" && failB) throw NetworkException("offline")
            page(id, "2026", "2020")
        }
        val vm = viewModel()
        assertNull(vm.state.value)

        followed.value = listOf(artist("A"), artist("B"))
        assertEquals(2, vm.state.value!!.loadingCount)

        gates.getValue("A").complete(Unit)
        with(vm.state.value!!) {
            assertEquals(listOf("MPREb_A0"), releases.map { it.browseId })
            assertEquals(listOf("Artist A"), releases.first().artists)
            assertEquals(1, loadingCount)
        }

        gates.getValue("B").complete(Unit)
        with(vm.state.value!!) {
            assertEquals(0, loadingCount)
            assertEquals(1, failures.size)
            assertEquals(true, failures.first().isNetwork)
        }

        failB = false
        vm.retryFailed()
        with(vm.state.value!!) {
            assertEquals(listOf("MPREb_A0", "MPREb_B0"), releases.map { it.browseId })
            assertEquals(emptyList<Any>(), failures)
        }
        // A was not asked again by the retry.
        assertEquals(listOf("artist:A", "artist:B", "artist:B"), catalog.calls)
    }

    @Test
    fun `a newly followed artist is loaded, an unfollowed one drops out, and coming back uses memory`() {
        catalog.artistHandler = { id -> page(id, "2026") }
        followed.value = listOf(artist("A"))
        val vm = viewModel()
        followed.value = listOf(artist("A"), artist("B"))
        assertEquals(listOf("MPREb_A0", "MPREb_B0"), vm.state.value!!.releases.map { it.browseId })
        followed.value = listOf(artist("B"))
        assertEquals(listOf("MPREb_B0"), vm.state.value!!.releases.map { it.browseId })
        assertEquals(listOf("artist:A", "artist:B"), catalog.calls)

        // The page opened again: answered from the cache.
        val again = viewModel()
        assertEquals(listOf("MPREb_B0"), again.state.value!!.releases.map { it.browseId })
        assertEquals(2, catalog.calls.size)
    }

    @Test
    fun `refresh asks every artist again and keeps what was shown when it fails`() {
        var fail = false
        catalog.artistHandler = { id -> if (fail) throw NetworkException("offline") else page(id, "2025") }
        followed.value = listOf(artist("A"))
        val vm = viewModel()
        fail = true
        vm.refresh()
        with(vm.state.value!!) {
            assertEquals(listOf("MPREb_A0"), releases.map { it.browseId })
            assertEquals(1, failures.size)
        }
        assertEquals(listOf("artist:A", "artist:A"), catalog.calls)
    }

    @Test
    fun `no followed artists means nothing is requested`() {
        followed.value = emptyList()
        val vm = viewModel()
        assertEquals(0, vm.state.value!!.artistCount)
        assertEquals(emptyList<String>(), catalog.calls)
    }
}
