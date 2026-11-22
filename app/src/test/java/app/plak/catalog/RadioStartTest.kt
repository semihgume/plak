package app.plak.catalog

import app.plak.innertube.RadioPage
import app.plak.innertube.Song
import app.plak.ui.FakeQueuePlayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioStartTest {
    private fun song(id: String) = Song(id, "Song $id", "Artist", null, null, null)
    private fun songs(vararg ids: String) = ids.map(::song)

    private val player = FakeQueuePlayer()
    private val start = StartedQueue("t", listOf("seed"))

    /** The queue right after "start radio": the seed alone, tagged, playing. */
    private fun started() = runBlocking { player.withQueue { it.start(songs("seed"), 0, "t") } }

    private fun outcome(radio: List<Song>) = runBlocking { player.withQueue { radioOutcome(start, radio, it) } }!!
    private fun failureMatters() = runBlocking { player.withQueue { radioFailureMatters(start, it) } }!!

    @Test
    fun `the seed is the radio's first entry, and only if it is the linked song`() {
        val page = RadioPage(songs("a", "b"), null)
        assertEquals(song("a"), page.seed("a"))
        assertNull(page.seed("b"))
        assertNull(RadioPage(emptyList(), null).seed("a"))
    }

    @Test
    fun `radio songs without the seed, repeats or songs already queued`() {
        assertEquals(
            songs("a", "b", "c"),
            radioSongsToAdd("seed", songs("seed", "a", "b", "a", "seed", "q", "c"), present = listOf("q")),
        )
        assertTrue(radioSongsToAdd("seed", songs("seed")).isEmpty())
    }

    @Test
    fun `the radio goes after the seed while the queue is still the seed alone`() {
        started()
        assertEquals(RadioOutcome.Added(songs("a", "b")), outcome(songs("seed", "a", "b", "a")))
        assertTrue(failureMatters())
    }

    @Test
    fun `nothing is added when autoplay already continued the queue`() {
        started()
        // The same seed's radio from autoplay: untagged songs after the seed.
        player.autoplayAdds("a", "x")
        assertEquals(RadioOutcome.AlreadyExtended, outcome(songs("seed", "a", "b")))
        // Autoplay found songs, so a failed request is not worth a message.
        assertFalse(failureMatters())
    }

    @Test
    fun `nothing is added to a queue that was replaced or edited`() {
        val changes = listOf<FakeQueuePlayer.() -> Unit>(
            { replacedElsewhere("seed") },
            { replacedElsewhere("x", "y") },
            { addedFromPhone("x") },
            { removeAt(0) },
        )
        for (change in changes) {
            started()
            player.change()
            assertEquals(RadioOutcome.QueueChanged, outcome(songs("seed", "a")))
            assertFalse(failureMatters())
        }
    }

    @Test
    fun `nothing is added once the queue moved past the seed`() {
        started()
        player.autoplayAdds("a")
        player.currentIndex = 1
        assertEquals(RadioOutcome.QueueChanged, outcome(songs("seed", "b")))
    }

    @Test
    fun `a radio of only the seed brings nothing new`() {
        started()
        assertEquals(RadioOutcome.NothingNew, outcome(songs("seed")))
        assertEquals(RadioOutcome.NothingNew, outcome(emptyList()))
    }
}
