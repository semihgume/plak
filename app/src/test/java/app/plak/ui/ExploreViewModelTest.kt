package app.plak.ui

import app.plak.innertube.HomePage
import app.plak.innertube.NetworkException
import app.plak.innertube.PlaylistItem
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ExploreViewModelTest {
    private val catalog = FakeCatalog()

    private fun home(vararg titles: String, continuation: String? = null) =
        HomePage(titles.map { shelf(it, PlaylistItem("PL$it", it, null, null)) }, continuation)

    private fun ExploreViewModel.content(): ExploreContent = (state.value as PageState.Loaded).page

    private fun ExploreViewModel.titles(): List<String> = content().shelves.map { it.title }

    @Test
    fun `loads the home page when created and more shelves on request`() {
        catalog.homeHandler = { home("a", "b", continuation = "c1") }
        catalog.homeContinuationHandler = { c ->
            when (c) {
                "c1" -> home("c", continuation = "c2")
                "c2" -> home("d")
                else -> error(c)
            }
        }
        val vm = ExploreViewModel(catalog, testScope())
        assertEquals(listOf("a", "b"), vm.titles())

        vm.loadMoreIfIdle()
        vm.loadMoreIfIdle()
        assertEquals(listOf("a", "b", "c", "d"), vm.titles())
        vm.loadMoreIfIdle()
        assertEquals(listOf("home", "home:c1", "home:c2"), catalog.calls)
    }

    @Test
    fun `refresh replaces the shelves and starts a new generation`() {
        var round = 0
        catalog.homeHandler = { round++; if (round == 1) home("old", continuation = "c1") else home("new") }
        val vm = ExploreViewModel(catalog, testScope())
        val first = vm.content().generation

        vm.refresh()
        assertEquals(listOf("new"), vm.titles())
        assertTrue(vm.content().generation > first)
        assertFalse(vm.content().refreshing)
    }

    @Test
    fun `the old shelves stay while refreshing and after a failed refresh`() {
        val gate = CompletableDeferred<HomePage>()
        var round = 0
        catalog.homeHandler = { round++; if (round == 1) home("old") else gate.await() }
        val vm = ExploreViewModel(catalog, testScope())

        vm.refresh()
        assertTrue(vm.content().refreshing)
        assertEquals(listOf("old"), vm.titles())

        gate.completeExceptionally(NetworkException("offline"))
        assertEquals(listOf("old"), vm.titles())
        assertFalse(vm.content().refreshing)
        assertTrue(vm.content().refreshFailed)
    }

    @Test
    fun `a refresh drops the shelves of a continuation that was still loading`() {
        val gate = CompletableDeferred<HomePage>()
        var round = 0
        catalog.homeHandler = { round++; if (round == 1) home("old", continuation = "c1") else home("new") }
        catalog.homeContinuationHandler = { gate.await() }
        val vm = ExploreViewModel(catalog, testScope())

        vm.loadMoreIfIdle()
        assertTrue(vm.content().loadingMore)
        vm.refresh()
        gate.complete(home("stale"))
        assertEquals(listOf("new"), vm.titles())
    }

    @Test
    fun `a failed continuation is retried only when asked`() {
        var fail = true
        catalog.homeHandler = { home("a", continuation = "c1") }
        catalog.homeContinuationHandler = { if (fail) throw NetworkException("offline") else home("b") }
        val vm = ExploreViewModel(catalog, testScope())

        vm.loadMoreIfIdle()
        assertTrue(vm.content().moreFailed)
        vm.loadMoreIfIdle()
        assertEquals(2, catalog.calls.size)

        fail = false
        vm.loadMore()
        assertEquals(listOf("a", "b"), vm.titles())
    }

    @Test
    fun `a failed first load shows the error until retried`() {
        var fail = true
        catalog.homeHandler = { if (fail) throw NetworkException("offline") else home("a") }
        val vm = ExploreViewModel(catalog, testScope())
        assertTrue((vm.state.value as PageState.Failed).isNetwork)

        // More and refresh have nothing to extend; refresh from the error state loads again.
        vm.loadMore()
        fail = false
        vm.refresh()
        assertEquals(listOf("a"), vm.titles())
    }
}
