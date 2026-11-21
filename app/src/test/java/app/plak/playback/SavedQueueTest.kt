package app.plak.playback

import app.plak.innertube.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SavedQueueTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun id(n: Int) = "song" + n.toString().padStart(7, '0')
    private fun song(n: Int) = Song(id(n), "Title $n", "Artist", if (n % 2 == 0) "Album" else null, "3:2$n", "https://img/$n")
    private fun songs(count: Int) = (0 until count).map(::song)

    @Test
    fun `round trip keeps songs, index, position and repeat mode`() {
        val queue = SavedQueue.of(songs(5), currentIndex = 3, positionMs = 61_000, repeatMode = 2)!!
        val decoded = SavedQueue.decode(queue.encode())
        assertEquals(queue, decoded)
        assertEquals(songs(5), decoded.toSongs())
    }

    @Test
    fun `empty queue is nothing to save`() {
        assertNull(SavedQueue.of(emptyList(), 0, 0, 0))
    }

    @Test
    fun `long queue is cut around the current song`() {
        // Current near the start: everything before it is kept, the rest is filled after it.
        var q = SavedQueue.of(songs(1000), currentIndex = 10, positionMs = 5, repeatMode = 0)!!
        assertEquals(500, q.songs.size)
        assertEquals(id(0), q.songs.first().videoId)
        assertEquals(10, q.currentIndex)
        assertEquals(5, q.positionMs)
        // Current in the middle: up to 100 before it.
        q = SavedQueue.of(songs(1000), currentIndex = 600, positionMs = 0, repeatMode = 0)!!
        assertEquals(500, q.songs.size)
        assertEquals(100, q.currentIndex)
        assertEquals(id(600), q.songs[q.currentIndex].videoId)
        assertEquals(id(500), q.songs.first().videoId)
        // Current near the end: more history is kept to fill the cap.
        q = SavedQueue.of(songs(1000), currentIndex = 990, positionMs = 0, repeatMode = 0)!!
        assertEquals(500, q.songs.size)
        assertEquals(id(999), q.songs.last().videoId)
        assertEquals(id(990), q.songs[q.currentIndex].videoId)
    }

    @Test
    fun `invalid songs are dropped and the current index follows`() {
        val text = """{"version":1,"songs":[
            {"videoId":"bad","title":"x","artists":"y"},
            {"videoId":"${id(1)}","title":"a","artists":"b"},
            {"videoId":"${id(2)}","title":"c","artists":"d"}
        ],"currentIndex":2,"positionMs":7000,"repeatMode":9}"""
        val q = SavedQueue.decode(text)
        assertEquals(listOf(id(1), id(2)), q.songs.map { it.videoId })
        assertEquals(1, q.currentIndex)
        assertEquals(7000, q.positionMs)
        assertEquals(0, q.repeatMode)
    }

    @Test
    fun `invalid current song moves to the next one at its start`() {
        val text = """{"songs":[
            {"videoId":"${id(1)}","title":"a","artists":"b"},
            {"videoId":"nope","title":"x","artists":"y"},
            {"videoId":"${id(2)}","title":"c","artists":"d"}
        ],"currentIndex":1,"positionMs":7000}"""
        val q = SavedQueue.decode(text)
        assertEquals(id(2), q.songs[q.currentIndex].videoId)
        assertEquals(0, q.positionMs)
    }

    @Test
    fun `a queue saved before the ids were kept loads with null ids`() {
        val text = """{"version":1,"songs":[
            {"videoId":"${id(1)}","title":"a","artists":"b","album":"c","durationText":"3:00","thumbnailUrl":"https://img/1"}
        ],"currentIndex":0,"positionMs":1500,"repeatMode":1}"""
        val q = SavedQueue.decode(text)
        assertEquals(listOf(Song(id(1), "a", "b", "c", "3:00", "https://img/1")), q.toSongs())
        assertEquals(1500, q.positionMs)
    }

    @Test
    fun `round trip keeps the artist and album ids`() {
        val songs = listOf(
            song(1).copy(artistId = "UCartist-1", albumId = "MPREb_album_1"),
            song(2).copy(artistId = "UCartist2"),
            song(3).copy(albumId = "MPREb_3"),
            song(4),
        )
        val queue = SavedQueue.of(songs, currentIndex = 0, positionMs = 0, repeatMode = 0)!!
        val decoded = SavedQueue.decode(queue.encode())
        assertEquals(queue, decoded)
        assertEquals(songs, decoded.toSongs())
        // Absent ids are left out of the file rather than written as null.
        assertFalse("albumId" in SavedQueue.of(listOf(song(4)), 0, 0, 0)!!.encode())
    }

    @Test
    fun `a malformed artist or album id becomes null`() {
        val long = "a".repeat(129)
        val text = """{"version":1,"songs":[
            {"videoId":"${id(1)}","title":"a","artists":"b","artistId":"UC bad","albumId":"MPREb_ok"},
            {"videoId":"${id(2)}","title":"a","artists":"b","artistId":"","albumId":"$long"},
            {"videoId":"${id(3)}","title":"a","artists":"b","artistId":"${"a".repeat(128)}","albumId":"x/y"}
        ],"currentIndex":0,"positionMs":0}"""
        val q = SavedQueue.decode(text)
        assertEquals(listOf(null to "MPREb_ok", null to null, "a".repeat(128) to null), q.songs.map { it.artistId to it.albumId })
        assertEquals(listOf(null to "MPREb_ok", null to null, "a".repeat(128) to null), q.toSongs().map { it.artistId to it.albumId })
    }

    @Test(expected = Exception::class)
    fun `unknown version is rejected`() {
        SavedQueue.decode("""{"version":99,"songs":[{"videoId":"${id(1)}","title":"a","artists":"b"}],"currentIndex":0,"positionMs":0}""")
    }

    @Test
    fun `store writes, reads and deletes`() {
        val file = folder.root.resolve("queue/queue.json")
        val store = QueueStore(file)
        assertNull(store.read())
        val q = SavedQueue.of(songs(3), 1, 2_000, 1)
        store.write(q)
        assertEquals(q, store.read())
        assertFalse(folder.root.resolve("queue/queue.json.tmp").exists())
        store.write(null)
        assertFalse(file.exists())
        assertNull(store.read())
    }

    @Test
    fun `corrupt file is reported, deleted and ignored`() {
        val file = folder.root.resolve("queue.json")
        val reports = mutableListOf<String>()
        val store = QueueStore(file) { message, _ -> reports += message }
        for (garbage in listOf("{not json", "", """{"version":1,"songs":[],"currentIndex":0,"positionMs":0}""", "[]")) {
            file.writeText(garbage)
            assertNull(store.read())
            assertFalse(file.exists())
        }
        assertEquals(4, reports.size)
        assertTrue(reports.all { "unreadable" in it })
    }
}
