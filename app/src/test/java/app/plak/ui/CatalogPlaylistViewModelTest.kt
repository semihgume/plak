package app.plak.ui

import app.plak.innertube.NetworkException
import app.plak.innertube.ParseException
import app.plak.innertube.SongsPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Robolectric only because failures are written to the event log, which mirrors to logcat.
@RunWith(RobolectricTestRunner::class)
class CatalogPlaylistViewModelTest {
    private val catalog = FakeCatalog()

    private fun CatalogPlaylistViewModel.content(): PlaylistContent =
        (state.value as PageState.Loaded).page

    @Test
    fun `loads the first page with the params it was opened with`() {
        catalog.playlistHandler = { _, _ -> playlistPage(songs(1..3), continuation = null, unavailable = 2) }
        val vm = CatalogPlaylistViewModel(catalog, "PL1", "shelf-params", testScope())

        assertEquals(listOf("playlist:PL1:shelf-params"), catalog.calls)
        val content = vm.content()
        assertEquals(songs(1..3), content.songs)
        assertEquals(2, content.unavailableCount)
        assertNull(content.continuation)
    }

    @Test
    fun `further pages are appended and their unavailable rows counted`() {
        catalog.playlistHandler = { _, _ -> playlistPage(songs(1..100), continuation = "c1", unavailable = 1) }
        catalog.continuationHandler = { c ->
            when (c) {
                "c1" -> SongsPage(songs(101..200), unavailableCount = 3, continuation = "c2")
                "c2" -> SongsPage(songs(201..250), unavailableCount = 0, continuation = null)
                else -> error(c)
            }
        }
        val vm = CatalogPlaylistViewModel(catalog, "PL1", null, testScope())

        vm.loadMoreIfIdle()
        assertEquals(songs(1..200), vm.content().songs)
        assertEquals(4, vm.content().unavailableCount)
        vm.loadMoreIfIdle()
        assertEquals(songs(1..250), vm.content().songs)
        assertNull(vm.content().continuation)

        // The end: nothing more is requested.
        vm.loadMoreIfIdle()
        vm.loadMore()
        assertEquals(listOf("playlist:PL1:null", "continuation:c1", "continuation:c2"), catalog.calls)
    }

    @Test
    fun `a page that is loading is not requested again`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.playlistHandler = { _, _ -> playlistPage(songs(1..2), continuation = "c1") }
        catalog.continuationHandler = { gate.await() }
        val vm = CatalogPlaylistViewModel(catalog, "PL1", null, testScope())

        vm.loadMoreIfIdle()
        assertTrue(vm.content().loadingMore)
        vm.loadMoreIfIdle()
        vm.loadMore()
        assertEquals(1, catalog.calls.count { it.startsWith("continuation") })

        gate.complete(SongsPage(songs(3..4), 0, null))
        assertFalse(vm.content().loadingMore)
        assertEquals(songs(1..4), vm.content().songs)
    }

    @Test
    fun `a failed page is retried only when asked`() {
        var fail = true
        catalog.playlistHandler = { _, _ -> playlistPage(songs(1..2), continuation = "c1") }
        catalog.continuationHandler = {
            if (fail) throw NetworkException("offline") else SongsPage(songs(3..3), 0, null)
        }
        val vm = CatalogPlaylistViewModel(catalog, "PL1", null, testScope())

        vm.loadMoreIfIdle()
        assertTrue(vm.content().moreFailed)
        assertEquals(songs(1..2), vm.content().songs)

        // Scrolling near the end again does not hammer a failing request.
        vm.loadMoreIfIdle()
        assertEquals(1, catalog.calls.count { it.startsWith("continuation") })

        fail = false
        vm.loadMore()
        assertFalse(vm.content().moreFailed)
        assertEquals(songs(1..3), vm.content().songs)
    }

    @Test
    fun `shuffle runs once at a time with the loaded content and shows that it runs`() {
        catalog.playlistHandler = { _, _ -> playlistPage(songs(1..2), continuation = "c1") }
        val vm = CatalogPlaylistViewModel(catalog, "PL1", null, testScope())
        val gate = CompletableDeferred<Unit>()
        var given: PlaylistContent? = null
        var runs = 0

        vm.shuffle { content ->
            runs++
            given = content
            gate.await()
        }
        assertTrue(vm.content().shuffling)
        assertEquals(songs(1..2), given?.songs)
        assertEquals("c1", given?.continuation)

        // A second press while it runs does nothing.
        vm.shuffle { runs++ }
        assertEquals(1, runs)

        gate.complete(Unit)
        assertFalse(vm.content().shuffling)
        vm.shuffle { runs++ }
        assertEquals(2, runs)
    }

    @Test
    fun `closing the page cancels its shuffle`() {
        catalog.playlistHandler = { _, _ -> playlistPage(songs(1..2), continuation = "c1") }
        val page = testScope()
        val vm = CatalogPlaylistViewModel(catalog, "PL1", null, page)
        val gate = CompletableDeferred<Unit>()
        var finished = false

        vm.shuffle {
            gate.await()
            finished = true
        }
        page.cancel()
        gate.complete(Unit)
        assertFalse(finished)
    }

    @Test
    fun `a failed first page says whether the network was at fault and can be retried`() {
        var error: Exception? = NetworkException("offline")
        catalog.playlistHandler = { _, _ -> error?.let { throw it } ?: playlistPage(songs(1..1), null) }
        val vm = CatalogPlaylistViewModel(catalog, "PL1", null, testScope())
        assertEquals(true, (vm.state.value as PageState.Failed).isNetwork)

        error = ParseException("odd answer")
        vm.retry()
        val failed = vm.state.value as PageState.Failed
        assertFalse(failed.isNetwork)
        assertEquals("odd answer", failed.detail)

        error = null
        vm.retry()
        assertEquals(songs(1..1), vm.content().songs)
        // Retry does nothing once loaded.
        vm.retry()
        assertEquals(3, catalog.calls.size)
    }
}
