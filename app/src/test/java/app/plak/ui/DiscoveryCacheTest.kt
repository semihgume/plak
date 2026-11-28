package app.plak.ui

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoveryCacheTest {
    private var now = 1_000L
    private val served = mutableListOf<String>()
    private val cache = DiscoveryCache({ now }, onServed = { served += it })
    private var loads = 0

    private suspend fun page(kind: String = "Charts", params: String? = null, text: String = "page") =
        cache.get(kind, params) { loads++; text }

    @Test
    fun `a fresh page is served from memory`() = runTest {
        page()
        now += 9 * 60_000L
        assertEquals("page", page(text = "other"))
        assertEquals(1, loads)
        assertEquals(listOf("Charts"), served)
    }

    @Test
    fun `a page older than ten minutes is loaded again`() = runTest {
        page()
        now += 10 * 60_000L
        assertEquals("new", page(text = "new"))
        assertEquals(2, loads)
    }

    @Test
    fun `the parameters tell pages of one kind apart`() = runTest {
        page("Mood category", "a")
        page("Mood category", "b")
        page("Mood category", "a")
        assertEquals(2, loads)
    }

    @Test
    fun `a failure is not kept`() = runTest {
        var fail = true
        suspend fun load() = cache.get("Charts") { loads++; if (fail) error("offline") else "ok" }
        try { load() } catch (_: IllegalStateException) {}
        fail = false
        assertEquals("ok", load())
        assertEquals(2, loads)
    }

    @Test
    fun `the oldest page goes when the bound is exceeded`() = runTest {
        for (i in 1..13) {
            page("Card grid", "p$i")
            now += 1
        }
        loads = 0
        page("Card grid", "p13")
        assertEquals(0, loads)
        page("Card grid", "p1")
        assertEquals(1, loads)
    }

    @Test
    fun `clearing drops pages and a load running across the clear is not kept`() = runTest {
        page()
        cache.clear()
        page()
        assertEquals(2, loads)

        cache.clear()
        assertEquals("old", cache.get("Charts") { cache.clear(); "old" })
        assertEquals("fresh", page(text = "fresh"))
        assertTrue(served.isEmpty())
    }
}
