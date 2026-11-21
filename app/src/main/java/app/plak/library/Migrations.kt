package app.plak.library

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Hand-written schema migrations of [PlakDatabase]. Each one does only what its comment says and
 * is tested against the exported schemas (`app/schemas/`) in `MigrationTest`.
 */
internal object Migrations {
    /**
     * 1 → 2: adds the download pins (`pinned_songs`, `pinned_playlists`). Existing tables and
     * their rows are not touched. The statements are the ones Room generates for version 2.
     */
    val MIGRATION_1_2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `pinned_songs` (`videoId` TEXT NOT NULL, `pinnedAt` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`videoId`), FOREIGN KEY(`videoId`) REFERENCES `songs`(`videoId`) " +
                    "ON UPDATE NO ACTION ON DELETE NO ACTION )",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `pinned_playlists` (`playlistId` INTEGER NOT NULL, " +
                    "`pinnedAt` INTEGER NOT NULL, PRIMARY KEY(`playlistId`), FOREIGN KEY(`playlistId`) " +
                    "REFERENCES `playlists`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2)
}
