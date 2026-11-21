package app.plak.library

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * Opens a database file built exactly from an exported schema (`1.json`, `2.json`, as the released
 * app created it), fills it, and lets Room migrate it to the current version. Room validates every
 * table against the current entities after the migration and fails the open if anything differs;
 * the tests then check that no row was lost and that the new tables and columns work.
 */
@RunWith(RobolectricTestRunner::class)
class MigrationTest {
    private val context = RuntimeEnvironment.getApplication()
    private val name = "migration-test.db"
    private lateinit var file: File

    @Before
    fun setUp() {
        file = context.getDatabasePath(name)
        file.parentFile!!.mkdirs()
        context.deleteDatabase(name)
    }

    @After
    fun tearDown() {
        context.deleteDatabase(name)
    }

    private fun schema(version: Int) =
        Json.parseToJsonElement(File("schemas/app.plak.library.PlakDatabase/$version.json").readText()).jsonObject["database"]!!.jsonObject

    private fun createVersion1(fill: SQLiteDatabase.() -> Unit) = createVersion(1, fill)

    /** Creates the file of schema [version] the way Room did: tables, indices, identity. */
    private fun createVersion(version: Int, fill: SQLiteDatabase.() -> Unit) {
        val schema = schema(version)
        assertEquals(version, schema["version"]!!.jsonPrimitive.content.toInt())
        val db = SQLiteDatabase.openOrCreateDatabase(file, null)
        try {
            for (entity in schema["entities"]!!.jsonArray) {
                val table = entity.jsonObject["tableName"]!!.jsonPrimitive.content
                db.execSQL(entity.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                entity.jsonObject["indices"]?.jsonArray?.forEach { index ->
                    db.execSQL(index.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", table))
                }
            }
            for (query in schema["setupQueries"]!!.jsonArray) db.execSQL(query.jsonPrimitive.content)
            db.execSQL("PRAGMA foreign_keys = ON")
            db.fill()
            db.version = version
        } finally {
            db.close()
        }
    }

    @Test
    fun version1WithDataMigratesToTheCurrentSchemaKeepingEveryRow() = runBlocking<Unit> {
        createVersion1 {
            execSQL("INSERT INTO songs VALUES ('song0000001', 'Gidiyorum', 'Sezen Aksu', 'Album', '4:01', 'https://img/1.jpg', 10)")
            execSQL("INSERT INTO songs VALUES ('song0000002', 'Two', 'Artist', NULL, NULL, NULL, 11)")
            execSQL("INSERT INTO songs VALUES ('song0000003', 'Three', 'Artist', NULL, '3:00', NULL, 12)")
            execSQL("INSERT INTO favorites VALUES ('song0000001', 100)")
            execSQL("INSERT INTO playlists (id, name, createdAt, updatedAt) VALUES (5, 'Araba', 200, 300)")
            execSQL("INSERT INTO playlist_songs (playlistId, videoId, position, addedAt) VALUES (5, 'song0000002', 0, 210)")
            execSQL("INSERT INTO playlist_songs (playlistId, videoId, position, addedAt) VALUES (5, 'song0000001', 1, 220)")
            execSQL("INSERT INTO history (videoId, playedAt) VALUES ('song0000003', 400)")
            execSQL("INSERT INTO history (videoId, playedAt) VALUES ('song0000001', 500)")
        }

        val db = Room.databaseBuilder(context, PlakDatabase::class.java, name)
            .addMigrations(*Migrations.ALL)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LibraryRepository(db, TestClock(10_000))
            // Opening runs the migration and Room's validation against the current entities.
            assertEquals(listOf("song0000001"), repo.getFavorites().map { it.videoId })
            val list = repo.getPlaylist(5)!!
            assertEquals("Araba", list.name)
            assertEquals(listOf("song0000002", "song0000001"), list.songs.map { it.videoId })
            assertEquals(listOf("song0000001", "song0000003"), repo.getRecentlyPlayed(10).map { it.videoId })
            assertEquals("Gidiyorum", repo.getSongs(listOf("song0000001"))["song0000001"]!!.title)
            assertEquals(3, db.libraryDao().allSongs().size)
            // Added in version 3: every migrated song has no ids.
            assertTrue(db.libraryDao().allSongs().all { it.artistId == null && it.albumId == null })

            val current = schema(db.openHelper.readableDatabase.version)
            assertEquals(3, db.openHelper.readableDatabase.version)
            db.openHelper.readableDatabase.query("SELECT identity_hash FROM room_master_table").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(current["identityHash"]!!.jsonPrimitive.content, c.getString(0))
            }

            // The new tables work, with their foreign keys.
            repo.setSongPinned(repo.getSongs(listOf("song0000003")).values.single(), true)
            repo.setPlaylistPinned(5, true)
            assertEquals(
                DownloadSources(setOf("song0000003"), setOf("song0000001", "song0000002"), setOf("song0000001")),
                repo.getDownloadSources(),
            )
            repo.deletePlaylist(5)
            assertEquals(emptySet<String>(), repo.getDownloadSources().pinnedPlaylistSongIds)
        } finally {
            db.close()
        }
    }

    @Test
    fun theMigrationCreatesExactlyTheTablesOfTheExportedSchema() {
        val v1 = schema(1)["entities"]!!.jsonArray.map { it.jsonObject["tableName"]!!.jsonPrimitive.content }.toSet()
        val v2 = schema(2)["entities"]!!.jsonArray.associate {
            it.jsonObject["tableName"]!!.jsonPrimitive.content to
                it.jsonObject["createSql"]!!.jsonPrimitive.content.replace("\${TABLE_NAME}", it.jsonObject["tableName"]!!.jsonPrimitive.content)
        }
        // Version 2 only adds tables.
        assertTrue(v2.keys.containsAll(v1))
        assertEquals(setOf("pinned_songs", "pinned_playlists"), v2.keys - v1)
        createVersion1 {}
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        try {
            val db = helper.writableDatabase
            Migrations.MIGRATION_1_2.migrate(db)
            fun normalized(sql: String) = sql.replace("IF NOT EXISTS ", "").trim()
            for (table in v2.keys - v1) {
                db.query("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?", arrayOf(table)).use { c ->
                    assertTrue(table, c.moveToFirst())
                    assertEquals(normalized(v2.getValue(table)), normalized(c.getString(0)))
                }
            }
        } finally {
            helper.close()
        }
    }

    private fun openCurrent(): PlakDatabase = Room.databaseBuilder(context, PlakDatabase::class.java, name)
        .addMigrations(*Migrations.ALL)
        .allowMainThreadQueries()
        .build()

    private fun assertIdentityOfVersion3(db: PlakDatabase) {
        val sqlite = db.openHelper.readableDatabase
        assertEquals(3, sqlite.version)
        sqlite.query("SELECT identity_hash FROM room_master_table").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(schema(3)["identityHash"]!!.jsonPrimitive.content, c.getString(0))
        }
    }

    /** The column names of every table of schema [version], in schema order. */
    private fun columns(version: Int): Map<String, List<String>> = schema(version)["entities"]!!.jsonArray.associate { e ->
        e.jsonObject["tableName"]!!.jsonPrimitive.content to
            e.jsonObject["fields"]!!.jsonArray.map { it.jsonObject["columnName"]!!.jsonPrimitive.content }
    }

    /** Every row of every table in [tables], only the given columns, in rowid order. */
    private fun dump(tables: Map<String, List<String>>, query: (String) -> Cursor): Map<String, List<List<String?>>> =
        tables.mapValues { (table, cols) ->
            query("SELECT ${cols.joinToString { "`$it`" }} FROM `$table` ORDER BY rowid").use { c ->
                buildList { while (c.moveToNext()) add(cols.indices.map { c.getString(it) }) }
            }
        }

    @Test
    fun version2WithDataMigratesTo3KeepingEveryRowOfEveryTable() = runBlocking<Unit> {
        val v2Columns = columns(2)
        assertEquals(
            setOf("songs", "favorites", "playlists", "playlist_songs", "history", "pinned_songs", "pinned_playlists"),
            v2Columns.keys,
        )
        lateinit var before: Map<String, List<List<String?>>>
        createVersion(2) {
            execSQL("INSERT INTO songs VALUES ('song0000001', 'Gidiyorum', 'Sezen Aksu', 'Album', '4:01', 'https://img/1.jpg', 10)")
            execSQL("INSERT INTO songs VALUES ('song0000002', 'Two', 'Artist', NULL, NULL, NULL, 11)")
            execSQL("INSERT INTO songs VALUES ('song0000003', 'Three', 'Artist', NULL, '3:00', NULL, 12)")
            execSQL("INSERT INTO favorites VALUES ('song0000001', 100)")
            execSQL("INSERT INTO favorites VALUES ('song0000003', 90)")
            execSQL("INSERT INTO playlists (id, name, createdAt, updatedAt) VALUES (5, 'Araba', 200, 300)")
            execSQL("INSERT INTO playlists (id, name, createdAt, updatedAt) VALUES (6, 'Bos', 201, 301)")
            execSQL("INSERT INTO playlist_songs (playlistId, videoId, position, addedAt) VALUES (5, 'song0000002', 0, 210)")
            execSQL("INSERT INTO playlist_songs (playlistId, videoId, position, addedAt) VALUES (5, 'song0000001', 1, 220)")
            execSQL("INSERT INTO history (videoId, playedAt) VALUES ('song0000003', 400)")
            execSQL("INSERT INTO history (videoId, playedAt) VALUES ('song0000001', 500)")
            execSQL("INSERT INTO pinned_songs VALUES ('song0000002', 600)")
            execSQL("INSERT INTO pinned_playlists VALUES (5, 700)")
            before = dump(v2Columns) { rawQuery(it, null) }
        }
        assertTrue(before.values.all { it.isNotEmpty() })

        val db = openCurrent()
        try {
            val sqlite = db.openHelper.readableDatabase
            assertIdentityOfVersion3(db)
            assertEquals(before, dump(v2Columns) { sqlite.query(it) })
            sqlite.query("SELECT COUNT(*) FROM songs WHERE artistId IS NOT NULL OR albumId IS NOT NULL").use { c ->
                assertTrue(c.moveToFirst())
                assertEquals(0, c.getInt(0))
            }

            // The new columns work through the repository.
            val repo = LibraryRepository(db, TestClock(10_000))
            val one = repo.getSongs(listOf("song0000001")).values.single()
            assertEquals(null, one.artistId)
            repo.recordPlay(one.copy(artistId = "UCartist", albumId = "MPREb_album"))
            val back = repo.getSongs(listOf("song0000001")).values.single()
            assertEquals("UCartist", back.artistId)
            assertEquals("MPREb_album", back.albumId)
        } finally {
            db.close()
        }
    }

    @Test
    fun aDatabaseCreatedAtVersion3Validates() = runBlocking<Unit> {
        val db = openCurrent()
        try {
            val repo = LibraryRepository(db, TestClock(10_000))
            repo.setFavorite(song("fresh").copy(artistId = "UCa", albumId = "MPREb_b"), true)
            assertIdentityOfVersion3(db)
            assertEquals("UCa", repo.getFavorites().single().artistId)
        } finally {
            db.close()
        }
        // Reopening the file it created passes Room's validation again.
        val again = openCurrent()
        try {
            assertEquals("MPREb_b", LibraryRepository(again).getFavorites().single().albumId)
        } finally {
            again.close()
        }
    }

    @Test
    fun migration2To3AddsExactlyTheColumnsOfTheExportedSchema() {
        val v2 = columns(2)
        val v3 = columns(3)
        // Version 3 only adds the two song columns.
        assertEquals(v2.keys, v3.keys)
        for (table in v2.keys - "songs") assertEquals(table, v2[table], v3[table])
        assertEquals(setOf("artistId", "albumId"), v3.getValue("songs").toSet() - v2.getValue("songs").toSet())
        val expected = schema(3)["entities"]!!.jsonArray
            .single { it.jsonObject["tableName"]!!.jsonPrimitive.content == "songs" }
            .jsonObject["fields"]!!.jsonArray
            .associate {
                it.jsonObject["columnName"]!!.jsonPrimitive.content to
                    (it.jsonObject["affinity"]!!.jsonPrimitive.content to (it.jsonObject["notNull"]?.jsonPrimitive?.content == "true"))
            }

        createVersion(2) {}
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(context)
                .name(name)
                .callback(object : SupportSQLiteOpenHelper.Callback(2) {
                    override fun onCreate(db: SupportSQLiteDatabase) = Unit
                    override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
                })
                .build(),
        )
        try {
            val db = helper.writableDatabase
            Migrations.MIGRATION_2_3.migrate(db)
            val actual = HashMap<String, Pair<String, Boolean>>()
            db.query("PRAGMA table_info(`songs`)").use { c ->
                while (c.moveToNext()) {
                    val column = c.getString(c.getColumnIndexOrThrow("name"))
                    actual[column] = c.getString(c.getColumnIndexOrThrow("type")) to (c.getInt(c.getColumnIndexOrThrow("notnull")) == 1)
                    if (column == "artistId" || column == "albumId") assertTrue(c.isNull(c.getColumnIndexOrThrow("dflt_value")))
                }
            }
            assertEquals(expected, actual)
        } finally {
            helper.close()
        }
    }
}
