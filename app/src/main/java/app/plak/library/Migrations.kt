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

    /**
     * 2 → 3: adds the song's artist and album browse ids (`songs.artistId`, `songs.albumId`), both
     * nullable without a default, so every existing row gets null. Nothing else is touched. The
     * columns match the ones Room declares for version 3.
     */
    val MIGRATION_2_3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `artistId` TEXT")
            db.execSQL("ALTER TABLE `songs` ADD COLUMN `albumId` TEXT")
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3)
}
