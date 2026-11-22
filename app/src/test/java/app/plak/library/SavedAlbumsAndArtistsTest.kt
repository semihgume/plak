package app.plak.library

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Saved albums and followed artists in the library. */
@RunWith(RobolectricTestRunner::class)
class SavedAlbumsAndArtistsTest {
    private lateinit var db: PlakDatabase
    private val clock = TestClock()
    private lateinit var repo: LibraryRepository
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        repo = LibraryRepository(db, clock)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun album(id: String, title: String = "Album $id", artistId: String? = "UC$id") =
        AlbumDetails(id, title, "Artist $id", artistId, "2001", "https://img.example/$id.jpg")

    // --- saved albums ---

    @Test
    fun `a saved album keeps its details and its songs in order`() = runBlocking<Unit> {
        repo.saveAlbum(album("MPREb_a"), listOf(song("s2"), song("s1"), song("s3")))
        val saved = repo.getSavedAlbum("MPREb_a")!!
        assertEquals(album("MPREb_a"), saved.details)
        assertEquals(listOf("s2", "s1", "s3"), saved.songs.map { it.videoId })
        assertEquals("Title s1", saved.songs[1].title)
        // The songs are in the song cache like any other.
        assertEquals(setOf("s1", "s2", "s3"), repo.getSongs(listOf("s1", "s2", "s3")).keys)
        assertNull(repo.getSavedAlbum("MPREb_other"))
    }

    @Test
    fun `saving again replaces the details and songs but keeps the save time`() = runBlocking<Unit> {
        repo.saveAlbum(album("MPREb_a"), listOf(song("s1"), song("s2"), song("s3")))
        val firstSavedAt = repo.getSavedAlbum("MPREb_a")!!.savedAt
        repo.saveAlbum(album("MPREb_a", title = "Remastered"), listOf(song("s3"), song("s4")))
        val saved = repo.getSavedAlbum("MPREb_a")!!
        assertEquals("Remastered", saved.details.title)
        assertEquals(firstSavedAt, saved.savedAt)
        assertEquals(listOf("s3", "s4"), saved.songs.map { it.videoId })
        assertEquals(1, repo.getSavedAlbums().size)
        assertEquals(2, repo.getSavedAlbums().single().songCount)
    }

    @Test
    fun `the list is most recently saved first with song counts`() = runBlocking<Unit> {
        repo.saveAlbum(album("MPREb_old"), listOf(song("a")))
        repo.saveAlbum(album("MPREb_new"), listOf(song("b"), song("c")))
        val list = repo.getSavedAlbums()
        assertEquals(listOf("MPREb_new", "MPREb_old"), list.map { it.browseId })
        assertEquals(listOf(2, 1), list.map { it.songCount })
        assertEquals("UCMPREb_new", list[0].artistId)
        assertTrue(list[0].savedAt > list[1].savedAt)
    }

    @Test
    fun `removing an album keeps its songs cached until nothing refers to them`() = runBlocking<Unit> {
        repo.saveAlbum(album("MPREb_a"), listOf(song("s1"), song("s2")))
        repo.setFavorite(song("s1"), true)
        // A saved album's songs are referenced.
        assertEquals(0, repo.deleteUnreferencedSongs())
        assertTrue(repo.removeAlbum("MPREb_a"))
        assertFalse(repo.removeAlbum("MPREb_a"))
        assertNull(repo.getSavedAlbum("MPREb_a"))
        assertEquals(setOf("s1", "s2"), repo.getSongs(listOf("s1", "s2")).keys)
        assertEquals(1, repo.deleteUnreferencedSongs())
        assertEquals(setOf("s1"), repo.getSongs(listOf("s1", "s2")).keys)
    }

    @Test
    fun `ids that are not catalog ids are refused or dropped`() = runBlocking<Unit> {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repo.saveAlbum(album("bad id/../x"), listOf(song("s1"))) }
        }
        assertTrue(repo.getSavedAlbums().isEmpty())
        repo.saveAlbum(album("MPREb_a", artistId = "not an id").copy(playlistId = "OLAK5uy_ok"), listOf(song("s1")))
        val saved = repo.getSavedAlbum("MPREb_a")!!.details
        assertNull(saved.artistId)
        assertEquals("OLAK5uy_ok", saved.playlistId)
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repo.followArtist("", "Nobody", null) }
        }
    }

    @Test
    fun `album flows emit on change`() = runBlocking<Unit> {
        val saved = FlowRecorder(scope, repo.isAlbumSaved("MPREb_a"))
        val one = FlowRecorder(scope, repo.savedAlbum("MPREb_a"))
        val list = FlowRecorder(scope, repo.savedAlbums())
        assertEquals(false, saved.next())
        assertNull(one.next())
        assertEquals(emptyList<SavedAlbumSummary>(), list.next())

        repo.saveAlbum(album("MPREb_a"), listOf(song("s1")))
        assertEquals(true, saved.next())
        assertEquals(listOf("s1"), one.next()!!.songs.map { it.videoId })
        assertEquals(listOf("MPREb_a"), list.next().map { it.browseId })

        repo.removeAlbum("MPREb_a")
        assertEquals(false, saved.next())
        assertNull(one.next())
        assertEquals(emptyList<SavedAlbumSummary>(), list.next())
        listOf(saved, one, list).forEach { it.cancel() }
    }

    // --- followed artists ---

    @Test
    fun `following keeps the first follow time and takes the newest name`() = runBlocking<Unit> {
        repo.followArtist("UCa", "Old name", "https://img.example/a.jpg")
        val first = repo.getFollowedArtists().single()
        repo.followArtist("UCa", "New name", null)
        val again = repo.getFollowedArtists().single()
        assertEquals("New name", again.name)
        assertEquals(first.followedAt, again.followedAt)
        // A missing artwork does not erase the known one.
        assertEquals("https://img.example/a.jpg", again.thumbnailUrl)
    }

    @Test
    fun `followed artists are most recently followed first and can be unfollowed`() = runBlocking<Unit> {
        repo.followArtist("UCa", "A", null)
        repo.followArtist("UCb", "B", null)
        assertEquals(listOf("UCb", "UCa"), repo.getFollowedArtists().map { it.browseId })
        assertTrue(repo.unfollowArtist("UCb"))
        assertFalse(repo.unfollowArtist("UCb"))
        assertEquals(listOf("UCa"), repo.getFollowedArtists().map { it.browseId })
    }

    @Test
    fun `artist flows emit on change`() = runBlocking<Unit> {
        val followed = FlowRecorder(scope, repo.isArtistFollowed("UCa"))
        val list = FlowRecorder(scope, repo.followedArtists())
        assertEquals(false, followed.next())
        assertEquals(emptyList<FollowedArtist>(), list.next())
        repo.followArtist("UCa", "A", null)
        assertEquals(true, followed.next())
        assertEquals(listOf("A"), list.next().map { it.name })
        repo.unfollowArtist("UCa")
        assertEquals(false, followed.next())
        assertEquals(emptyList<FollowedArtist>(), list.next())
        listOf(followed, list).forEach { it.cancel() }
    }

    @Test
    fun `albums and artists do not touch the other parts of the library`() = runBlocking<Unit> {
        val list = repo.createPlaylist("L")
        repo.addToPlaylist(list, listOf(song("p")))
        repo.setFavorite(song("f"), true)
        repo.saveAlbum(album("MPREb_a"), listOf(song("p"), song("f")))
        repo.followArtist("UCa", "A", null)
        repo.removeAlbum("MPREb_a")
        repo.unfollowArtist("UCa")
        assertEquals(listOf("p"), repo.getPlaylist(list)!!.songs.map { it.videoId })
        assertEquals(listOf("f"), repo.getFavorites().map { it.videoId })
    }
}
