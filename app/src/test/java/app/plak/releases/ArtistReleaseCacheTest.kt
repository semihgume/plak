package app.plak.releases

import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistPage
import app.plak.innertube.NetworkException
import app.plak.innertube.Shelf
import app.plak.innertube.ShelfMore
import app.plak.ui.FakeCatalog
import app.plak.ui.testScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistReleaseCacheTest {
    private val catalog = FakeCatalog()
    private var now = 0L
    private val cache = ArtistReleaseCache(catalog, { now }, maxAgeMs = 1_000L, parallelism = 2)

    private fun page(id: String) = ArtistPage(
        id, "Name $id", null, null, null,
        listOf(Shelf("Albums", listOf(AlbumItem("MPREb_$id", "T", "", "2026", null, null)), ShelfMore.Albums("MPAD$id", "p"))),
    )

    @Test
    fun `an artist is asked for once while it is fresh, again when old or on refresh`() = runBlocking {
        catalog.artistHandler = { page(it) }
        assertEquals(listOf("MPREb_A"), cache.releases("A").map { it.browseId })
        now = 1_000L
        cache.releases("A")
        assertEquals(listOf("artist:A"), catalog.calls)

        now = 1_001L
        cache.releases("A")
        cache.releases("A", refresh = true)
        assertEquals(listOf("artist:A", "artist:A", "artist:A"), catalog.calls)
    }

    @Test
    fun `a failure is not kept`() = runBlocking {
        var fail = true
        catalog.artistHandler = { if (fail) throw NetworkException("offline") else page(it) }
        val error = runCatching { cache.releases("A") }.exceptionOrNull()
        assertTrue(error is NetworkException)
        fail = false
        assertEquals(1, cache.releases("A").size)
        assertEquals(2, catalog.calls.size)
    }

    @Test
    fun `no more than the allowed number of artist pages are requested at once`() {
        val gates = HashMap<String, CompletableDeferred<Unit>>()
        catalog.artistHandler = { id -> gates.getOrPut(id) { CompletableDeferred() }.await(); page(id) }
        val scope = testScope()
        val loads = listOf("A", "B", "C", "D").map { id -> scope.async { cache.releases(id) } }
        assertEquals(listOf("artist:A", "artist:B"), catalog.calls)

        gates.getValue("A").complete(Unit)
        assertEquals(listOf("artist:A", "artist:B", "artist:C"), catalog.calls)
        gates.getValue("B").complete(Unit)
        gates.getValue("C").complete(Unit)
        gates.getValue("D").complete(Unit)
        assertEquals(4, catalog.calls.size)
        assertTrue(loads.all { it.isCompleted })
    }
}
