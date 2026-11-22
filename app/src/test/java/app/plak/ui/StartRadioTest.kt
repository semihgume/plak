package app.plak.ui

import app.plak.innertube.NetworkException
import app.plak.innertube.ParseException
import app.plak.innertube.RadioPage
import app.plak.innertube.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "Start radio" and playing a song link, through [PlaylistQueueViewModel]. */
// Robolectric only because outcomes are written to the event log, which mirrors to logcat.
@RunWith(RobolectricTestRunner::class)
class StartRadioTest {
    private val catalog = FakeCatalog()
    private val player = FakeQueuePlayer()
    private val radioCalls = mutableListOf<String>()
    private var radioHandler: suspend (String) -> RadioPage = { error("radio not set") }

    private fun newQueue() = PlaylistQueueViewModel(
        catalog,
        testScope(),
        radio = { id ->
            radioCalls += id
            radioHandler(id)
        },
    ).also { it.attach(player) }

    private fun song(id: String) = Song(id, "Song $id", "Artist", null, null, null)
    private fun page(vararg ids: String) = RadioPage(ids.map(::song), "more")

    private fun event(vm: PlaylistQueueViewModel): PlaylistQueueEvent =
        runBlocking { withTimeout(5_000) { vm.events.first() } }

    private fun noEvent(vm: PlaylistQueueViewModel): PlaylistQueueEvent? =
        runBlocking { withTimeoutOrNull(200) { vm.events.first() } }

    // --- Start radio ---

    @Test
    fun `the song plays at once and its radio follows`() {
        val gate = CompletableDeferred<RadioPage>()
        radioHandler = { gate.await() }
        val vm = newQueue()
        vm.startRadio(song("s"))

        assertEquals(listOf("s"), player.videoIds)
        assertEquals(0, player.currentIndex)
        assertEquals(listOf("s"), radioCalls)

        gate.complete(page("s", "a", "b", "a"))
        assertEquals(listOf("s", "a", "b"), player.videoIds)
        assertEquals(0, player.currentIndex)
        assertEquals(1, player.starts)
        assertNull(noEvent(vm))
    }

    @Test
    fun `from the player the song plays on from where it is`() {
        radioHandler = { page("s", "a") }
        newQueue().startRadio(song("s"), positionMs = 61_000L)
        assertEquals(61_000L, player.startPositionMs)
        assertEquals(listOf("s", "a"), player.videoIds)
    }

    @Test
    fun `it replaces a queue that was playing`() {
        player.replacedElsewhere("x", "y", "z")
        radioHandler = { page("s", "a") }
        newQueue().startRadio(song("s"))
        assertEquals(listOf("s", "a"), player.videoIds)
    }

    @Test
    fun `autoplay getting there first leaves no doubled songs`() {
        val gate = CompletableDeferred<RadioPage>()
        radioHandler = { gate.await() }
        val vm = newQueue()
        vm.startRadio(song("s"))
        player.autoplayAdds("a", "c")

        gate.complete(page("s", "a", "b"))
        assertEquals(listOf("s", "a", "c"), player.videoIds)
    }

    @Test
    fun `a failed radio keeps the song playing and says so once`() {
        radioHandler = { throw NetworkException("offline") }
        val vm = newQueue()
        vm.startRadio(song("s"))

        assertEquals(listOf("s"), player.videoIds)
        assertEquals(PlaylistQueueEvent.RadioFailed("Song s"), event(vm))
        assertNull(noEvent(vm))
    }

    @Test
    fun `no message when other music was started before the radio failed`() {
        val gate = CompletableDeferred<RadioPage>()
        radioHandler = { gate.await() }
        val vm = newQueue()
        vm.startRadio(song("s"))
        player.replacedElsewhere("x")

        gate.completeExceptionally(NetworkException("offline"))
        assertEquals(listOf("x"), player.videoIds)
        assertNull(noEvent(vm))
    }

    @Test
    fun `a newer start cancels the radio still loading`() {
        val gate = CompletableDeferred<RadioPage>()
        radioHandler = { gate.await() }
        val vm = newQueue()
        vm.startRadio(song("s"))
        vm.cancel()
        // Another list started from the phone.
        player.replacedElsewhere("x")

        gate.complete(page("s", "a"))
        assertEquals(listOf("x"), player.videoIds)
    }

    @Test
    fun `nothing happens when the player cannot be reached`() {
        player.reachable = false
        radioHandler = { page("s", "a") }
        val vm = newQueue()
        vm.startRadio(song("s"))
        assertTrue(radioCalls.isEmpty())
        assertNull(noEvent(vm))
    }

    // --- Song links ---

    @Test
    fun `a song link plays the song from its radio, followed by the radio`() {
        player.replacedElsewhere("x")
        radioHandler = { page("s", "a", "s", "b") }
        val vm = newQueue()
        vm.playSongLink("s")

        assertEquals(listOf("s", "a", "b"), player.videoIds)
        assertEquals(0, player.currentIndex)
        assertEquals(1, player.starts)
        assertEquals(listOf("s"), radioCalls)
        assertNull(noEvent(vm))
    }

    @Test
    fun `an unknown song link changes nothing and says so`() {
        player.replacedElsewhere("x")
        val answers = listOf<suspend (String) -> RadioPage>(
            { throw ParseException("Radio response has no playlist panel") },
            { RadioPage(emptyList(), null) },
            { page("other", "a") },
        )
        for (answer in answers) {
            radioHandler = answer
            val vm = newQueue()
            vm.playSongLink("s")
            assertEquals(PlaylistQueueEvent.SongLinkFailed(network = false), event(vm))
            assertEquals(listOf("x"), player.videoIds)
            assertEquals(0, player.starts)
        }
    }

    @Test
    fun `a song link without a network changes nothing and says so`() {
        player.replacedElsewhere("x")
        radioHandler = { throw NetworkException("offline") }
        val vm = newQueue()
        vm.playSongLink("s")
        assertEquals(PlaylistQueueEvent.SongLinkFailed(network = true), event(vm))
        assertEquals(listOf("x"), player.videoIds)
    }

    @Test
    fun `a song link still loading is dropped by a newer start`() {
        val gate = CompletableDeferred<RadioPage>()
        radioHandler = { gate.await() }
        val vm = newQueue()
        vm.playSongLink("s")
        // A playlist page's "Play" goes through the same view model.
        vm.play("Mix", songs(1..2), 0, continuation = null)

        gate.complete(page("s", "a"))
        assertEquals(listOf("v1", "v2"), player.videoIds)
    }
}
