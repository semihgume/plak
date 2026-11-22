package app.plak.ui

import app.plak.catalog.PLAYLIST_SONG_LIMIT
import app.plak.catalog.QueueAccess
import app.plak.catalog.QueueEntry
import app.plak.catalog.QueuePlayer
import app.plak.innertube.NetworkException
import app.plak.innertube.Song
import app.plak.innertube.SongsPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

// Robolectric only because failures are written to the event log, which mirrors to logcat.
@RunWith(RobolectricTestRunner::class)
class PlaylistQueueTest {
    private val catalog = FakeCatalog()
    private val player = FakeQueuePlayer()

    private fun newQueue() =
        PlaylistQueueViewModel(catalog, testScope(), radio = { error("radio not set") }).also { it.attach(player) }

    private fun ids(range: IntRange) = range.map { "v$it" }

    private fun event(vm: PlaylistQueueViewModel): PlaylistQueueEvent =
        runBlocking { withTimeout(5_000) { vm.events.first() } }

    private fun noEvent(vm: PlaylistQueueViewModel): PlaylistQueueEvent? =
        runBlocking { withTimeoutOrNull(200) { vm.events.first() } }

    /** The next pages of a playlist: songs 3..4, then 5..6, then the end. */
    private fun twoMorePages() {
        catalog.continuationHandler = { c ->
            when (c) {
                "c1" -> SongsPage(songs(3..4), 0, "c2")
                "c2" -> SongsPage(songs(5..6), 0, null)
                else -> error(c)
            }
        }
    }

    // --- Play and tapping a song ---

    @Test
    fun `a playlist loaded whole just plays`() {
        val vm = newQueue()
        vm.play("Mix", songs(1..3), 1, continuation = null)

        assertEquals(ids(1..3), player.videoIds)
        assertEquals(1, player.currentIndex)
        assertTrue(catalog.calls.isEmpty())
    }

    @Test
    fun `playback starts with the loaded songs and the rest follows in order`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { c -> if (c == "c1") gate.await() else SongsPage(songs(5..6), 0, null) }
        val vm = newQueue()
        vm.play("Mix", songs(1..2), 1, continuation = "c1")

        assertEquals(ids(1..2), player.videoIds)
        assertEquals(1, player.currentIndex)

        gate.complete(SongsPage(songs(3..4), 0, "c2"))
        assertEquals(ids(1..6), player.videoIds)
        assertEquals(1, player.currentIndex)
        assertEquals(1, player.starts)
        // The rest carries the start's tag.
        assertEquals(1, player.entries.map { it.tag }.distinct().size)
        assertNull(noEvent(vm))
    }

    @Test
    fun `songs autoplay added meanwhile stay after the whole playlist`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { gate.await() }
        val vm = newQueue()
        // The last loaded song was tapped: autoplay adds similar songs at once.
        vm.play("Mix", songs(1..2), 1, continuation = "c1")
        player.autoplayAdds("r1", "r2")

        gate.complete(SongsPage(songs(3..4), 0, null))
        assertEquals(ids(1..4) + listOf("r1", "r2"), player.videoIds)
    }

    @Test
    fun `the rest is dropped when other music was started meanwhile`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { gate.await() }
        val vm = newQueue()
        vm.play("Mix", songs(1..2), 0, continuation = "c1")
        // From the car, by voice, or the same songs from another list.
        player.replacedElsewhere("v1", "v2", "v3")

        gate.complete(SongsPage(songs(3..4), 0, null))
        assertEquals(listOf("v1", "v2", "v3"), player.videoIds)
        assertNull(noEvent(vm))
    }

    @Test
    fun `the rest is dropped when the user reordered, removed or added a song`() {
        val edits = listOf<FakeQueuePlayer.() -> Unit>(
            { move(0, 1) },
            { removeAt(1) },
            { addedFromPhone("x") },
        )
        for (edit in edits) {
            catalog.calls.clear()
            val gate = CompletableDeferred<SongsPage>()
            catalog.continuationHandler = { gate.await() }
            val vm = newQueue()
            vm.play("Mix", songs(1..2), 0, continuation = "c1")
            player.edit()
            val before = player.videoIds

            gate.complete(SongsPage(songs(3..4), 0, null))
            assertEquals(before, player.videoIds)
        }
    }

    @Test
    fun `the rest is dropped when playback went on into autoplay's songs`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { gate.await() }
        val vm = newQueue()
        vm.play("Mix", songs(1..2), 1, continuation = "c1")
        player.autoplayAdds("r1")
        player.currentIndex = 2

        gate.complete(SongsPage(songs(3..4), 0, null))
        assertEquals(listOf("v1", "v2", "r1"), player.videoIds)
    }

    @Test
    fun `when the rest cannot be loaded the queue keeps its songs and the user is told once`() {
        catalog.continuationHandler = { c -> if (c == "c1") SongsPage(songs(3..4), 0, "c2") else throw NetworkException("offline") }
        val vm = newQueue()
        vm.play("Mix", songs(1..2), 0, continuation = "c1")

        assertEquals(ids(1..2), player.videoIds)
        assertEquals(PlaylistQueueEvent.RestFailed("Mix"), event(vm))
        assertNull(noEvent(vm))
    }

    @Test
    fun `a failure is not reported once the queue is another one`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { gate.await() }
        val vm = newQueue()
        vm.play("Mix", songs(1..2), 0, continuation = "c1")
        player.replacedElsewhere("x")

        gate.completeExceptionally(NetworkException("offline"))
        assertEquals(listOf("x"), player.videoIds)
        assertNull(noEvent(vm))
    }

    @Test
    fun `a newer request replaces one that is still loading`() {
        val first = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { c -> if (c == "a1") first.await() else SongsPage(songs(13..14), 0, null) }
        val vm = newQueue()
        vm.play("A", songs(1..2), 0, continuation = "a1")
        vm.play("B", songs(11..12), 0, continuation = "b1")
        assertEquals(ids(11..14), player.videoIds)

        first.complete(SongsPage(songs(3..4), 0, null))
        assertEquals(ids(11..14), player.videoIds)
        assertEquals(2, player.starts)
    }

    @Test
    fun `another start from the phone cancels the loading`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { gate.await() }
        val vm = newQueue()
        vm.play("Mix", songs(1..2), 0, continuation = "c1")
        vm.cancel()

        gate.complete(SongsPage(songs(3..4), 0, null))
        assertEquals(ids(1..2), player.videoIds)
    }

    @Test
    fun `at most the playlist limit is queued`() {
        var page = 0
        catalog.continuationHandler = {
            page++
            SongsPage(songs(page * 100 + 1..page * 100 + 100), 0, "more")
        }
        val vm = newQueue()
        vm.play("Huge", songs(1..100), 0, continuation = "c1")

        assertEquals(ids(1..PLAYLIST_SONG_LIMIT), player.videoIds)
    }

    @Test
    fun `without a player nothing is started or loaded`() {
        player.reachable = false
        val vm = newQueue()
        vm.play("Mix", songs(1..2), 0, continuation = "c1")

        assertTrue(player.videoIds.isEmpty())
        assertTrue(catalog.calls.isEmpty())
    }

    // --- Shuffle ---

    @Test
    fun `shuffle of a playlist loaded whole plays all of it at once`() {
        val vm = newQueue()
        testScope().launch { vm.shuffle("Mix", songs(1..5), continuation = null) }

        assertEquals(ids(1..5).toSet(), player.videoIds.toSet())
        assertEquals(5, player.videoIds.size)
        assertEquals(0, player.currentIndex)
    }

    @Test
    fun `shuffle loads every page before anything plays`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { c -> if (c == "c1") gate.await() else SongsPage(songs(5..6), 0, null) }
        player.replacedElsewhere("x")
        val vm = newQueue()
        testScope().launch { vm.shuffle("Mix", songs(1..2), continuation = "c1") }
        assertEquals(listOf("x"), player.videoIds)

        gate.complete(SongsPage(songs(3..4), 0, "c2"))
        assertEquals(ids(1..6).toSet(), player.videoIds.toSet())
        assertEquals(6, player.videoIds.size)
        assertNull(noEvent(vm))
    }

    @Test
    fun `shuffle plays the loaded songs when loading fails and says so`() {
        catalog.continuationHandler = { throw NetworkException("offline") }
        val vm = newQueue()
        testScope().launch { vm.shuffle("Mix", songs(1..2), continuation = "c1") }

        assertEquals(ids(1..2).toSet(), player.videoIds.toSet())
        assertEquals(PlaylistQueueEvent.ShuffleIncomplete("Mix"), event(vm))
    }

    @Test
    fun `shuffle starts despite autoplay extending the music that was playing`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { gate.await() }
        player.replacedElsewhere("x")
        val vm = newQueue()
        testScope().launch { vm.shuffle("Mix", songs(1..2), continuation = "c1") }
        player.autoplayAdds("r1")

        gate.complete(SongsPage(songs(3..4), 0, null))
        assertEquals(ids(1..4).toSet(), player.videoIds.toSet())
    }

    @Test
    fun `shuffle is dropped when other music was started while it loaded`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { gate.await() }
        val vm = newQueue()
        testScope().launch { vm.shuffle("Mix", songs(1..2), continuation = "c1") }
        player.replacedElsewhere("x")

        gate.complete(SongsPage(songs(3..4), 0, null))
        assertEquals(listOf("x"), player.videoIds)
        assertEquals(0, player.starts)
    }

    @Test
    fun `a shuffle whose page was closed starts nothing`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { gate.await() }
        val vm = newQueue()
        val page = testScope()
        page.launch { vm.shuffle("Mix", songs(1..2), continuation = "c1") }
        page.cancel()

        gate.complete(SongsPage(songs(3..4), 0, null))
        assertEquals(0, player.starts)
    }

    @Test
    fun `playing something else cancels a shuffle that is loading`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { c -> if (c == "c1") gate.await() else error(c) }
        val vm = newQueue()
        val shuffle = testScope().launch { vm.shuffle("Mix", songs(1..2), continuation = "c1") }
        vm.play("Other", songs(11..12), 0, continuation = null)

        assertTrue(shuffle.isCancelled)
        gate.complete(SongsPage(songs(3..4), 0, null))
        assertEquals(ids(11..12), player.videoIds)
        assertEquals(1, player.starts)
    }
}

/**
 * A [QueuePlayer] over a list of entries, carried out at once. The helpers change the queue as
 * the rest of the app would: autoplay, a start from elsewhere, the user's edits.
 */
internal class FakeQueuePlayer : QueuePlayer {
    val entries = mutableListOf<QueueEntry>()
    var currentIndex = -1
    var reachable = true

    /** How many times the queue was replaced through [QueueAccess.start]. */
    var starts = 0
        private set

    /** Where the current song started at the last [QueueAccess.start]. */
    var startPositionMs = 0L
        private set

    val videoIds: List<String> get() = entries.map { it.videoId }

    private val access = object : QueueAccess {
        override val entries: List<QueueEntry> get() = this@FakeQueuePlayer.entries.toList()
        override val currentIndex: Int get() = this@FakeQueuePlayer.currentIndex

        override fun start(songs: List<Song>, startIndex: Int, tag: String) {
            starts++
            this@FakeQueuePlayer.entries.clear()
            this@FakeQueuePlayer.entries += songs.map { QueueEntry(it.videoId, tag) }
            this@FakeQueuePlayer.currentIndex = startIndex
            this@FakeQueuePlayer.startPositionMs = 0L
        }

        override fun start(songs: List<Song>, startIndex: Int, tag: String, positionMs: Long) {
            start(songs, startIndex, tag)
            this@FakeQueuePlayer.startPositionMs = positionMs
        }

        override fun insert(index: Int, songs: List<Song>, tag: String) {
            this@FakeQueuePlayer.entries.addAll(index, songs.map { QueueEntry(it.videoId, tag) })
        }
    }

    override suspend fun <T> withQueue(action: (QueueAccess) -> T): T? = if (reachable) action(access) else null

    fun autoplayAdds(vararg ids: String) {
        entries += ids.map { QueueEntry(it, null) }
    }

    fun replacedElsewhere(vararg ids: String) {
        entries.clear()
        entries += ids.map { QueueEntry(it, null) }
        currentIndex = 0
    }

    fun move(from: Int, to: Int) {
        entries.add(to, entries.removeAt(from))
    }

    fun removeAt(index: Int) {
        entries.removeAt(index)
    }

    fun addedFromPhone(id: String) {
        entries += QueueEntry(id, "added")
    }
}
