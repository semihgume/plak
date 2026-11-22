package app.plak.library

import androidx.room.withTransaction
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Exports the whole library as JSON and merges such a file back in.
 *
 * Format (version 1): `{"format": "plak-library", "version": 1, "exportedAt": ms, "songs": [...],
 * "favorites": [...], "playlists": [{"name", "createdAt", "updatedAt", "entries": [...]}],
 * "history": [...], "albums": [...], "artists": [...]}`. A song is `{"videoId", "title", "artists",
 * "album", "durationText", "thumbnailUrl", "artistId", "albumId", "updatedAt"}`; the fields after
 * `artists` may be null or absent (`artistId` and `albumId` were added later and are absent from
 * older backups). A saved album is `{"browseId", "title", "artists", "artistId", "year",
 * "thumbnailUrl", "playlistId", "savedAt", "songs": [videoId...]}` and a followed artist
 * `{"browseId", "name", "thumbnailUrl", "followedAt"}`; both lists were added later and are absent
 * from older backups. Download pins are not part of a backup.
 * Playlist entries and album songs are in their own order. Unknown fields are ignored, so a
 * later version may add fields without bumping [VERSION]; removing or changing the meaning of a
 * field needs a new version.
 */
class LibraryBackup internal constructor(
    private val database: PlakDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val historyLimit: Int = LibraryRepository.HISTORY_LIMIT,
) {
    private val dao = database.libraryDao()

    /** The whole library as backup JSON, read from one consistent snapshot. */
    suspend fun export(): String {
        val backup = database.withTransaction {
            val entriesByPlaylist = dao.allEntries().groupBy { it.playlistId }
            val songsByAlbum = dao.allSavedAlbumSongs().groupBy({ it.albumId }, { it.videoId })
            BackupFile(
                format = FORMAT,
                version = VERSION,
                exportedAt = clock(),
                songs = dao.allSongs().map {
                    BackupSong(
                        it.videoId, it.title, it.artists, it.album, it.durationText, it.thumbnailUrl,
                        it.artistId, it.albumId, it.updatedAt,
                    )
                },
                favorites = dao.allFavorites().map { BackupFavorite(it.videoId, it.likedAt) },
                playlists = dao.allPlaylists().map { p ->
                    BackupPlaylist(
                        name = p.name,
                        createdAt = p.createdAt,
                        updatedAt = p.updatedAt,
                        entries = entriesByPlaylist[p.id].orEmpty().map { BackupEntry(it.videoId, it.addedAt) },
                    )
                },
                history = dao.allHistory().map { BackupPlay(it.videoId, it.playedAt) },
                albums = dao.allSavedAlbums().map { a ->
                    BackupAlbum(
                        browseId = a.browseId,
                        title = a.title,
                        artists = a.artists,
                        artistId = a.artistId,
                        year = a.year,
                        thumbnailUrl = a.thumbnailUrl,
                        playlistId = a.playlistId,
                        savedAt = a.savedAt,
                        songs = songsByAlbum[a.browseId].orEmpty(),
                    )
                },
                artists = dao.allFollowedArtists().map { BackupArtist(it.browseId, it.name, it.thumbnailUrl, it.followedAt) },
            )
        }
        return json.encodeToString(BackupFile.serializer(), backup)
    }

    /**
     * Merges a backup into the library in one transaction; see the class comment for the format.
     *
     * - songs are upserted (a backup row older than the stored row is ignored);
     * - favorites are unioned, keeping the earlier like time;
     * - a play is added unless one with the same song and time exists;
     * - a playlist is skipped if one with the same name and the same ordered songs existed before
     *   the import, otherwise it is added as a new playlist;
     * - a saved album or followed artist is added unless the library has it already, in which case
     *   the library's own one is kept as it is; one whose id is malformed is left out.
     *
     * Importing the same text twice changes nothing the second time.
     * @throws InvalidBackupException if the text is not a backup this version can read; nothing is
     *   changed then.
     */
    suspend fun import(json: String): ImportResult {
        val backup = parse(json)
        return database.withTransaction { merge(backup) }
    }

    private suspend fun merge(backup: BackupFile): ImportResult {
        var songsAdded = 0
        var songsUpdated = 0
        for (s in backup.songs) {
            val entity = SongEntity(
                s.videoId, s.title, s.artists, s.album, s.durationText, s.thumbnailUrl,
                catalogIdOrNull(s.artistId), catalogIdOrNull(s.albumId), s.updatedAt,
            )
            when (dao.putSong(entity, onlyIfNewer = true)) {
                SongWrite.ADDED -> songsAdded++
                SongWrite.UPDATED -> songsUpdated++
                SongWrite.UNCHANGED -> Unit
            }
        }

        var favoritesAdded = 0
        var favoritesUpdated = 0
        for (f in backup.favorites) {
            val existing = dao.favorite(f.videoId)
            when {
                existing == null -> {
                    dao.insertFavorite(FavoriteEntity(f.videoId, f.likedAt))
                    favoritesAdded++
                }
                f.likedAt < existing.likedAt -> {
                    dao.setLikedAt(f.videoId, f.likedAt)
                    favoritesUpdated++
                }
            }
        }

        // Compare against the playlists that existed before this import, so a backup holding two
        // identical playlists restores both.
        val existingKeys = existingPlaylistKeys()
        var playlistsAdded = 0
        var playlistsSkipped = 0
        for (p in backup.playlists) {
            val name = p.name.trim()
            if (PlaylistKey(name, p.entries.map { it.videoId }) in existingKeys) {
                playlistsSkipped++
                continue
            }
            val id = dao.insertPlaylist(PlaylistEntity(name = name, createdAt = p.createdAt, updatedAt = p.updatedAt))
            dao.insertEntries(
                p.entries.mapIndexed { i, e ->
                    PlaylistSongEntity(playlistId = id, videoId = e.videoId, position = i, addedAt = e.addedAt)
                },
            )
            playlistsAdded++
        }

        val insertedPlays = ArrayList<Long>()
        for (h in backup.history) {
            if (!dao.historyExists(h.videoId, h.playedAt)) {
                insertedPlays += dao.insertHistory(HistoryEntity(videoId = h.videoId, playedAt = h.playedAt))
            }
        }
        // Plays older than the newest [historyLimit] are dropped again at once; only the ones that
        // survive count, so a repeated import of an old backup reports no change.
        var historyAdded = insertedPlays.size
        if (dao.historyCount() > historyLimit && dao.pruneHistory(historyLimit) > 0) {
            val kept = dao.historyIds().toHashSet()
            historyAdded = insertedPlays.count { it in kept }
        }

        var albumsAdded = 0
        for (a in backup.albums) {
            val browseId = catalogIdOrNull(a.browseId) ?: continue
            if (dao.savedAlbum(browseId) != null) continue
            dao.insertSavedAlbum(
                SavedAlbumEntity(
                    browseId = browseId,
                    title = a.title,
                    artists = a.artists,
                    artistId = catalogIdOrNull(a.artistId),
                    year = a.year,
                    thumbnailUrl = a.thumbnailUrl,
                    playlistId = catalogIdOrNull(a.playlistId),
                    savedAt = a.savedAt,
                ),
            )
            dao.insertSavedAlbumSongs(a.songs.mapIndexed { i, videoId -> SavedAlbumSongEntity(browseId, i, videoId) })
            albumsAdded++
        }

        var artistsAdded = 0
        for (a in backup.artists) {
            val browseId = catalogIdOrNull(a.browseId) ?: continue
            if (dao.followedArtist(browseId) != null) continue
            dao.insertFollowedArtist(FollowedArtistEntity(browseId, a.name, a.thumbnailUrl, a.followedAt))
            artistsAdded++
        }

        return ImportResult(
            songsAdded = songsAdded,
            songsUpdated = songsUpdated,
            favoritesAdded = favoritesAdded,
            favoritesUpdated = favoritesUpdated,
            playlistsAdded = playlistsAdded,
            playlistsSkipped = playlistsSkipped,
            historyAdded = historyAdded,
            albumsAdded = albumsAdded,
            artistsAdded = artistsAdded,
        )
    }

    private data class PlaylistKey(val name: String, val videoIds: List<String>)

    private suspend fun existingPlaylistKeys(): Set<PlaylistKey> {
        val entries = dao.allEntries().groupBy({ it.playlistId }, { it.videoId })
        return dao.allPlaylists().mapTo(HashSet()) { PlaylistKey(it.name, entries[it.id].orEmpty()) }
    }

    companion object {
        const val FORMAT = "plak-library"
        const val VERSION = 1

        private val json = Json {
            ignoreUnknownKeys = true
            prettyPrint = true
            encodeDefaults = true
        }

        /** Parses and validates everything up front, so a bad file fails before any write. */
        internal fun parse(text: String): BackupFile {
            val root = try {
                json.parseToJsonElement(text).jsonObject
            } catch (e: SerializationException) {
                throw InvalidBackupException("Not a Plak library backup: the text is not valid JSON", e)
            } catch (e: IllegalArgumentException) {
                throw InvalidBackupException("Not a Plak library backup: expected a JSON object", e)
            }
            checkHeader(root)
            val backup = try {
                json.decodeFromJsonElement(BackupFile.serializer(), root)
            } catch (e: SerializationException) {
                throw InvalidBackupException("Damaged Plak library backup: ${e.message}", e)
            } catch (e: IllegalArgumentException) {
                throw InvalidBackupException("Damaged Plak library backup: ${e.message}", e)
            }
            validate(backup)
            return backup
        }

        private fun checkHeader(root: JsonObject) {
            val format = (root["format"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (format != FORMAT) {
                throw InvalidBackupException("Not a Plak library backup (format is ${format ?: "missing"})")
            }
            val version = (root["version"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                ?: throw InvalidBackupException("Plak library backup without a valid version")
            if (version > VERSION) {
                throw InvalidBackupException(
                    "This backup was made by a newer Plak (backup version $version, this app reads up to $VERSION)",
                )
            }
            if (version < 1) throw InvalidBackupException("Unknown Plak library backup version $version")
        }

        private fun validate(backup: BackupFile) {
            val songIds = HashSet<String>()
            for (s in backup.songs) {
                if (s.videoId.isBlank()) throw InvalidBackupException("Damaged backup: a song has no videoId")
                if (!songIds.add(s.videoId)) {
                    throw InvalidBackupException("Damaged backup: song ${s.videoId} is listed twice")
                }
            }
            fun requireSong(videoId: String, where: String) {
                if (videoId !in songIds) {
                    throw InvalidBackupException("Damaged backup: $where refers to song $videoId, which is not in the backup")
                }
            }
            val liked = HashSet<String>()
            for (f in backup.favorites) {
                requireSong(f.videoId, "a favorite")
                if (!liked.add(f.videoId)) {
                    throw InvalidBackupException("Damaged backup: favorite ${f.videoId} is listed twice")
                }
            }
            for (p in backup.playlists) {
                if (p.name.isBlank()) throw InvalidBackupException("Damaged backup: a playlist has a blank name")
                p.entries.forEach { requireSong(it.videoId, "playlist \"${p.name.trim()}\"") }
            }
            backup.history.forEach { requireSong(it.videoId, "the play history") }
            val albums = HashSet<String>()
            for (a in backup.albums) {
                if (!albums.add(a.browseId)) throw InvalidBackupException("Damaged backup: an album is listed twice")
                a.songs.forEach { requireSong(it, "a saved album") }
            }
            val artists = HashSet<String>()
            for (a in backup.artists) {
                if (!artists.add(a.browseId)) throw InvalidBackupException("Damaged backup: an artist is listed twice")
            }
        }
    }
}

@Serializable
internal data class BackupFile(
    val format: String,
    val version: Int,
    val exportedAt: Long = 0,
    val songs: List<BackupSong> = emptyList(),
    val favorites: List<BackupFavorite> = emptyList(),
    val playlists: List<BackupPlaylist> = emptyList(),
    val history: List<BackupPlay> = emptyList(),
    val albums: List<BackupAlbum> = emptyList(),
    val artists: List<BackupArtist> = emptyList(),
)

@Serializable
internal data class BackupSong(
    val videoId: String,
    val title: String,
    val artists: String,
    val album: String? = null,
    val durationText: String? = null,
    val thumbnailUrl: String? = null,
    val artistId: String? = null,
    val albumId: String? = null,
    val updatedAt: Long = 0,
)

@Serializable
internal data class BackupFavorite(val videoId: String, val likedAt: Long)

@Serializable
internal data class BackupPlaylist(
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    val entries: List<BackupEntry> = emptyList(),
)

@Serializable
internal data class BackupEntry(val videoId: String, val addedAt: Long)

@Serializable
internal data class BackupPlay(val videoId: String, val playedAt: Long)

@Serializable
internal data class BackupAlbum(
    val browseId: String,
    val title: String,
    val artists: String,
    val artistId: String? = null,
    val year: String? = null,
    val thumbnailUrl: String? = null,
    val playlistId: String? = null,
    val savedAt: Long = 0,
    /** Video ids in album order. */
    val songs: List<String> = emptyList(),
)

@Serializable
internal data class BackupArtist(
    val browseId: String,
    val name: String,
    val thumbnailUrl: String? = null,
    val followedAt: Long = 0,
)
