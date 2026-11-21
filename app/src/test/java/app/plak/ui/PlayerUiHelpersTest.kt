package app.plak.ui

import app.plak.innertube.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class PlaybackTimeTest {
    @Test
    fun `minutes and seconds`() {
        assertEquals("0:00", formatPlaybackTime(0))
        assertEquals("0:00", formatPlaybackTime(999))
        assertEquals("0:05", formatPlaybackTime(5_000))
        assertEquals("1:05", formatPlaybackTime(65_400))
        assertEquals("59:59", formatPlaybackTime(3_599_999))
    }

    @Test
    fun `hours add a field`() {
        assertEquals("1:00:00", formatPlaybackTime(3_600_000))
        assertEquals("2:03:04", formatPlaybackTime((2 * 3600 + 3 * 60 + 4) * 1000L))
    }

    @Test
    fun `negative counts as zero`() {
        assertEquals("0:00", formatPlaybackTime(-5_000))
    }
}

class ArtworkSizesTest {
    @Test
    fun `rounds up to the next bucket`() {
        assertEquals(ArtworkSizes.SMALL_PX, ArtworkSizes.bucketFor(1))
        assertEquals(ArtworkSizes.SMALL_PX, ArtworkSizes.bucketFor(137)) // 52 dp at 2.625x
        assertEquals(ArtworkSizes.SMALL_PX, ArtworkSizes.bucketFor(160))
        assertEquals(ArtworkSizes.MEDIUM_PX, ArtworkSizes.bucketFor(161))
        assertEquals(ArtworkSizes.LARGE_PX, ArtworkSizes.bucketFor(954)) // full player on 1080 px
    }

    @Test
    fun `caps at the largest bucket`() {
        assertEquals(ArtworkSizes.LARGE_PX, ArtworkSizes.bucketFor(1440))
    }
}

class QueueReorderTest {
    private fun song(id: String) = Song(id, "t", "a", null, null, null)

    @Test
    fun `repeated ids get distinct keys`() {
        assertEquals(listOf("a#1", "b#1", "a#2", "a#3"), occurrenceKeys(listOf("a", "b", "a", "a")))
    }

    @Test
    fun `appending keeps existing keys`() {
        val before = occurrenceKeys(listOf("a", "b", "a"))
        val after = occurrenceKeys(listOf("a", "b", "a", "c", "a"))
        assertEquals(before, after.take(before.size))
    }

    @Test
    fun `queue entries carry their queue index`() {
        val entries = queueEntries(listOf(song("x"), song("y"), song("x")))
        assertEquals(listOf(0, 1, 2), entries.map { it.index })
        assertEquals(listOf("x#1", "y#1", "x#2"), entries.map { it.key })
    }

    @Test
    fun `moved matches remove-then-insert, like the player's moveMediaItem`() {
        val list = listOf("a", "b", "c", "d", "e")
        assertEquals(listOf("b", "c", "a", "d", "e"), list.moved(0, 2))
        assertEquals(listOf("a", "e", "b", "c", "d"), list.moved(4, 1))
        assertEquals(listOf("b", "c", "d", "e", "a"), list.moved(0, 4))
        assertSame(list, list.moved(2, 2))
        assertSame(list, list.moved(-1, 2))
        assertSame(list, list.moved(1, 5))
    }

    @Test
    fun `a chain of adjacent swaps equals one move from origin to final index`() {
        val list = listOf("a", "b", "c", "d", "e")
        val stepwise = list.moved(1, 2).moved(2, 3).moved(3, 4)
        assertEquals(list.moved(1, 4), stepwise)
        val back = list.moved(4, 3).moved(3, 2)
        assertEquals(list.moved(4, 2), back)
    }

    private val spans = listOf(ItemSpan("a", 0, 100), ItemSpan("b", 100, 100), ItemSpan("c", 200, 100))

    @Test
    fun `no target until the centre crosses into a neighbour`() {
        assertNull(reorderTarget("a", 0f, 100, spans))
        assertNull(reorderTarget("a", 49f, 100, spans))
        assertEquals("b", reorderTarget("a", 50f, 100, spans))
        assertEquals("a", reorderTarget("b", 49f, 100, spans))
    }

    @Test
    fun `a fast drag can skip several items`() {
        assertEquals("c", reorderTarget("a", 180f, 100, spans))
    }

    @Test
    fun `after a swap the same position is stable`() {
        // "a" moved below "b": layout is now b, a, c and "a" is drawn where the finger left it.
        val swapped = listOf(ItemSpan("b", 0, 100), ItemSpan("a", 100, 100), ItemSpan("c", 200, 100))
        assertNull(reorderTarget("a", 50f, 100, swapped))
    }

    @Test
    fun `auto scroll only inside the edge zones`() {
        fun step(start: Float) = autoScrollStep(start, start + 100f, 0f, 1000f, edge = 100f, maxStep = 20f)
        assertEquals(0f, step(400f), 0f)
        assertEquals(0f, step(800f), 0f) // end exactly at the zone border
        assertEquals(10f, step(850f), 1e-4f)
        assertEquals(20f, step(900f), 1e-4f)
        assertEquals(20f, step(950f), 1e-4f) // past the edge: capped
        assertEquals(-10f, step(50f), 1e-4f)
        assertEquals(-20f, step(-30f), 1e-4f)
    }

    @Test
    fun `no edge zone means no auto scroll`() {
        assertEquals(0f, autoScrollStep(0f, 100f, 0f, 100f, edge = 0f, maxStep = 20f), 0f)
    }
}
