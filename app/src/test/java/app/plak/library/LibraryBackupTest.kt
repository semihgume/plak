package app.plak.library

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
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

    /** Two saved albums (one pinned for download) and two followed artists. */
    private suspend fun populateCollections(db: PlakDatabase) {
        val r = repo(db)
        r.saveAlbum(
            AlbumDetails("MPREb_one", "One", "Artist", "UCartist", "1999", "https://img.example/one.jpg", "OLAK5uy_one"),
            listOf(song("t2"), song("t1"), song("a")),
        )
        r.saveAlbum(AlbumDetails("MPREb_two", "Two", "Various", null, null, null), listOf(song("t3")))
        r.setAlbumPinned("MPREb_one", true)
        r.followArtist("UCartist", "Artist", "https://img.example/artist.jpg")
        r.followArtist("UCother", "Other", null)
    }

    @Test
    fun `saved albums with their songs and followed artists round trip, pins do not`() = runBlocking<Unit> {
        populate(source)
        populateCollections(source)
        val text = backup(source).export()
        val root = Json.parseToJsonElement(text).jsonObject
        val albums = root["albums"]!!.jsonArray
        assertEquals(listOf("MPREb_one", "MPREb_two"), albums.map { it.jsonObject["browseId"]!!.jsonPrimitive.content })
        assertEquals(listOf("t2", "t1", "a"), albums[0].jsonObject["songs"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("UCartist", "UCother"), root["artists"]!!.jsonArray.map { it.jsonObject["browseId"]!!.jsonPrimitive.content })
        assertFalse(text.contains("pinned"))

        val result = backup(target).import(text)
        assertEquals(ImportResult(7, 0, 2, 0, 2, 0, 3, albumsAdded = 2, artistsAdded = 2), result)
        assertEquals(contents(source), contents(target))
        val r = repo(target)
        assertEquals(repo(source).getSavedAlbum("MPREb_one"), r.getSavedAlbum("MPREb_one"))
        assertEquals(repo(source).getFollowedArtists(), r.getFollowedArtists())
        assertEquals(emptySet<String>(), r.getDownloadSources().pinnedAlbumSongIds)
        // The imported album is a working one: it can be pinned and removed.
        r.setAlbumPinned("MPREb_two", true)
        assertEquals(setOf("t3"), r.getDownloadSources().pinnedAlbumSongIds)
        assertTrue(r.removeAlbum("MPREb_two"))
    }

    @Test
    fun `importing albums and artists twice changes nothing and never replaces the library's own`() = runBlocking<Unit> {
        populateCollections(source)
        val text = backup(source).export()
        val r = repo(target)
        clock.now += 1_000
        // Saved and followed here too, differently.
        r.saveAlbum(AlbumDetails("MPREb_one", "Local title", "Artist", null, null, null), listOf(song("x")))
        r.followArtist("UCother", "Local name", null)
        val localAlbum = r.getSavedAlbum("MPREb_one")
        val localArtist = r.getFollowedArtists().single()

        val first = backup(target).import(text)
        assertEquals(1, first.albumsAdded)
        assertEquals(1, first.artistsAdded)
        assertEquals(localAlbum, r.getSavedAlbum("MPREb_one"))
        assertEquals(localArtist, r.getFollowedArtists().single { it.browseId == "UCother" })
        assertEquals(listOf("t3"), r.getSavedAlbum("MPREb_two")!!.songs.map { it.videoId })

        val afterFirst = contents(target)
        val second = backup(target).import(text)
        assertFalse(second.changed)
        assertEquals(0, second.albumsAdded + second.artistsAdded)
        assertEquals(afterFirst, contents(target))
        // Nothing is deleted: the library keeps everything it had.
        assertEquals(setOf("MPREb_one", "MPREb_two"), r.getSavedAlbums().map { it.browseId }.toSet())
    }

    @Test
    fun `an old backup without albums and artists still imports and leaves them alone`() = runBlocking<Unit> {
        populateCollections(target)
        val before = contents(target)
        val text = """
            {"format": "plak-library", "version": 1, "exportedAt": 1,
             "songs": [{"videoId": "z", "title": "T", "artists": "A", "updatedAt": 5}],
             "favorites": [{"videoId": "z", "likedAt": 7}], "playlists": [], "history": []}
        """.trimIndent()
        val result = backup(target).import(text)
        assertEquals(ImportResult(1, 0, 1, 0, 0, 0, 0), result)
        val after = contents(target)
        assertEquals(before.albums, after.albums)
        assertEquals(before.artists, after.artists)
        // The album pin, which no backup carries, is still there.
        assertEquals(setOf("t2", "t1", "a"), repo(target).getDownloadSources().pinnedAlbumSongIds)
    }

    @Test
    fun `malformed album and artist ids in a backup are left out`() = runBlocking<Unit> {
        val text = """
            {"format": "plak-library", "version": 1,
             "songs": [{"videoId": "a", "title": "T", "artists": "A", "updatedAt": 5}],
             "albums": [{"browseId": "MPREb bad/id", "title": "Bad", "artists": "A", "songs": ["a"]},
                        {"browseId": "MPREb_ok", "title": "Ok", "artists": "A", "artistId": "UC bad", "playlistId": "bad id",
                         "savedAt": 3, "songs": ["a", "a"]}],
             "artists": [{"browseId": "", "name": "Empty"}, {"browseId": "UCok", "name": "Ok", "followedAt": 4}]}
        """.trimIndent()
        val result = backup(target).import(text)
        assertEquals(1, result.albumsAdded)
        assertEquals(1, result.artistsAdded)
        val r = repo(target)
        assertEquals(listOf("MPREb_ok"), r.getSavedAlbums().map { it.browseId })
        val ok = r.getSavedAlbum("MPREb_ok")!!
        assertEquals(null, ok.details.artistId)
        assertEquals(null, ok.details.playlistId)
        assertEquals(3L, ok.savedAt)
        assertEquals(listOf("a", "a"), ok.songs.map { it.videoId })
        assertEquals(listOf(FollowedArtist("UCok", "Ok", null, 4)), r.getFollowedArtists())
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
    fun `a backup without artist and album ids imports with null ids`() = runBlocking<Unit> {
        val text = """
            {"format": "plak-library", "version": 1, "exportedAt": 1,
             "songs": [{"videoId": "a", "title": "T", "artists": "A", "album": "Al", "durationText": "3:00",
                        "thumbnailUrl": "https://img/a.jpg", "updatedAt": 5}],
             "favorites": [{"videoId": "a", "likedAt": 7}], "playlists": [], "history": []}
        """.trimIndent()
        assertEquals(ImportResult(1, 0, 1, 0, 0, 0, 0), backup(target).import(text))
        val song = repo(target).getFavorites().single()
        assertEquals("Al", song.album)
        assertEquals(null, song.artistId)
        assertEquals(null, song.albumId)
    }

    @Test
    fun `export then import keeps the artist and album ids`() = runBlocking<Unit> {
        val withIds = song("a").copy(artistId = "UCartistA", albumId = "MPREb_albumA")
        repo(source).setFavorite(withIds, true)
        repo(source).recordPlay(song("b").copy(albumId = "MPREb_albumB"))
        val text = backup(source).export()
        val written = Json.parseToJsonElement(text).jsonObject["songs"]!!.jsonArray
            .associate { it.jsonObject["videoId"]!!.jsonPrimitive.content to it.jsonObject }
        assertEquals(JsonPrimitive("UCartistA"), written.getValue("a")["artistId"])
        assertEquals(JsonNull, written.getValue("b")["artistId"]) // written like `album`: null, not left out
        backup(target).import(text)
        assertEquals(withIds, repo(target).getFavorites().single())
        assertEquals("MPREb_albumB", repo(target).getSongs(listOf("b")).getValue("b").albumId)
        assertEquals(null, repo(target).getSongs(listOf("b")).getValue("b").artistId)
        assertEquals(contents(source), contents(target))
    }

    @Test
    fun `importing a backup without ids keeps the ids the library has`() = runBlocking<Unit> {
        repo(source).setFavorite(song("a"), true)
        repo(source).setFavorite(song("b"), true)
        val older = backup(source).export()
        clock.now += 1_000
        repo(target).setFavorite(song("a").copy(artistId = "UCa", albumId = "MPREb_a"), true)
        clock.now += 1_000
        // A newer backup row without ids replaces the title but not the ids.
        repo(source).recordPlay(song("b").copy(title = "Newer"))
        repo(target).setFavorite(song("b").copy(artistId = "UCb", albumId = "MPREb_b"), true)
        clock.now += 1_000
        repo(source).recordPlay(song("b").copy(title = "Newest"))
        val newer = backup(source).export()

        backup(target).import(older)
        backup(target).import(newer)
        val songs = repo(target).getSongs(listOf("a", "b"))
        assertEquals("UCa" to "MPREb_a", songs.getValue("a").let { it.artistId to it.albumId })
        assertEquals("Newest", songs.getValue("b").title)
        assertEquals("UCb" to "MPREb_b", songs.getValue("b").let { it.artistId to it.albumId })
    }

    @Test
    fun `malformed ids in a backup are dropped`() = runBlocking<Unit> {
        val text = """
            {"format": "plak-library", "version": 1,
             "songs": [{"videoId": "a", "title": "T", "artists": "A", "artistId": "UC bad/id", "albumId": "MPREb_ok",
                        "updatedAt": 5},
                       {"videoId": "b", "title": "T", "artists": "A", "artistId": "", "albumId": "${"x".repeat(129)}",
                        "updatedAt": 5}],
             "favorites": [{"videoId": "a", "likedAt": 7}, {"videoId": "b", "likedAt": 8}]}
        """.trimIndent()
        backup(target).import(text)
        val songs = repo(target).getSongs(listOf("a", "b"))
        assertEquals(null to "MPREb_ok", songs.getValue("a").let { it.artistId to it.albumId })
        assertEquals(null to null, songs.getValue("b").let { it.artistId to it.albumId })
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
            "dangling album song" to with(
                "albums", """[{"browseId": "MPREb_x", "title": "T", "artists": "A", "songs": ["nope"]}]""",
            ),
            "album without title" to with("albums", """[{"browseId": "MPREb_x", "artists": "A"}]"""),
            "duplicate album" to with(
                "albums",
                """[{"browseId": "MPREb_x", "title": "T", "artists": "A"}, {"browseId": "MPREb_x", "title": "T", "artists": "A"}]""",
            ),
            "duplicate artist" to with(
                "artists", """[{"browseId": "UCx", "name": "N"}, {"browseId": "UCx", "name": "N"}]""",
            ),
            "albums of the wrong type" to with("albums", "{}"),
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
