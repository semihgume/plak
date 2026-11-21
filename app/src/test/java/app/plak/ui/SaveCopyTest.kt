package app.plak.ui

import app.plak.catalog.PLAYLIST_SONG_LIMIT
import app.plak.catalog.collectPlaylistSongs
import app.plak.innertube.NetworkException
import app.plak.innertube.Song
import app.plak.innertube.SongsPage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SaveCopyTest {
    private val catalog = FakeCatalog()

    /** Records what would have been written to the library. */
    private val written = mutableListOf<Pair<String, List<Song>>>()
    private var writeError: Exception? = null
    private val writer = PlaylistWriter { name, songs ->
        writeError?.let { throw it }
        written += name to songs
        41L + written.size
    }

    private fun event(vm: SaveCopyViewModel): SaveCopyEvent = runBlocking { withTimeout(5_000) { vm.events.first() } }

    // --- collectPlaylistSongs ---

    @Test
    fun `collecting loads every remaining page in order`() = runBlocking {
        catalog.continuationHandler = { c ->
            when (c) {
                "c1" -> SongsPage(songs(3..4), 1, "c2")
                "c2" -> SongsPage(songs(5..5), 0, null)
                else -> error(c)
            }
        }
        val collected = collectPlaylistSongs(catalog, songs(1..2), "c1")
        assertEquals(songs(1..5), collected.songs)
        assertFalse(collected.truncated)
    }

    @Test
    fun `collecting stops at the limit and says the list was cut`() = runBlocking {
        var page = 0
        catalog.continuationHandler = {
            page++
            SongsPage(songs(page * 100 + 1..page * 100 + 100), 0, "next")
        }
        val collected = collectPlaylistSongs(catalog, songs(1..100), "c1", limit = 250)
        assertEquals(250, collected.songs.size)
        assertTrue(collected.truncated)
        // Pages are loaded only until the limit is reached.
        assertEquals(2, page)
    }

    @Test
    fun `a list of exactly the limit is not reported as cut`() = runBlocking {
        catalog.continuationHandler = { SongsPage(songs(101..200), 0, null) }
        val collected = collectPlaylistSongs(catalog, songs(1..100), "c1", limit = 200)
        assertEquals(200, collected.songs.size)
        assertFalse(collected.truncated)
    }

    @Test
    fun `a failing page fails the whole collection`() = runBlocking {
        catalog.continuationHandler = { c -> if (c == "c1") SongsPage(songs(3..4), 0, "c2") else throw NetworkException("offline") }
        try {
            collectPlaylistSongs(catalog, songs(1..2), "c1")
            fail("expected a failure")
        } catch (e: NetworkException) {
            // expected
        }
    }

    // --- SaveCopyViewModel ---

    @Test
    fun `an album is saved as a new playlist with its songs`() {
        val vm = SaveCopyViewModel(catalog, writer, testScope())
        vm.save(SaveCopyViewModel.albumKey("MPREb_1"), "  Album  ", songs(1..3))

        assertEquals(listOf("  Album  " to songs(1..3)), written)
        assertEquals(SaveCopyEvent.Saved("Album", 42L, 3, truncated = false), event(vm))
        assertTrue(vm.saving.value.isEmpty())
        assertTrue(catalog.calls.isEmpty())
    }

    @Test
    fun `a playlist with further pages is saved whole`() {
        catalog.continuationHandler = { SongsPage(songs(3..5), 0, null) }
        val vm = SaveCopyViewModel(catalog, writer, testScope())
        vm.save(SaveCopyViewModel.playlistKey("PL1"), "Mix", songs(1..2), continuation = "c1")

        assertEquals(listOf("Mix" to songs(1..5)), written)
        assertEquals(SaveCopyEvent.Saved("Mix", 42L, 5, truncated = false), event(vm))
    }

    @Test
    fun `a playlist longer than the limit is saved up to the limit`() {
        var next = 0
        catalog.continuationHandler = {
            val start = 101 + next * 100
            next++
            SongsPage(songs(start until start + 100), 0, "more")
        }
        val vm = SaveCopyViewModel(catalog, writer, testScope())
        vm.save(SaveCopyViewModel.playlistKey("PL1"), "Huge", songs(1..100), continuation = "c1")

        assertEquals(PLAYLIST_SONG_LIMIT, written.single().second.size)
        assertEquals(songs(1..PLAYLIST_SONG_LIMIT), written.single().second)
        assertEquals(SaveCopyEvent.Saved("Huge", 42L, PLAYLIST_SONG_LIMIT, truncated = true), event(vm))
    }

    @Test
    fun `when a page cannot be loaded nothing is created`() {
        catalog.continuationHandler = { throw NetworkException("offline") }
        val vm = SaveCopyViewModel(catalog, writer, testScope())
        vm.save(SaveCopyViewModel.playlistKey("PL1"), "Mix", songs(1..2), continuation = "c1")

        assertTrue(written.isEmpty())
        assertEquals(SaveCopyEvent.LoadFailed("Mix"), event(vm))
        assertTrue(vm.saving.value.isEmpty())
    }

    @Test
    fun `a failed library write is reported`() {
        writeError = IllegalStateException("disk full")
        val vm = SaveCopyViewModel(catalog, writer, testScope())
        vm.save(SaveCopyViewModel.albumKey("MPREb_1"), "Album", songs(1..3))

        assertEquals(SaveCopyEvent.WriteFailed("Album", "disk full"), event(vm))
        assertTrue(vm.saving.value.isEmpty())
    }

    @Test
    fun `a playlist whose pages hold no playable songs is not saved`() {
        catalog.continuationHandler = { SongsPage(emptyList(), unavailableCount = 5, continuation = null) }
        val vm = SaveCopyViewModel(catalog, writer, testScope())
        vm.save(SaveCopyViewModel.playlistKey("PL1"), "Gone", emptyList(), continuation = "c1")

        assertTrue(written.isEmpty())
        assertEquals(SaveCopyEvent.NoSongs("Gone"), event(vm))
    }

    @Test
    fun `a source being saved is not saved twice at once`() {
        val gate = CompletableDeferred<SongsPage>()
        catalog.continuationHandler = { gate.await() }
        val vm = SaveCopyViewModel(catalog, writer, testScope())
        val key = SaveCopyViewModel.playlistKey("PL1")

        vm.save(key, "Mix", songs(1..2), continuation = "c1")
        assertEquals(setOf(key), vm.saving.value)
        vm.save(key, "Mix", songs(1..2), continuation = "c1")
        assertEquals(1, catalog.calls.size)

        gate.complete(SongsPage(songs(3..3), 0, null))
        assertEquals(1, written.size)
        assertTrue(vm.saving.value.isEmpty())
    }
}
