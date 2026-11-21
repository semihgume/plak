package app.plak.library

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LibraryBackupTest {
    private val clock = TestClock()
    private lateinit var source: PlakDatabase
    private lateinit var target: PlakDatabase

    @Before
    fun setUp() {
        source = inMemoryDatabase()
        target = inMemoryDatabase()
    }

    @After
    fun tearDown() {
        source.close()
        target.close()
    }

    private fun repo(db: PlakDatabase) = LibraryRepository(db, clock)
    private fun backup(db: PlakDatabase) = LibraryBackup(db, clock)

    /** Export without the export time, for comparing library contents. */
    private suspend fun contents(db: PlakDatabase): BackupFile =
        LibraryBackup.parse(backup(db).export()).copy(exportedAt = 0)

    private suspend fun populate(db: PlakDatabase) {
        val r = repo(db)
        r.setFavorite(song("a"), true)
        r.setFavorite(song("b", thumbnail = false), true)
        val mix = r.createPlaylist("Mix")
        r.addToPlaylist(mix, listOf(song("a"), song("c"), song("a")))
        r.moveInPlaylist(mix, 2, 0)
        r.createPlaylist("Empty")
        r.recordPlay(song("c"), playedAt = 100)
        r.recordPlay(song("d"), playedAt = 200)
        r.recordPlay(song("c"), playedAt = 300)
    }

    @Test
    fun `export has the documented shape`() = runBlocking<Unit> {
        populate(source)
        val root = Json.parseToJsonElement(backup(source).export()).jsonObject
        assertEquals(JsonPrimitive("plak-library"), root["format"])
        assertEquals(JsonPrimitive(1), root["version"])
        for (key in listOf("exportedAt", "songs", "favorites", "playlists", "history")) {
            assertTrue("missing $key", key in root)
        }
        val file = contents(source)
        assertEquals(listOf("a", "b", "c", "d"), file.songs.map { it.videoId })
        assertEquals(listOf("a", "b"), file.favorites.map { it.videoId })
        assertEquals(listOf("Mix", "Empty"), file.playlists.map { it.name })
        assertEquals(listOf("a", "a", "c"), file.playlists[0].entries.map { it.videoId })
        assertEquals(listOf(100L, 200L, 300L), file.history.map { it.playedAt })
    }

    @Test
    fun `round trip into an empty library reproduces it`() = runBlocking<Unit> {
        populate(source)
        val result = backup(target).import(backup(source).export())
        assertEquals(ImportResult(4, 0, 2, 0, 2, 0, 3), result)
        assertEquals(contents(source), contents(target))

        val r = repo(target)
        assertEquals(repo(source).getFavorites(), r.getFavorites())
        assertEquals(repo(source).getRecentlyPlayed(10), r.getRecentlyPlayed(10))
        val mix = r.getPlaylists().single { it.name == "Mix" }
        assertEquals(listOf("a", "a", "c"), r.getPlaylist(mix.id)!!.songs.map { it.videoId })
        r.moveInPlaylist(mix.id, 0, 2) // imported positions are usable
        assertEquals(listOf("a", "c", "a"), r.getPlaylist(mix.id)!!.songs.map { it.videoId })
    }

    @Test
    fun `importing the same backup twice changes nothing the second time`() = runBlocking<Unit> {
        populate(source)
        val text = backup(source).export()
        repo(target).setFavorite(song("local"), true)
        backup(target).import(text)
        val afterFirst = contents(target)
        val second = backup(target).import(text)
        assertFalse(second.changed)
        assertEquals(ImportResult(0, 0, 0, 0, 0, 2, 0), second)
        assertEquals(afterFirst, contents(target))

        // Re-importing into the library the backup came from is also a no-op.
        val before = contents(source)
        assertFalse(backup(source).import(text).changed)
        assertEquals(before, contents(source))
    }

    @Test
    fun `merge rules for favorites, playlists, history and songs`() = runBlocking<Unit> {
        populate(source)
        val text = backup(source).export()
        val sourceFile = LibraryBackup.parse(text)

        val r = repo(target)
        clock.now = 10 // target's own writes are older than the backup's
        r.setFavorite(song("b"), true) // liked earlier here: keeps this time
        clock.now = 5_000_000
        r.setFavorite(song("a"), true) // liked later here: moves to the backup's time
        val sameMix = r.createPlaylist("Mix")
        r.addToPlaylist(sameMix, listOf(song("a"), song("a"), song("c")))
        val otherMix = r.createPlaylist("Empty")
        r.addToPlaylist(otherMix, listOf(song("a"))) // same name, different songs
        r.recordPlay(song("c"), playedAt = 100) // identical play
        r.recordPlay(song("c"), playedAt = 150) // different play
        val localA = target.libraryDao().song("a")!!

        val result = backup(target).import(text)
        assertEquals(1, result.favoritesUpdated)
        assertEquals(0, result.favoritesAdded)
        assertEquals(1, result.playlistsSkipped)
        assertEquals(1, result.playlistsAdded)
        assertEquals(2, result.historyAdded)

        val favorites = target.libraryDao().allFavorites().associate { it.videoId to it.likedAt }
        assertEquals(10L, favorites["b"])
        assertEquals(sourceFile.favorites.single { it.videoId == "a" }.likedAt, favorites["a"])
        assertEquals(listOf("Empty", "Empty", "Mix"), r.getPlaylists().map { it.name }.sorted())
        assertEquals(listOf(100L, 150L, 200L, 300L), target.libraryDao().allHistory().map { it.playedAt })
        // "a" was written locally after the backup was made, so the backup row does not win.
        assertTrue(localA.updatedAt > sourceFile.songs.single { it.videoId == "a" }.updatedAt)
        assertEquals(localA, target.libraryDao().song("a"))
    }

    @Test
    fun `older song metadata in a backup does not overwrite newer local metadata`() = runBlocking<Unit> {
        repo(source).setFavorite(song("a"), true)
        val text = backup(source).export()
        clock.now += 1_000
        repo(target).recordPlay(song("a").copy(title = "Fresh"))
        val result = backup(target).import(text)
        assertEquals(0, result.songsUpdated)
        assertEquals("Fresh", target.libraryDao().song("a")!!.title)

        // And the other way round: newer backup metadata replaces older local metadata.
        repo(source).recordPlay(song("a").copy(title = "Newest"))
        assertEquals(1, backup(target).import(backup(source).export()).songsUpdated)
        assertEquals("Newest", target.libraryDao().song("a")!!.title)
    }

    @Test
    fun `two identical playlists in one backup are both restored`() = runBlocking<Unit> {
        val r = repo(source)
        for (i in 1..2) r.addToPlaylist(r.createPlaylist("Twin"), listOf(song("a")))
        val text = backup(source).export()
        assertEquals(2, backup(target).import(text).playlistsAdded)
        assertEquals(2, backup(target).import(text).playlistsSkipped)
        assertEquals(2, repo(target).getPlaylists().size)
    }

    @Test
    fun `history import respects the limit and stays idempotent`() = runBlocking<Unit> {
        val r = repo(source)
        for (t in 1..6L) r.recordPlay(song("s$t"), playedAt = t)
        val text = backup(source).export()
        val small = LibraryBackup(target, clock, historyLimit = 4)
        val localRepo = LibraryRepository(target, clock, historyLimit = 4)
        for (t in 10..12L) localRepo.recordPlay(song("new$t"), playedAt = t)

        assertEquals(1, small.import(text).historyAdded) // only play 6 is among the newest 4
        assertEquals(listOf(6L, 10L, 11L, 12L), target.libraryDao().allHistory().map { it.playedAt })
        val again = small.import(text)
        assertEquals(0, again.historyAdded)
        assertFalse(again.changed)
        assertEquals(listOf(6L, 10L, 11L, 12L), target.libraryDao().allHistory().map { it.playedAt })
    }

    @Test
    fun `unknown fields are ignored`() = runBlocking<Unit> {
        val text = """
            {"format": "plak-library", "version": 1, "futureTopLevel": {"x": [1, 2]},
             "songs": [{"videoId": "a", "title": "T", "artists": "A", "updatedAt": 5, "explicit": true}],
             "favorites": [{"videoId": "a", "likedAt": 7, "source": "car"}],
             "playlists": [{"name": "P", "createdAt": 1, "updatedAt": 2, "color": "red",
                            "entries": [{"videoId": "a", "addedAt": 3, "note": "hi"}]}],
             "history": [{"videoId": "a", "playedAt": 9, "durationMs": 1000}]}
        """.trimIndent()
        val result = backup(target).import(text)
        assertEquals(ImportResult(1, 0, 1, 0, 1, 0, 1), result)
        val song = target.libraryDao().song("a")!!
        assertEquals(null, song.album) // missing optional fields read as null
    }

    @Test
    fun `bad backups are rejected without changes`() = runBlocking<Unit> {
        populate(target)
        val before = contents(target)
        val good = Json.parseToJsonElement(backup(target).export()).jsonObject

        fun with(key: String, value: Any?): String = JsonObject(
            good.toMutableMap().apply {
                if (value == null) remove(key) else put(key, Json.parseToJsonElement(value.toString()))
            },
        ).toString()

        val cases = mapOf(
            "not json" to "{ this is not json",
            "array" to "[1, 2, 3]",
            "empty" to "",
            "wrong format" to with("format", "\"other-app\""),
            "missing format" to with("format", null),
            "newer version" to with("version", 2),
            "version as text" to with("version", "\"1\""),
            "missing version" to with("version", null),
            "zero version" to with("version", 0),
            "song without title" to with("songs", """[{"videoId": "a", "artists": "x"}]"""),
            "dangling favorite" to with("favorites", """[{"videoId": "nope", "likedAt": 1}]"""),
            "dangling entry" to with(
                "playlists", """[{"name": "P", "createdAt": 1, "updatedAt": 1, "entries": [{"videoId": "nope", "addedAt": 1}]}]""",
            ),
            "dangling play" to with("history", """[{"videoId": "nope", "playedAt": 1}]"""),
            "blank playlist name" to with("playlists", """[{"name": "  ", "createdAt": 1, "updatedAt": 1}]"""),
            "duplicate song" to with(
                "songs", """[{"videoId": "a", "title": "t", "artists": "x"}, {"videoId": "a", "title": "t", "artists": "x"}]""",
            ),
            "wrong type" to with("songs", "\"lots\""),
        )
        for ((name, text) in cases) {
            val e = runCatching { backup(target).import(text) }.exceptionOrNull()
            assertTrue("$name: expected InvalidBackupException, got $e", e is InvalidBackupException)
            assertEquals("$name changed the library", before, contents(target))
        }
        val newer = runCatching { backup(target).import(with("version", 2)) }.exceptionOrNull()!!
        assertTrue(newer.message!!, newer.message!!.contains("newer"))
    }
}
