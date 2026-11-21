package app.plak.library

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
 * Opens a version-1 database file built exactly from the exported schema `1.json` (as the
 * released app created it), fills it, and lets Room migrate it to the current version. Room
 * validates every table against the current entities after the migration and fails the open if
 * anything differs; the test then checks that no row was lost and that the new tables work.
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

    /** Creates the version-1 file the way Room did: tables, indices, identity. */
    private fun createVersion1(fill: SQLiteDatabase.() -> Unit) {
        val schema = schema(1)
        assertEquals(1, schema["version"]!!.jsonPrimitive.content.toInt())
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
            db.version = 1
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

            val current = schema(db.openHelper.readableDatabase.version)
            assertEquals(2, db.openHelper.readableDatabase.version)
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
}
