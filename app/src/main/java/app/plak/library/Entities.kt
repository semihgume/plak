package app.plak.library

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import app.plak.innertube.Song

// Schema version 4 (version 1, plus the two download pin tables in 2, plus the song's artist and
// album ids in 3, plus saved albums, followed artists and album pins in 4). Any change to these classes needs
// a new database version and a migration; see PlakDatabase and Migrations. Foreign keys to `songs` use the default NO ACTION, so a song row can only be
// deleted once nothing references it.

/** Metadata cache for every song the library references. */
@Entity(tableName = "songs")
internal data class SongEntity(
    @PrimaryKey val videoId: String,
    val title: String,
    val artists: String,
    val album: String?,
    val durationText: String?,
    val thumbnailUrl: String?,
    /** Browse id of the song's first linked artist. Added in schema version 3. */
    val artistId: String?,
    /** Browse id of the song's album. Added in schema version 3. */
    val albumId: String?,
    /** Epoch ms of the last metadata write. */
    val updatedAt: Long,
)

@Entity(
    tableName = "favorites",
    foreignKeys = [ForeignKey(entity = SongEntity::class, parentColumns = ["videoId"], childColumns = ["videoId"])],
    indices = [Index("likedAt")],
)
internal data class FavoriteEntity(
    @PrimaryKey val videoId: String,
    val likedAt: Long,
)

@Entity(tableName = "playlists", indices = [Index("updatedAt")])
internal data class PlaylistEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * One slot in a playlist. The same song may occupy several slots. [position] is dense 0..n-1 per
 * playlist; it is deliberately not a unique index because shifting positions with a single UPDATE
 * passes through transient duplicates.
 */
@Entity(
    tableName = "playlist_songs",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(entity = SongEntity::class, parentColumns = ["videoId"], childColumns = ["videoId"]),
    ],
    indices = [Index("playlistId", "position"), Index("videoId")],
)
internal data class PlaylistSongEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val playlistId: Long,
    val videoId: String,
    val position: Int,
    val addedAt: Long,
)

/** One row per play. */
@Entity(
    tableName = "history",
    foreignKeys = [ForeignKey(entity = SongEntity::class, parentColumns = ["videoId"], childColumns = ["videoId"])],
    indices = [Index("videoId", "playedAt"), Index("playedAt")],
)
internal data class HistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val videoId: String,
    val playedAt: Long,
)

/**
 * A song kept on the phone on its own (pinned for download), not through a playlist or a like.
 * Added in schema version 2. Its metadata lives in `songs`, which is why the row references it.
 */
@Entity(
    tableName = "pinned_songs",
    foreignKeys = [ForeignKey(entity = SongEntity::class, parentColumns = ["videoId"], childColumns = ["videoId"])],
)
internal data class PinnedSongEntity(
    @PrimaryKey val videoId: String,
    val pinnedAt: Long,
)

/**
 * A playlist whose songs are all kept on the phone, including songs added to it later. Added in
 * schema version 2; deleting the playlist deletes its pin.
 */
@Entity(
    tableName = "pinned_playlists",
    foreignKeys = [
        ForeignKey(
            entity = PlaylistEntity::class, parentColumns = ["id"], childColumns = ["playlistId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
internal data class PinnedPlaylistEntity(
    @PrimaryKey val playlistId: Long,
    val pinnedAt: Long,
)

/**
 * An album saved to the library, stored with its songs (see [SavedAlbumSongEntity]) so that it
 * opens without a network. Added in schema version 4. [browseId] is the album's browse id.
 */
@Entity(tableName = "saved_albums")
internal data class SavedAlbumEntity(
    @PrimaryKey val browseId: String,
    val title: String,
    /** The album's artists as display text. */
    val artists: String,
    /** Browse id of the album's first linked artist; null for compilations. */
    val artistId: String?,
    val year: String?,
    val thumbnailUrl: String?,
    /** The album's audio playlist id, when the album page gave one. */
    val playlistId: String?,
    val savedAt: Long,
)

/**
 * One song of a saved album, in album order. [position] is dense 0..n-1 per album. Added in schema
 * version 4; deleting the album deletes its rows, while the songs stay in `songs`.
 */
@Entity(
    tableName = "saved_album_songs",
    primaryKeys = ["albumId", "position"],
    foreignKeys = [
        ForeignKey(
            entity = SavedAlbumEntity::class, parentColumns = ["browseId"], childColumns = ["albumId"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(entity = SongEntity::class, parentColumns = ["videoId"], childColumns = ["videoId"]),
    ],
    indices = [Index("videoId")],
)
internal data class SavedAlbumSongEntity(
    val albumId: String,
    val position: Int,
    val videoId: String,
)

/** An artist the user follows: a bookmark to the artist's page. Added in schema version 4. */
@Entity(tableName = "followed_artists")
internal data class FollowedArtistEntity(
    @PrimaryKey val browseId: String,
    val name: String,
    val thumbnailUrl: String?,
    val followedAt: Long,
)

/**
 * A saved album whose songs are all kept on the phone. Added in schema version 4; removing the
 * album from the library deletes its pin.
 */
@Entity(
    tableName = "pinned_albums",
    foreignKeys = [
        ForeignKey(
            entity = SavedAlbumEntity::class, parentColumns = ["browseId"], childColumns = ["albumId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
internal data class PinnedAlbumEntity(
    @PrimaryKey val albumId: String,
    val pinnedAt: Long,
)

/** A saved album with its song count, as read back for [SavedAlbumSummary]. */
internal data class SavedAlbumCountRow(
    val browseId: String,
    val title: String,
    val artists: String,
    val artistId: String?,
    val year: String?,
    val thumbnailUrl: String?,
    val savedAt: Long,
    val songCount: Int,
)

/** A playlist slot joined with its song, as read back for [PlaylistWithSongs]. */
internal data class PlaylistEntryRow(
    @ColumnInfo(name = "entryId") val entryId: Long,
    val position: Int,
    val addedAt: Long,
    val videoId: String,
    val title: String,
    val artists: String,
    val album: String?,
    val durationText: String?,
    val thumbnailUrl: String?,
    val artistId: String?,
    val albumId: String?,
)

internal data class PlaylistCountRow(
    val id: Long,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val songCount: Int,
)

internal data class PlaylistThumbnailRow(val playlistId: Long, val thumbnailUrl: String)

internal fun Song.toEntity(updatedAt: Long) = SongEntity(
    videoId = videoId,
    title = title,
    artists = artists,
    album = album,
    durationText = durationText,
    thumbnailUrl = thumbnailUrl,
    artistId = artistId,
    albumId = albumId,
    updatedAt = updatedAt,
)

internal fun SongEntity.toSong() = Song(
    videoId = videoId,
    title = title,
    artists = artists,
    album = album,
    durationText = durationText,
    thumbnailUrl = thumbnailUrl,
    artistId = artistId,
    albumId = albumId,
)

internal fun PlaylistEntryRow.toEntry() = PlaylistEntry(
    entryId = entryId,
    position = position,
    addedAt = addedAt,
    song = Song(videoId, title, artists, album, durationText, thumbnailUrl, artistId, albumId),
)

/** Query result: plays of one song in the kept history. */
internal data class PlayStatsRow(val videoId: String, val plays: Int, val lastPlayedAt: Long)
