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

    /**
     * 3 → 4: adds saved albums (`saved_albums`, `saved_album_songs`), followed artists
     * (`followed_artists`) and album download pins (`pinned_albums`). Only creates tables and an
     * index; no existing table or row is touched. The statements are the ones Room generates for
     * version 4.
     */
    val MIGRATION_3_4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `saved_albums` (`browseId` TEXT NOT NULL, `title` TEXT NOT NULL, " +
                    "`artists` TEXT NOT NULL, `artistId` TEXT, `year` TEXT, `thumbnailUrl` TEXT, `playlistId` TEXT, " +
                    "`savedAt` INTEGER NOT NULL, PRIMARY KEY(`browseId`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `saved_album_songs` (`albumId` TEXT NOT NULL, `position` INTEGER NOT NULL, " +
                    "`videoId` TEXT NOT NULL, PRIMARY KEY(`albumId`, `position`), FOREIGN KEY(`albumId`) " +
                    "REFERENCES `saved_albums`(`browseId`) ON UPDATE NO ACTION ON DELETE CASCADE , " +
                    "FOREIGN KEY(`videoId`) REFERENCES `songs`(`videoId`) ON UPDATE NO ACTION ON DELETE NO ACTION )",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_saved_album_songs_videoId` ON `saved_album_songs` (`videoId`)",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `followed_artists` (`browseId` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                    "`thumbnailUrl` TEXT, `followedAt` INTEGER NOT NULL, PRIMARY KEY(`browseId`))",
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `pinned_albums` (`albumId` TEXT NOT NULL, `pinnedAt` INTEGER NOT NULL, " +
                    "PRIMARY KEY(`albumId`), FOREIGN KEY(`albumId`) REFERENCES `saved_albums`(`browseId`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
        }
    }

    val ALL: Array<Migration> = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)
}
