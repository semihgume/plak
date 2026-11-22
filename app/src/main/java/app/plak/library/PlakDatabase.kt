package app.plak.library

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * The local library. Holds the owner's likes and playlists for years, so:
 * - every schema change bumps [version] and ships a migration (or an AutoMigration) together with
 *   the exported schema in `app/schemas/`;
 * - there is no destructive fallback: a missing migration must crash, not wipe the library.
 */
@Database(
    entities = [
        SongEntity::class,
        FavoriteEntity::class,
        PlaylistEntity::class,
        PlaylistSongEntity::class,
        HistoryEntity::class,
        PinnedSongEntity::class,
        PinnedPlaylistEntity::class,
        SavedAlbumEntity::class,
        SavedAlbumSongEntity::class,
        FollowedArtistEntity::class,
        PinnedAlbumEntity::class,
    ],
    version = 4,
    exportSchema = true,
)
internal abstract class PlakDatabase : RoomDatabase() {
    abstract fun libraryDao(): LibraryDao

    abstract fun statsDao(): StatsDao

    companion object {
        const val FILE_NAME = "plak.db"

        fun create(context: Context): PlakDatabase =
            Room.databaseBuilder(context.applicationContext, PlakDatabase::class.java, FILE_NAME)
                .addMigrations(*Migrations.ALL)
                .build()
    }
}
