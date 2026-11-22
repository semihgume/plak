package app.plak.library

import android.database.sqlite.SQLiteConstraintException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
class LibraryRepositoryTest {
    private lateinit var db: PlakDatabase
    private lateinit var dao: LibraryDao
    private val clock = TestClock()
    private lateinit var repo: LibraryRepository

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.libraryDao()
        repo = LibraryRepository(db, clock)
    }

    @After
    fun tearDown() = db.close()

    /** Positions of a playlist are exactly 0..n-1 in entry order. */
    private suspend fun assertDense(playlistId: Long) {
        val positions = dao.allEntries().filter { it.playlistId == playlistId }.map { it.position }.sorted()
        assertEquals(positions.indices.toList(), positions)
        val read = repo.getPlaylist(playlistId)!!.entries.map { it.position }
        assertEquals(positions.indices.toList(), read)
    }

    private suspend fun ids(playlistId: Long) = repo.getPlaylist(playlistId)!!.songs.map { it.videoId }

    // --- favorites ---

    @Test
    fun `favorites are newest first and liking twice keeps the first like`() = runBlocking<Unit> {
        repo.setFavorite(song("a"), true)
        repo.setFavorite(song("b"), true)
        repo.setFavorite(song("c"), true)
        val likedAtA = dao.favorite("a")!!.likedAt
        repo.setFavorite(song("a"), true)
        assertEquals(likedAtA, dao.favorite("a")!!.likedAt)
        assertEquals(listOf("c", "b", "a"), repo.getFavorites().map { it.videoId })
        assertEquals(song("a"), repo.getFavorites().last())
    }

    @Test
    fun `unlike removes the favorite but keeps the cached song`() = runBlocking<Unit> {
        repo.setFavorite(song("a"), true)
        repo.setFavorite(song("a"), false)
        assertEquals(emptyList<Any>(), repo.getFavorites())
        assertEquals("Title a", dao.song("a")!!.title)
        repo.setFavorite(song("never-liked"), false) // no-op, no crash
    }

    @Test
    fun `toggle returns the new state`() = runBlocking<Unit> {
        assertTrue(repo.toggleFavorite(song("a")))
        assertTrue(dao.favorite("a") != null)
        assertFalse(repo.toggleFavorite(song("a")))
        assertNull(dao.favorite("a"))
        assertTrue(repo.toggleFavorite(song("a")))
    }

    @Test
    fun `favorite flows emit after writes`() = runBlocking<Unit> {
        val list = FlowRecorder(this, repo.favorites())
        val idSet = FlowRecorder(this, repo.favoriteIds())
        val isA = FlowRecorder(this, repo.isFavorite("a"))
        assertEquals(emptyList<Any>(), list.next())
        assertEquals(emptySet<String>(), idSet.next())
        assertEquals(false, isA.next())

        repo.setFavorite(song("a"), true)
        assertEquals(listOf(song("a")), list.next())
        assertEquals(setOf("a"), idSet.next())
        assertEquals(true, isA.next())

        repo.setFavorite(song("b"), true)
        assertEquals(listOf(song("b"), song("a")), list.next())
        assertEquals(setOf("a", "b"), idSet.next())
        isA.assertNoMore() // still true; distinctUntilChanged swallows the repeat

        repo.toggleFavorite(song("a"))
        assertEquals(listOf(song("b")), list.next())
        assertEquals(setOf("b"), idSet.next())
        assertEquals(false, isA.next())
        listOf(list, idSet, isA).forEach { it.cancel() }
    }

    @Test
    fun `foreign keys are enforced`() = runBlocking<Unit> {
        val e = runCatching { dao.insertFavorite(FavoriteEntity("missing", 1)) }.exceptionOrNull()
        assertTrue("expected a constraint failure, got $e", e is SQLiteConstraintException)
    }

    // --- song cache ---

    @Test
    fun `song upsert takes new metadata but keeps known fields the new data lacks`() = runBlocking<Unit> {
        repo.setFavorite(song("a"), true)
        val renamed = song("a").copy(title = "New title", album = null, thumbnailUrl = null)
        repo.recordPlay(renamed)
        val stored = dao.song("a")!!
        assertEquals("New title", stored.title)
        assertEquals("Album a", stored.album)
        assertEquals("https://img.example/a.jpg", stored.thumbnailUrl)
    }

    @Test
    fun `artist and album ids are stored and read back from every list`() = runBlocking<Unit> {
        val withIds = song("a").copy(artistId = "UCartistA", albumId = "MPREb_albumA")
        repo.setFavorite(withIds, true)
        val p = repo.createPlaylist("p")
        repo.addToPlaylist(p, listOf(withIds))
        repo.recordPlay(withIds)
        assertEquals(withIds, repo.getFavorites().single())
        assertEquals(withIds, repo.getPlaylist(p)!!.songs.single())
        assertEquals(withIds, repo.getRecentlyPlayed(10).single())
        assertEquals(withIds, repo.getSongs(listOf("a")).getValue("a"))
    }

    @Test
    fun `saving a song again without ids keeps the stored ids`() = runBlocking<Unit> {
        repo.setFavorite(song("a").copy(artistId = "UCartistA", albumId = "MPREb_albumA"), true)
        // Every write path, each from a source that does not know the ids.
        val writes = listOf<suspend () -> Unit>(
            { repo.recordPlay(song("a").copy(title = "Renamed")) },
            { repo.addToPlaylist(repo.createPlaylist("p"), listOf(song("a").copy(title = "In playlist"))) },
            { repo.setSongPinned(song("a").copy(title = "Pinned"), true) },
            { repo.setFavorite(song("a").copy(title = "Liked again"), true) },
        )
        for ((write, title) in writes.zip(listOf("Renamed", "In playlist", "Pinned", "Liked again"))) {
            write()
            val stored = repo.getSongs(listOf("a")).getValue("a")
            assertEquals(title, stored.title) // the other fields keep their rule: the new title wins
            assertEquals("UCartistA", stored.artistId)
            assertEquals("MPREb_albumA", stored.albumId)
        }
    }

    @Test
    fun `new ids replace stored ones, each field on its own`() = runBlocking<Unit> {
        repo.recordPlay(song("a").copy(artistId = "UCold", albumId = "MPREb_old"))
        repo.recordPlay(song("a").copy(artistId = "UCnew"))
        assertEquals("UCnew" to "MPREb_old", dao.song("a")!!.let { it.artistId to it.albumId })
        repo.recordPlay(song("a").copy(albumId = "MPREb_new"))
        assertEquals("UCnew" to "MPREb_new", dao.song("a")!!.let { it.artistId to it.albumId })
        repo.recordPlay(song("a").copy(artistId = "UCthird", albumId = "MPREb_third"))
        assertEquals("UCthird" to "MPREb_third", dao.song("a")!!.let { it.artistId to it.albumId })

        // A song first saved without ids gains them later, again one field at a time.
        repo.recordPlay(song("b"))
        assertEquals(null to null, dao.song("b")!!.let { it.artistId to it.albumId })
        repo.recordPlay(song("b").copy(albumId = "MPREb_b"))
        assertEquals(null to "MPREb_b", dao.song("b")!!.let { it.artistId to it.albumId })
    }

    @Test
    fun `unreferenced songs are only deleted on request`() = runBlocking<Unit> {
        repo.setFavorite(song("fav"), true)
        val p = repo.createPlaylist("p")
        repo.addToPlaylist(p, listOf(song("listed")))
        repo.recordPlay(song("played"))
        repo.setFavorite(song("unliked"), true)
        repo.setFavorite(song("unliked"), false)
        assertEquals(4, dao.allSongs().size) // unliking does not delete the cached song
        assertEquals(1, repo.deleteUnreferencedSongs())
        assertEquals(setOf("fav", "listed", "played"), dao.allSongs().map { it.videoId }.toSet())
        repo.clearHistory()
        assertEquals(1, repo.deleteUnreferencedSongs())
        assertEquals(setOf("fav", "listed"), dao.allSongs().map { it.videoId }.toSet())
        assertEquals(0, repo.deleteUnreferencedSongs())
    }

    // --- playlists ---

    @Test
    fun `playlist names are trimmed, blank names rejected, duplicates allowed`() = runBlocking<Unit> {
        val a = repo.createPlaylist("  Road trip \n")
        val b = repo.createPlaylist("Road trip")
        assertNotEquals(a, b)
        assertEquals(listOf("Road trip", "Road trip"), repo.getPlaylists().map { it.name })
        val blank = runCatching { repo.createPlaylist(" \t ") }.exceptionOrNull()
        assertTrue(blank is IllegalArgumentException)
        assertEquals("Playlist name must not be blank", blank!!.message)
        assertTrue(runCatching { repo.createPlaylist("") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals(2, repo.getPlaylists().size)
    }

    @Test
    fun `rename trims, rejects blank and unknown ids`() = runBlocking<Unit> {
        val id = repo.createPlaylist("old")
        repo.renamePlaylist(id, "  new ")
        assertEquals("new", repo.getPlaylist(id)!!.name)
        assertTrue(runCatching { repo.renamePlaylist(id, "  ") }.exceptionOrNull() is IllegalArgumentException)
        assertEquals("new", repo.getPlaylist(id)!!.name)
        val missing = runCatching { repo.renamePlaylist(999, "x") }.exceptionOrNull()
        assertTrue(missing is PlaylistNotFoundException)
        assertEquals(999L, (missing as PlaylistNotFoundException).playlistId)
    }

    @Test
    fun `add appends with dense positions and keeps duplicates as separate entries`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        repo.addToPlaylist(id, listOf(song("a"), song("b")))
        repo.addToPlaylist(id, listOf(song("a"), song("c"), song("a")))
        assertEquals(listOf("a", "b", "a", "c", "a"), ids(id))
        assertDense(id)
        val entries = repo.getPlaylist(id)!!.entries
        assertEquals(5, entries.map { it.entryId }.toSet().size)
        repo.addToPlaylist(id, emptyList())
        assertEquals(5, ids(id).size)
    }

    @Test
    fun `adding to a missing playlist throws and writes nothing`() = runBlocking<Unit> {
        val e = runCatching { repo.addToPlaylist(42, listOf(song("a"))) }.exceptionOrNull()
        assertTrue(e is PlaylistNotFoundException)
        assertNull(dao.song("a"))
    }

    @Test
    fun `remove from the middle closes the gap`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        repo.addToPlaylist(id, listOf(song("a"), song("b"), song("c"), song("b"), song("d")))
        val secondB = repo.getPlaylist(id)!!.entries[3]
        assertEquals("b", secondB.song.videoId)
        assertTrue(repo.removeFromPlaylist(secondB.entryId))
        assertEquals(listOf("a", "b", "c", "d"), ids(id))
        assertDense(id)
        assertTrue(repo.removeFromPlaylist(repo.getPlaylist(id)!!.entries[0].entryId))
        assertEquals(listOf("b", "c", "d"), ids(id))
        assertDense(id)
        assertTrue(repo.removeFromPlaylist(repo.getPlaylist(id)!!.entries[2].entryId))
        assertEquals(listOf("b", "c"), ids(id))
        assertDense(id)
        assertFalse(repo.removeFromPlaylist(secondB.entryId))
    }

    @Test
    fun `restore puts the entry back at its position with its added time`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        repo.addToPlaylist(id, listOf(song("a")))
        clock.now += 500
        repo.addToPlaylist(id, listOf(song("b"), song("c"), song("d")))
        val before = repo.getPlaylist(id)!!.entries
        val removed = repo.takeFromPlaylist(before[1].entryId)!!
        assertEquals(listOf("a", "c", "d"), ids(id))
        assertEquals(1, removed.position)
        assertEquals(before[1].addedAt, removed.addedAt)
        assertEquals(song("b"), removed.song)

        assertTrue(repo.restoreToPlaylist(removed))
        val after = repo.getPlaylist(id)!!.entries
        assertEquals(listOf("a", "b", "c", "d"), after.map { it.song.videoId })
        assertEquals(before.map { it.addedAt }, after.map { it.addedAt })
        assertDense(id)
    }

    @Test
    fun `restore of the first and the last entry`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        repo.addToPlaylist(id, listOf(song("a"), song("b"), song("c")))
        val first = repo.takeFromPlaylist(repo.getPlaylist(id)!!.entries[0].entryId)!!
        assertTrue(repo.restoreToPlaylist(first))
        val last = repo.takeFromPlaylist(repo.getPlaylist(id)!!.entries[2].entryId)!!
        assertTrue(repo.restoreToPlaylist(last))
        assertEquals(listOf("a", "b", "c"), ids(id))
        assertDense(id)
    }

    @Test
    fun `restore into a playlist that changed meanwhile clamps and keeps it dense`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        repo.addToPlaylist(id, listOf(song("a"), song("b"), song("c"), song("d")))
        val removed = repo.takeFromPlaylist(repo.getPlaylist(id)!!.entries[3].entryId)!!
        repo.removeFromPlaylist(repo.getPlaylist(id)!!.entries[0].entryId)
        repo.removeFromPlaylist(repo.getPlaylist(id)!!.entries[0].entryId)
        assertEquals(listOf("c"), ids(id))
        assertTrue(repo.restoreToPlaylist(removed))
        assertEquals(listOf("c", "d"), ids(id))
        assertDense(id)

        // An insert in the middle of a longer playlist shifts the rest down.
        repo.addToPlaylist(id, listOf(song("e"), song("f")))
        val second = repo.takeFromPlaylist(repo.getPlaylist(id)!!.entries[1].entryId)!!
        repo.addToPlaylist(id, listOf(song("g")))
        assertTrue(repo.restoreToPlaylist(second))
        assertEquals(listOf("c", "d", "e", "f", "g"), ids(id))
        assertDense(id)
    }

    @Test
    fun `restore into a deleted playlist does nothing`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        repo.addToPlaylist(id, listOf(song("a"), song("b")))
        val removed = repo.takeFromPlaylist(repo.getPlaylist(id)!!.entries[0].entryId)!!
        repo.deletePlaylist(id)
        assertFalse(repo.restoreToPlaylist(removed))
        assertNull(repo.getPlaylist(id))
        assertTrue(dao.allEntries().isEmpty())
    }

    @Test
    fun `taking a missing entry returns null`() = runBlocking<Unit> {
        assertNull(repo.takeFromPlaylist(12345))
    }

    @Test
    fun `restore brings the song row back when it was pruned`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        repo.addToPlaylist(id, listOf(song("a")))
        val removed = repo.takeFromPlaylist(repo.getPlaylist(id)!!.entries[0].entryId)!!
        repo.deleteUnreferencedSongs()
        assertNull(dao.song("a"))
        assertTrue(repo.restoreToPlaylist(removed))
        assertEquals(listOf(song("a")), repo.getPlaylist(id)!!.songs)
    }

    @Test
    fun `move down, up, to the ends and onto itself`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        repo.addToPlaylist(id, listOf("a", "b", "c", "d", "e").map(::song))
        repo.moveInPlaylist(id, 1, 3)
        assertEquals(listOf("a", "c", "d", "b", "e"), ids(id))
        assertDense(id)
        repo.moveInPlaylist(id, 3, 0)
        assertEquals(listOf("b", "a", "c", "d", "e"), ids(id))
        assertDense(id)
        repo.moveInPlaylist(id, 0, 4)
        assertEquals(listOf("a", "c", "d", "e", "b"), ids(id))
        repo.moveInPlaylist(id, 4, 0)
        assertEquals(listOf("b", "a", "c", "d", "e"), ids(id))
        val before = repo.getPlaylist(id)
        repo.moveInPlaylist(id, 2, 2)
        assertEquals(before, repo.getPlaylist(id))
        assertDense(id)
    }

    @Test
    fun `moving one of two duplicates moves that entry only`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        repo.addToPlaylist(id, listOf("x", "a", "x", "b").map(::song))
        val firstX = repo.getPlaylist(id)!!.entries[0].entryId
        repo.moveInPlaylist(id, 0, 3)
        val entries = repo.getPlaylist(id)!!.entries
        assertEquals(listOf("a", "x", "b", "x"), entries.map { it.song.videoId })
        assertEquals(firstX, entries[3].entryId)
        assertDense(id)
    }

    @Test
    fun `move rejects positions out of range and unknown playlists`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        repo.addToPlaylist(id, listOf("a", "b").map(::song))
        for ((from, to) in listOf(-1 to 0, 0 to 2, 2 to 0, 0 to -1)) {
            val e = runCatching { repo.moveInPlaylist(id, from, to) }.exceptionOrNull()
            assertTrue("$from -> $to gave $e", e is IndexOutOfBoundsException)
        }
        assertEquals(listOf("a", "b"), ids(id))
        assertTrue(runCatching { repo.moveInPlaylist(7, 0, 0) }.exceptionOrNull() is PlaylistNotFoundException)
    }

    @Test
    fun `random edits keep positions dense and match a list model`() = runBlocking<Unit> {
        val random = Random(1234)
        val id = repo.createPlaylist("fuzz")
        val model = mutableListOf<String>()
        repeat(300) {
            when {
                model.size < 3 || random.nextInt(3) == 0 -> {
                    val batch = List(random.nextInt(1, 4)) { "s${random.nextInt(10)}" }
                    repo.addToPlaylist(id, batch.map(::song))
                    model += batch
                }
                random.nextBoolean() -> {
                    val pos = random.nextInt(model.size)
                    repo.removeFromPlaylist(repo.getPlaylist(id)!!.entries[pos].entryId)
                    model.removeAt(pos)
                }
                else -> {
                    val from = random.nextInt(model.size)
                    val to = random.nextInt(model.size)
                    repo.moveInPlaylist(id, from, to)
                    model.add(to, model.removeAt(from))
                }
            }
        }
        assertEquals(model, ids(id))
        assertDense(id)
    }

    @Test
    fun `deleting a playlist cascades to its entries only`() = runBlocking<Unit> {
        val keep = repo.createPlaylist("keep")
        val drop = repo.createPlaylist("drop")
        repo.addToPlaylist(keep, listOf(song("a")))
        repo.addToPlaylist(drop, listOf(song("a"), song("b")))
        assertTrue(repo.deletePlaylist(drop))
        assertFalse(repo.deletePlaylist(drop))
        assertNull(repo.getPlaylist(drop))
        assertEquals(listOf(keep), dao.allEntries().map { it.playlistId }.distinct())
        assertEquals(listOf("a"), ids(keep))
        assertTrue(dao.song("b") != null) // songs are not deleted implicitly
    }

    @Test
    fun `summaries carry counts, up to four distinct thumbnails and recency order`() = runBlocking<Unit> {
        val first = repo.createPlaylist("first")
        val second = repo.createPlaylist("second")
        repo.addToPlaylist(first, listOf(song("a"), song("a"), song("n", thumbnail = false), song("b"), song("c"), song("d"), song("e")))
        repo.addToPlaylist(second, listOf(song("z")))
        val empty = repo.createPlaylist("empty")

        var summaries = repo.getPlaylists()
        assertEquals(listOf(empty, second, first), summaries.map { it.id })
        val firstSummary = summaries.single { it.id == first }
        assertEquals(7, firstSummary.songCount)
        assertEquals(listOf("a", "b", "c", "d").map { "https://img.example/$it.jpg" }, firstSummary.thumbnailUrls)
        assertEquals(0, summaries.single { it.id == empty }.songCount)
        assertEquals(emptyList<String>(), summaries.single { it.id == empty }.thumbnailUrls)

        repo.moveInPlaylist(first, 6, 0) // touching a playlist moves it to the top
        summaries = repo.getPlaylists()
        assertEquals(listOf(first, empty, second), summaries.map { it.id })
        assertEquals("https://img.example/e.jpg", summaries[0].thumbnailUrls[0])
    }

    @Test
    fun `playlist flows emit after writes`() = runBlocking<Unit> {
        val id = repo.createPlaylist("p")
        val one = FlowRecorder(this, repo.playlist(id))
        val all = FlowRecorder(this, repo.playlists())
        assertEquals(emptyList<Any>(), one.next()!!.entries)
        assertEquals(listOf(0), all.next().map { it.songCount })

        repo.addToPlaylist(id, listOf(song("a"), song("b")))
        assertEquals(listOf("a", "b"), one.next()!!.songs.map { it.videoId })
        assertEquals(listOf(2), all.next().map { it.songCount })

        repo.moveInPlaylist(id, 1, 0)
        assertEquals(listOf("b", "a"), one.next()!!.songs.map { it.videoId })
        assertEquals("https://img.example/b.jpg", all.next().single().thumbnailUrls.first())

        repo.renamePlaylist(id, "renamed")
        assertEquals("renamed", one.next()!!.name)
        assertEquals("renamed", all.next().single().name)

        repo.deletePlaylist(id)
        assertNull(one.next())
        assertEquals(emptyList<Any>(), all.next())
        one.cancel()
        all.cancel()
    }

    // --- history ---

    @Test
    fun `recently played is distinct, newest first and limited`() = runBlocking<Unit> {
        repo.recordPlay(song("a"), playedAt = 10)
        repo.recordPlay(song("b"), playedAt = 20)
        repo.recordPlay(song("a"), playedAt = 30)
        repo.recordPlay(song("c"), playedAt = 25)
        repo.recordPlay(song("d"), playedAt = 5) // recorded late with an old time
        assertEquals(listOf("a", "c", "b", "d"), repo.getRecentlyPlayed(10).map { it.videoId })
        assertEquals(listOf("a", "c"), repo.getRecentlyPlayed(2).map { it.videoId })
        assertEquals(5, dao.allHistory().size) // one row per play
        assertTrue(runCatching { repo.getRecentlyPlayed(0) }.exceptionOrNull() is IllegalArgumentException)
        assertThrows(IllegalArgumentException::class.java) { repo.recentlyPlayed(-1) }
    }

    @Test
    fun `history is pruned to the newest plays`() = runBlocking<Unit> {
        val small = LibraryRepository(db, clock, historyLimit = 5)
        for (t in 1..8L) small.recordPlay(song("s$t"), playedAt = t * 100)
        small.recordPlay(song("old"), playedAt = 1) // older than everything kept: dropped at once
        assertEquals(listOf(400L, 500L, 600L, 700L, 800L), dao.allHistory().map { it.playedAt })
        assertEquals(listOf("s8", "s7", "s6", "s5", "s4"), small.getRecentlyPlayed(10).map { it.videoId })
        assertEquals(50_000, LibraryRepository.HISTORY_LIMIT)
    }

    @Test
    fun `clear history empties it`() = runBlocking<Unit> {
        repo.recordPlay(song("a"))
        repo.clearHistory()
        assertEquals(emptyList<Any>(), repo.getRecentlyPlayed(10))
    }

    @Test
    fun `recently played flow emits after writes`() = runBlocking<Unit> {
        val recent = FlowRecorder(this, repo.recentlyPlayed(2))
        assertEquals(emptyList<Any>(), recent.next())
        repo.recordPlay(song("a"))
        assertEquals(listOf("a"), recent.next().map { it.videoId })
        repo.recordPlay(song("b"))
        assertEquals(listOf("b", "a"), recent.next().map { it.videoId })
        repo.recordPlay(song("c"))
        assertEquals(listOf("c", "b"), recent.next().map { it.videoId })
        repo.recordPlay(song("b"))
        assertEquals(listOf("b", "c"), recent.next().map { it.videoId })
        repo.clearHistory()
        assertEquals(emptyList<Any>(), recent.next())
        recent.cancel()
    }
}
