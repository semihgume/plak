package app.plak.library

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Single-statement queries only. Anything that needs several statements to stay consistent
 * (positions, upserts, pruning) is composed inside a transaction by [LibraryRepository] or
 * [LibraryBackup].
 *
 * minSdk 26 ships SQLite 3.18: no UPSERT (`ON CONFLICT DO UPDATE`), no window functions, no
 * `RETURNING`. Robolectric's SQLite is newer, so tests would not catch such syntax; do not use it.
 */
@Dao
internal interface LibraryDao {

    // --- songs ---

    @Query("SELECT * FROM songs WHERE videoId = :videoId")
    suspend fun song(videoId: String): SongEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSong(song: SongEntity)

    @Update
    suspend fun updateSong(song: SongEntity)

    @Query(
        """DELETE FROM songs WHERE videoId NOT IN (SELECT videoId FROM favorites)
           AND videoId NOT IN (SELECT videoId FROM playlist_songs)
           AND videoId NOT IN (SELECT videoId FROM history)
           AND videoId NOT IN (SELECT videoId FROM pinned_songs)
           AND videoId NOT IN (SELECT videoId FROM saved_album_songs)""",
    )
    suspend fun deleteUnreferencedSongs(): Int

    // --- favorites ---

    @Query(
        """SELECT s.* FROM favorites f JOIN songs s ON s.videoId = f.videoId
           ORDER BY f.likedAt DESC, f.rowid DESC""",
    )
    fun observeFavorites(): Flow<List<SongEntity>>

    @Query(
        """SELECT s.* FROM favorites f JOIN songs s ON s.videoId = f.videoId
           ORDER BY f.likedAt DESC, f.rowid DESC""",
    )
    suspend fun favorites(): List<SongEntity>

    @Query("SELECT videoId FROM favorites")
    fun observeFavoriteIds(): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM favorites WHERE videoId = :videoId)")
    fun observeIsFavorite(videoId: String): Flow<Boolean>

    @Query("SELECT * FROM favorites WHERE videoId = :videoId")
    suspend fun favorite(videoId: String): FavoriteEntity?

    /** Keeps the original `likedAt` when the song is already a favorite. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertFavorite(favorite: FavoriteEntity): Long

    @Query("UPDATE favorites SET likedAt = :likedAt WHERE videoId = :videoId")
    suspend fun setLikedAt(videoId: String, likedAt: Long): Int

    @Query("DELETE FROM favorites WHERE videoId = :videoId")
    suspend fun deleteFavorite(videoId: String): Int

    // --- playlists ---

    @Insert
    suspend fun insertPlaylist(playlist: PlaylistEntity): Long

    @Query("SELECT * FROM playlists WHERE id = :id")
    suspend fun playlistRow(id: Long): PlaylistEntity?

    @Query("UPDATE playlists SET name = :name, updatedAt = :now WHERE id = :id")
    suspend fun renamePlaylist(id: Long, name: String, now: Long): Int

    @Query("UPDATE playlists SET updatedAt = :now WHERE id = :id")
    suspend fun touchPlaylist(id: Long, now: Long): Int

    @Query("DELETE FROM playlists WHERE id = :id")
    suspend fun deletePlaylist(id: Long): Int

    @Query(
        """SELECT p.id, p.name, p.createdAt, p.updatedAt,
           (SELECT COUNT(*) FROM playlist_songs ps WHERE ps.playlistId = p.id) AS songCount
           FROM playlists p ORDER BY p.updatedAt DESC, p.id DESC""",
    )
    suspend fun playlistCounts(): List<PlaylistCountRow>

    @Query(
        """SELECT ps.playlistId, s.thumbnailUrl FROM playlist_songs ps
           JOIN songs s ON s.videoId = ps.videoId
           WHERE s.thumbnailUrl IS NOT NULL ORDER BY ps.playlistId, ps.position, ps.id""",
    )
    suspend fun playlistThumbnails(): List<PlaylistThumbnailRow>

    @Query(
        """SELECT ps.id AS entryId, ps.position, ps.addedAt, s.videoId, s.title, s.artists, s.album,
           s.durationText, s.thumbnailUrl, s.artistId, s.albumId
           FROM playlist_songs ps JOIN songs s ON s.videoId = ps.videoId
           WHERE ps.playlistId = :playlistId ORDER BY ps.position, ps.id""",
    )
    suspend fun playlistEntries(playlistId: Long): List<PlaylistEntryRow>

    @Query("SELECT COUNT(*) FROM playlist_songs WHERE playlistId = :playlistId")
    suspend fun entryCount(playlistId: Long): Int

    @Query("SELECT * FROM playlist_songs WHERE id = :entryId")
    suspend fun entry(entryId: Long): PlaylistSongEntity?

    @Query("SELECT * FROM playlist_songs WHERE playlistId = :playlistId AND position = :position ORDER BY id LIMIT 1")
    suspend fun entryAt(playlistId: Long, position: Int): PlaylistSongEntity?

    @Insert
    suspend fun insertEntries(entries: List<PlaylistSongEntity>)

    @Query("DELETE FROM playlist_songs WHERE id = :entryId")
    suspend fun deleteEntry(entryId: Long): Int

    /** Adds [delta] to every position in [from]..[to] (inclusive) of one playlist. */
    @Query(
        """UPDATE playlist_songs SET position = position + :delta
           WHERE playlistId = :playlistId AND position >= :from AND position <= :to""",
    )
    suspend fun shiftPositions(playlistId: Long, from: Int, to: Int, delta: Int): Int

    @Query("UPDATE playlist_songs SET position = :position WHERE id = :entryId")
    suspend fun setPosition(entryId: Long, position: Int): Int

    // --- history ---

    @Insert
    suspend fun insertHistory(row: HistoryEntity): Long

    @Query("SELECT COUNT(*) FROM history")
    suspend fun historyCount(): Int

    /** Keeps the newest [keep] rows by `playedAt` (ties broken by insertion order). */
    @Query(
        """DELETE FROM history WHERE id NOT IN
           (SELECT id FROM history ORDER BY playedAt DESC, id DESC LIMIT :keep)""",
    )
    suspend fun pruneHistory(keep: Int): Int

    @Query("DELETE FROM history")
    suspend fun clearHistory(): Int

    @Query("SELECT id FROM history")
    suspend fun historyIds(): List<Long>

    @Query("SELECT EXISTS(SELECT 1 FROM history WHERE videoId = :videoId AND playedAt = :playedAt)")
    suspend fun historyExists(videoId: String, playedAt: Long): Boolean

    @Query(
        """SELECT s.* FROM songs s JOIN
           (SELECT videoId, MAX(playedAt) AS lastPlayed, MAX(id) AS lastId FROM history GROUP BY videoId) h
           ON h.videoId = s.videoId
           ORDER BY h.lastPlayed DESC, h.lastId DESC LIMIT :limit""",
    )
    fun observeRecentlyPlayed(limit: Int): Flow<List<SongEntity>>

    @Query(
        """SELECT s.* FROM songs s JOIN
           (SELECT videoId, MAX(playedAt) AS lastPlayed, MAX(id) AS lastId FROM history GROUP BY videoId) h
           ON h.videoId = s.videoId
           ORDER BY h.lastPlayed DESC, h.lastId DESC LIMIT :limit""",
    )
    suspend fun recentlyPlayed(limit: Int): List<SongEntity>

    @Query("SELECT videoId, COUNT(*) AS plays, MAX(playedAt) AS lastPlayedAt FROM history GROUP BY videoId")
    fun observePlayStats(): Flow<List<PlayStatsRow>>

    @Query("SELECT videoId, COUNT(*) AS plays, MAX(playedAt) AS lastPlayedAt FROM history GROUP BY videoId")
    suspend fun playStats(): List<PlayStatsRow>

    // --- saved albums ---

    @Query("SELECT * FROM saved_albums WHERE browseId = :browseId")
    suspend fun savedAlbum(browseId: String): SavedAlbumEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertSavedAlbum(album: SavedAlbumEntity)

    @Update
    suspend fun updateSavedAlbum(album: SavedAlbumEntity)

    /** Deletes the album; its song rows and its download pin go with it (ON DELETE CASCADE). */
    @Query("DELETE FROM saved_albums WHERE browseId = :browseId")
    suspend fun deleteSavedAlbum(browseId: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM saved_albums WHERE browseId = :browseId)")
    fun observeIsAlbumSaved(browseId: String): Flow<Boolean>

    /** Most recently saved first. */
    @Query(
        """SELECT a.browseId, a.title, a.artists, a.artistId, a.year, a.thumbnailUrl, a.savedAt,
           (SELECT COUNT(*) FROM saved_album_songs sas WHERE sas.albumId = a.browseId) AS songCount
           FROM saved_albums a ORDER BY a.savedAt DESC, a.rowid DESC""",
    )
    suspend fun savedAlbumCounts(): List<SavedAlbumCountRow>

    @Query(
        """SELECT s.* FROM saved_album_songs sas JOIN songs s ON s.videoId = sas.videoId
           WHERE sas.albumId = :albumId ORDER BY sas.position""",
    )
    suspend fun savedAlbumSongs(albumId: String): List<SongEntity>

    @Insert
    suspend fun insertSavedAlbumSongs(rows: List<SavedAlbumSongEntity>)

    @Query("DELETE FROM saved_album_songs WHERE albumId = :albumId")
    suspend fun deleteSavedAlbumSongs(albumId: String): Int

    // --- followed artists ---

    @Query("SELECT * FROM followed_artists WHERE browseId = :browseId")
    suspend fun followedArtist(browseId: String): FollowedArtistEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertFollowedArtist(artist: FollowedArtistEntity)

    @Update
    suspend fun updateFollowedArtist(artist: FollowedArtistEntity)

    @Query("DELETE FROM followed_artists WHERE browseId = :browseId")
    suspend fun deleteFollowedArtist(browseId: String): Int

    @Query("SELECT EXISTS(SELECT 1 FROM followed_artists WHERE browseId = :browseId)")
    fun observeIsArtistFollowed(browseId: String): Flow<Boolean>

    /** Most recently followed first. */
    @Query("SELECT * FROM followed_artists ORDER BY followedAt DESC, rowid DESC")
    fun observeFollowedArtists(): Flow<List<FollowedArtistEntity>>

    @Query("SELECT * FROM followed_artists ORDER BY followedAt DESC, rowid DESC")
    suspend fun followedArtists(): List<FollowedArtistEntity>

    // --- download pins ---

    @Query("SELECT videoId FROM pinned_songs")
    fun observePinnedSongIds(): Flow<List<String>>

    /** Keeps the original `pinnedAt` when the song is already pinned. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPinnedSong(pin: PinnedSongEntity): Long

    @Query("DELETE FROM pinned_songs WHERE videoId = :videoId")
    suspend fun deletePinnedSong(videoId: String): Int

    @Query("DELETE FROM pinned_songs")
    suspend fun deleteAllPinnedSongs(): Int

    @Query("SELECT playlistId FROM pinned_playlists")
    fun observePinnedPlaylistIds(): Flow<List<Long>>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPinnedPlaylist(pin: PinnedPlaylistEntity): Long

    @Query("DELETE FROM pinned_playlists WHERE playlistId = :playlistId")
    suspend fun deletePinnedPlaylist(playlistId: Long): Int

    @Query("DELETE FROM pinned_playlists")
    suspend fun deleteAllPinnedPlaylists(): Int

    @Query("SELECT videoId FROM pinned_songs")
    suspend fun pinnedSongIds(): List<String>

    /** Every song of every pinned playlist, once. */
    @Query(
        """SELECT DISTINCT ps.videoId FROM playlist_songs ps
           JOIN pinned_playlists pp ON pp.playlistId = ps.playlistId""",
    )
    suspend fun pinnedPlaylistSongIds(): List<String>

    @Query("SELECT videoId FROM favorites")
    suspend fun favoriteIds(): List<String>

    @Query("SELECT albumId FROM pinned_albums")
    fun observePinnedAlbumIds(): Flow<List<String>>

    /** Keeps the original `pinnedAt` when the album is already pinned. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPinnedAlbum(pin: PinnedAlbumEntity): Long

    @Query("DELETE FROM pinned_albums WHERE albumId = :albumId")
    suspend fun deletePinnedAlbum(albumId: String): Int

    @Query("DELETE FROM pinned_albums")
    suspend fun deleteAllPinnedAlbums(): Int

    /** Every song of every pinned album, once. */
    @Query(
        """SELECT DISTINCT sas.videoId FROM saved_album_songs sas
           JOIN pinned_albums pa ON pa.albumId = sas.albumId""",
    )
    suspend fun pinnedAlbumSongIds(): List<String>

    /** At most [LibraryRepository.MAX_QUERY_ARGS] ids per call. */
    @Query("SELECT * FROM songs WHERE videoId IN (:videoIds)")
    suspend fun songs(videoIds: List<String>): List<SongEntity>

    // --- backup ---

    @Query("SELECT * FROM songs ORDER BY videoId")
    suspend fun allSongs(): List<SongEntity>

    @Query("SELECT * FROM favorites ORDER BY likedAt, rowid")
    suspend fun allFavorites(): List<FavoriteEntity>

    @Query("SELECT * FROM playlists ORDER BY id")
    suspend fun allPlaylists(): List<PlaylistEntity>

    @Query("SELECT * FROM playlist_songs ORDER BY playlistId, position, id")
    suspend fun allEntries(): List<PlaylistSongEntity>

    @Query("SELECT * FROM history ORDER BY playedAt, id")
    suspend fun allHistory(): List<HistoryEntity>

    @Query("SELECT * FROM saved_albums ORDER BY savedAt, rowid")
    suspend fun allSavedAlbums(): List<SavedAlbumEntity>

    @Query("SELECT * FROM saved_album_songs ORDER BY albumId, position")
    suspend fun allSavedAlbumSongs(): List<SavedAlbumSongEntity>

    @Query("SELECT * FROM followed_artists ORDER BY followedAt, rowid")
    suspend fun allFollowedArtists(): List<FollowedArtistEntity>
}
