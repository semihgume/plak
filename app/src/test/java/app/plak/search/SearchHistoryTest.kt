package app.plak.search

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SearchHistoryTest {
    private class MemoryStorage(var stored: List<String> = emptyList()) : SearchHistoryStorage {
        override fun read() = stored
        override fun write(entries: List<String>) {
            stored = entries
        }
    }

    @Test
    fun `newest first, each text once whatever its case, trimmed`() {
        val storage = MemoryStorage()
        val history = SearchHistory(storage) { true }
        history.add("Daft Punk")
        history.add("  queen ")
        history.add("daft punk")
        history.add("   ")
        assertEquals(listOf("daft punk", "queen"), history.entries.value)
        assertEquals(listOf("daft punk", "queen"), storage.stored)
    }

    @Test
    fun `keeps at most twenty entries`() {
        val history = SearchHistory(MemoryStorage()) { true }
        (1..25).forEach { history.add("q$it") }
        assertEquals(SearchHistory.MAX_ENTRIES, history.entries.value.size)
        assertEquals("q25", history.entries.value.first())
        assertEquals("q6", history.entries.value.last())
    }

    @Test
    fun `records nothing while disabled, but can still remove and clear`() {
        var enabled = true
        val storage = MemoryStorage()
        val history = SearchHistory(storage) { enabled }
        history.add("a")
        history.add("b")
        enabled = false
        history.add("c")
        assertEquals(listOf("b", "a"), history.entries.value)
        history.remove("b")
        assertEquals(listOf("a"), storage.stored)
        history.clear()
        assertEquals(emptyList<String>(), history.entries.value)
        assertEquals(emptyList<String>(), storage.stored)
    }

    @Test
    fun `a damaged stored list is cleaned up when read`() {
        val storage = MemoryStorage(listOf("x", " X ", "", "y") + (1..30).map { "z$it" })
        val history = SearchHistory(storage) { true }
        assertEquals(listOf("x", "y") + (1..18).map { "z$it" }, history.entries.value)
    }

    @Test
    fun `the preferences storage keeps any text`() {
        val context = RuntimeEnvironment.getApplication()
        val texts = listOf("a \"quoted\" one", "line\nbreak", "çğıİöşü 🎵", "comma, separated")
        PrefsSearchHistoryStorage(context).write(texts)
        assertEquals(texts, PrefsSearchHistoryStorage(context).read())
        PrefsSearchHistoryStorage(context).write(emptyList())
        assertEquals(emptyList<String>(), PrefsSearchHistoryStorage(context).read())
    }
}
