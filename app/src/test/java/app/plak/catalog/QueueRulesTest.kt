package app.plak.catalog

import app.plak.innertube.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueRulesTest {
    private val started = StartedQueue("t1", listOf("a", "b", "c"))

    private fun ours(vararg ids: String) = ids.map { QueueEntry(it, "t1") }
    private fun untagged(vararg ids: String) = ids.map { QueueEntry(it, null) }

    private fun queue(entries: List<QueueEntry>, current: Int) = object : QueueAccess {
        override val entries = entries
        override val currentIndex = current
        override fun start(songs: List<Song>, startIndex: Int, tag: String): Unit = error("unused")
        override fun insert(index: Int, songs: List<Song>, tag: String): Unit = error("unused")
    }

    // --- StartedQueue ---

    @Test
    fun `the queue as started takes the rest right after its songs`() {
        assertTrue(started.isCurrent(ours("a", "b", "c")))
        assertEquals(3, started.insertionIndex(queue(ours("a", "b", "c"), current = 0)))
        assertEquals(3, started.insertionIndex(queue(ours("a", "b", "c"), current = 2)))
    }

    @Test
    fun `songs autoplay added after the started ones do not matter, and the rest goes before them`() {
        val entries = ours("a", "b", "c") + untagged("r1", "r2")
        assertTrue(started.isCurrent(entries))
        assertEquals(3, started.insertionIndex(queue(entries, current = 2)))
    }

    @Test
    fun `another list, a restored queue or the same songs started again is another queue`() {
        assertFalse(started.isCurrent(untagged("x", "y")))
        assertFalse(started.isCurrent(untagged("a", "b", "c")))
        assertFalse(started.isCurrent(listOf("a", "b", "c").map { QueueEntry(it, "t2") }))
        assertFalse(started.isCurrent(emptyList()))
    }

    @Test
    fun `a reorder, a removal or a song added from the phone drops the rest`() {
        assertFalse(started.isCurrent(ours("b", "a", "c")))
        assertFalse(started.isCurrent(ours("a", "c")))
        assertFalse(started.isCurrent(ours("a", "b") + untagged("r1") + ours("c")))
        // "Play next" inside the started songs, and "Add to queue" after them.
        assertFalse(started.isCurrent(ours("a") + QueueEntry("x", "added") + ours("b", "c")))
        assertFalse(started.isCurrent(ours("a", "b", "c") + untagged("r1") + QueueEntry("x", "added")))
    }

    @Test
    fun `playing past the started songs drops the rest`() {
        val entries = ours("a", "b", "c") + untagged("r1")
        assertNull(started.insertionIndex(queue(entries, current = 3)))
        assertNull(started.insertionIndex(queue(entries, current = -1)))
    }

    // --- QueueMark ---

    @Test
    fun `a mark holds while only autoplay extends the queue`() {
        val mark = QueueMark(untagged("x", "y"))
        assertTrue(mark.holds(untagged("x", "y")))
        assertTrue(mark.holds(untagged("x", "y", "r1")))
    }

    @Test
    fun `a mark breaks when other music starts or the queue is changed`() {
        val mark = QueueMark(ours("a", "b"))
        assertFalse(mark.holds(untagged("x")))
        assertFalse(mark.holds(ours("b", "a")))
        assertFalse(mark.holds(ours("a")))
        assertFalse(mark.holds(ours("a", "b") + QueueEntry("x", "added")))
        assertFalse(mark.holds(emptyList()))
    }

    @Test
    fun `a mark of an empty queue holds only while it stays empty`() {
        val mark = QueueMark(emptyList())
        assertTrue(mark.holds(emptyList()))
        assertFalse(mark.holds(untagged("x")))
    }
}
