package app.plak.library

import app.plak.downloads.DownloadPlanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The library side of downloads: pins, what they make wanted, and how they live with the rest. */
@RunWith(RobolectricTestRunner::class)
class DownloadPinsTest {
    private lateinit var db: PlakDatabase
    private lateinit var dao: LibraryDao
    private val clock = TestClock()
    private lateinit var repo: LibraryRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        dao = db.libraryDao()
        repo = LibraryRepository(db, clock)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private suspend fun wanted(downloadLiked: Boolean) = DownloadPlanner.wanted(repo.getDownloadSources(), downloadLiked)

    @Test
    fun `pinning a song stores its metadata and pinning twice keeps one pin`() = runBlocking<Unit> {
        repo.setSongPinned(song("a"), true)
        repo.setSongPinned(song("a").copy(title = "Renamed"), true)
        assertEquals(listOf("a"), dao.pinnedSongIds())
        assertEquals("Renamed", repo.getSongs(listOf("a"))["a"]!!.title)
        repo.setSongPinned(song("a"), false)
        repo.setSongPinned(song("never"), false)
        assertEquals(emptyList<String>(), dao.pinnedSongIds())
    }

    @Test
    fun `wanted songs follow pins, pinned playlists and likes`() = runBlocking<Unit> {
        val list = repo.createPlaylist("Araba")
        repo.addToPlaylist(list, listOf(song("p1"), song("p2"), song("p1")))
        repo.setFavorite(song("liked"), true)
        repo.setSongPinned(song("solo"), true)
        assertEquals(setOf("solo"), wanted(downloadLiked = false))

        repo.setPlaylistPinned(list, true)
        assertEquals(setOf("solo", "p1", "p2"), wanted(downloadLiked = false))
        assertEquals(setOf("solo", "p1", "p2", "liked"), wanted(downloadLiked = true))

        // A song added later to a pinned playlist is wanted too; a removed one is not.
        repo.addToPlaylist(list, listOf(song("p3")))
        assertTrue("p3" in wanted(false))
        val p2 = repo.getPlaylist(list)!!.entries.first { it.song.videoId == "p2" }
        repo.removeFromPlaylist(p2.entryId)
        assertFalse("p2" in wanted(false))
        // One of two slots of the same song removed: still in the playlist, still wanted.
        repo.removeFromPlaylist(repo.getPlaylist(list)!!.entries.first { it.song.videoId == "p1" }.entryId)
        assertTrue("p1" in wanted(false))

        repo.setFavorite(song("liked"), false)
        assertEquals(setOf("solo", "p1", "p3"), wanted(downloadLiked = true))
    }

    @Test
    fun `deleting a pinned playlist removes its pin and its songs from what is wanted`() = runBlocking<Unit> {
        val list = repo.createPlaylist("Gone")
        repo.addToPlaylist(list, listOf(song("x")))
        repo.setPlaylistPinned(list, true)
        assertEquals(setOf("x"), wanted(false))
        repo.deletePlaylist(list)
        assertEquals(emptySet<String>(), wanted(false))
        assertEquals(emptySet<Long>(), FlowRecorder(scope, repo.pinnedPlaylistIds()).next())
    }

    @Test
    fun `pinning a playlist that does not exist fails, unpinning it does nothing`() = runBlocking<Unit> {
        assertThrows(PlaylistNotFoundException::class.java) { runBlocking { repo.setPlaylistPinned(99, true) } }
        repo.setPlaylistPinned(99, false)
        assertEquals(emptySet<Long>(), FlowRecorder(scope, repo.pinnedPlaylistIds()).next())
    }

    @Test
    fun `pin flows emit on change`() = runBlocking<Unit> {
        val songs = FlowRecorder(scope, repo.pinnedSongIds())
        val lists = FlowRecorder(scope, repo.pinnedPlaylistIds())
        val sources = FlowRecorder(scope, repo.downloadSources())
        assertEquals(emptySet<String>(), songs.next())
        assertEquals(emptySet<Long>(), lists.next())
        assertEquals(DownloadSources(emptySet(), emptySet(), emptySet()), sources.next())

        repo.setSongPinned(song("a"), true)
        assertEquals(setOf("a"), songs.next())
        assertEquals(setOf("a"), sources.next().pinnedSongIds)

        val list = repo.createPlaylist("L")
        repo.addToPlaylist(list, listOf(song("b")))
        repo.setPlaylistPinned(list, true)
        assertEquals(setOf(list), lists.next())
        var latest = sources.next()
        while (latest.pinnedPlaylistSongIds.isEmpty()) latest = sources.next()
        assertEquals(setOf("b"), latest.pinnedPlaylistSongIds)

        repo.setFavorite(song("c"), true)
        while (latest.likedSongIds.isEmpty()) latest = sources.next()
        assertEquals(setOf("c"), latest.likedSongIds)
        listOf(songs, lists, sources).forEach { it.cancel() }
    }

    @Test
    fun `unpin all clears song and playlist pins but not the library`() = runBlocking<Unit> {
        val list = repo.createPlaylist("L")
        repo.addToPlaylist(list, listOf(song("b")))
        repo.setPlaylistPinned(list, true)
        repo.setSongPinned(song("a"), true)
        repo.setFavorite(song("c"), true)
        repo.unpinAll()
        assertEquals(DownloadSources(emptySet(), emptySet(), setOf("c")), repo.getDownloadSources())
        assertEquals(listOf("b"), repo.getPlaylist(list)!!.songs.map { it.videoId })
    }

    private val albumA = AlbumDetails("MPREb_a", "Album", "Artist", null, null, null)

    @Test
    fun `a pinned album's songs are wanted, following the album's song list`() = runBlocking<Unit> {
        repo.saveAlbum(albumA, listOf(song("a1"), song("a2")))
        assertEquals(emptySet<String>(), wanted(false))
        repo.setAlbumPinned("MPREb_a", true)
        assertEquals(setOf("a1", "a2"), wanted(false))
        assertEquals(setOf("a1", "a2"), repo.getDownloadSources().pinnedAlbumSongIds)
        // Saved again with another song list: the pin stays and follows the new songs.
        repo.saveAlbum(albumA, listOf(song("a2"), song("a3")))
        assertEquals(setOf("a2", "a3"), wanted(false))
        repo.setAlbumPinned("MPREb_a", false)
        assertEquals(emptySet<String>(), wanted(false))
    }

    @Test
    fun `removing a pinned album from the library unpins it and nothing of it stays wanted`() = runBlocking<Unit> {
        repo.saveAlbum(albumA, listOf(song("a1"), song("both")))
        repo.setSongPinned(song("both"), true)
        repo.setAlbumPinned("MPREb_a", true)
        assertEquals(setOf("a1", "both"), wanted(false))
        repo.removeAlbum("MPREb_a")
        // Only what something else wants stays.
        assertEquals(setOf("both"), wanted(false))
        assertEquals(emptyList<String>(), dao.allSavedAlbumSongs().map { it.videoId })
        assertEquals(emptySet<String>(), FlowRecorder(scope, repo.pinnedAlbumIds()).next())
        // Saving it again does not bring the old pin back.
        repo.saveAlbum(albumA, listOf(song("a1")))
        assertEquals(setOf("both"), wanted(false))
    }

    @Test
    fun `pinning an album that is not saved fails, unpinning it does nothing`() = runBlocking<Unit> {
        assertThrows(AlbumNotFoundException::class.java) { runBlocking { repo.setAlbumPinned("MPREb_none", true) } }
        repo.setAlbumPinned("MPREb_none", false)
        assertEquals(emptySet<String>(), FlowRecorder(scope, repo.pinnedAlbumIds()).next())
    }

    @Test
    fun `album pin flows emit on change and unpin all clears album pins`() = runBlocking<Unit> {
        val albums = FlowRecorder(scope, repo.pinnedAlbumIds())
        val sources = FlowRecorder(scope, repo.downloadSources())
        assertEquals(emptySet<String>(), albums.next())
        assertEquals(DownloadSources(emptySet(), emptySet(), emptySet(), emptySet()), sources.next())
        repo.saveAlbum(albumA, listOf(song("a1")))
        repo.setAlbumPinned("MPREb_a", true)
        assertEquals(setOf("MPREb_a"), albums.next())
        var latest = sources.next()
        while (latest.pinnedAlbumSongIds.isEmpty()) latest = sources.next()
        assertEquals(setOf("a1"), latest.pinnedAlbumSongIds)

        repo.unpinAll()
        assertEquals(emptySet<String>(), albums.next())
        assertEquals(DownloadSources(emptySet(), emptySet(), emptySet(), emptySet()), repo.getDownloadSources())
        // The album itself stays saved.
        assertEquals(listOf("a1"), repo.getSavedAlbum("MPREb_a")!!.songs.map { it.videoId })
        listOf(albums, sources).forEach { it.cancel() }
    }

    @Test
    fun `a pinned song is not deleted as unreferenced`() = runBlocking<Unit> {
        repo.setSongPinned(song("pinned"), true)
        repo.recordPlay(song("played"))
        repo.clearHistory()
        assertEquals(1, repo.deleteUnreferencedSongs())
        assertEquals(listOf("pinned"), dao.allSongs().map { it.videoId })
        repo.setSongPinned(song("pinned"), false)
        assertEquals(1, repo.deleteUnreferencedSongs())
    }

    @Test
    fun `songs are looked up in chunks the old SQLite accepts`() = runBlocking<Unit> {
        val ids = (0 until 1_000).map { "id$it" }
        ids.forEach { repo.setSongPinned(song(it), true) }
        val found = repo.getSongs(ids + "missing")
        assertEquals(1_000, found.size)
        assertEquals("Title id999", found["id999"]!!.title)
    }

    @Test
    fun `the backup format does not carry pins`() = runBlocking<Unit> {
        repo.setSongPinned(song("a"), true)
        val list = repo.createPlaylist("L")
        repo.setPlaylistPinned(list, true)
        val exported = LibraryBackup(db, clock).export()
        val root = kotlinx.serialization.json.Json.parseToJsonElement(exported).jsonObject
        assertEquals(
            setOf("format", "version", "exportedAt", "songs", "favorites", "playlists", "history", "albums", "artists"),
            root.keys,
        )
        assertFalse(exported.contains("pinned"))
    }
}
