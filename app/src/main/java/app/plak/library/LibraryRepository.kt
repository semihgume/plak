package app.plak.library

import androidx.room.withTransaction
import app.plak.innertube.Song
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The local library: favorites, playlists, play history, saved albums and followed artists. The
 * only entry point other code uses.
 *
 * Reads come as [Flow]s that emit the current value and again after every write that changes it,
 * plus one-shot `get…` variants for callers that answer single requests (Android Auto browsing).
 * Writes are `suspend` and main-safe; each runs in one transaction.
 *
 * Every song passed in is upserted into the song cache. Songs are never deleted implicitly; see
 * [deleteUnreferencedSongs].
 */
class LibraryRepository internal constructor(
    private val database: PlakDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
    private val historyLimit: Int = HISTORY_LIMIT,
) {
    private val dao = database.libraryDao()

    // --- favorites ---

    /** Favorite songs, most recently liked first. */
    fun favorites(): Flow<List<Song>> =
        dao.observeFavorites().map { rows -> rows.map { it.toSong() } }.distinctUntilChanged()

    suspend fun getFavorites(): List<Song> = dao.favorites().map { it.toSong() }

    fun isFavorite(videoId: String): Flow<Boolean> = dao.observeIsFavorite(videoId).distinctUntilChanged()

    fun favoriteIds(): Flow<Set<String>> = dao.observeFavoriteIds().map { it.toSet() }.distinctUntilChanged()

    /** Likes or unlikes [song]. Liking an already liked song keeps its original like time. */
    suspend fun setFavorite(song: Song, liked: Boolean) {
        database.withTransaction {
            if (liked) {
                val now = clock()
                dao.putSong(song.toEntity(now), onlyIfNewer = false)
                dao.insertFavorite(FavoriteEntity(song.videoId, now))
            } else {
                dao.deleteFavorite(song.videoId)
            }
        }
    }

    /** Flips the like state of [song] and returns the new state (true = liked). */
    suspend fun toggleFavorite(song: Song): Boolean = database.withTransaction {
        val liked = dao.favorite(song.videoId) == null
        setFavorite(song, liked)
        liked
    }

    // --- playlists ---

    /** All playlists, most recently updated first. */
    fun playlists(): Flow<List<PlaylistSummary>> =
        database.invalidationTracker.createFlow(*PLAYLIST_TABLES)
            .map { getPlaylists() }
            .distinctUntilChanged()

    suspend fun getPlaylists(): List<PlaylistSummary> = database.withTransaction {
        val thumbnails = dao.playlistThumbnails().groupBy({ it.playlistId }, { it.thumbnailUrl })
        dao.playlistCounts().map { row ->
            PlaylistSummary(
                id = row.id,
                name = row.name,
                songCount = row.songCount,
                thumbnailUrls = thumbnails[row.id].orEmpty().distinct().take(COVER_THUMBNAILS),
                createdAt = row.createdAt,
                updatedAt = row.updatedAt,
            )
        }
    }

    /** One playlist with its entries in order, or null once it does not exist. */
    fun playlist(id: Long): Flow<PlaylistWithSongs?> =
        database.invalidationTracker.createFlow(*PLAYLIST_TABLES)
            .map { getPlaylist(id) }
            .distinctUntilChanged()

    suspend fun getPlaylist(id: Long): PlaylistWithSongs? = database.withTransaction {
        val playlist = dao.playlistRow(id) ?: return@withTransaction null
        PlaylistWithSongs(
            id = playlist.id,
            name = playlist.name,
            createdAt = playlist.createdAt,
            updatedAt = playlist.updatedAt,
            entries = dao.playlistEntries(id).map { it.toEntry() },
        )
    }

    /**
     * Creates an empty playlist and returns its id. The name is trimmed; duplicates are allowed.
     * @throws IllegalArgumentException if the name is blank.
     */
    suspend fun createPlaylist(name: String): Long {
        val cleanName = validName(name)
        val now = clock()
        return dao.insertPlaylist(PlaylistEntity(name = cleanName, createdAt = now, updatedAt = now))
    }

    /**
     * @throws IllegalArgumentException if the name is blank.
     * @throws PlaylistNotFoundException if there is no such playlist.
     */
    suspend fun renamePlaylist(id: Long, name: String) {
        val cleanName = validName(name)
        if (dao.renamePlaylist(id, cleanName, clock()) == 0) throw PlaylistNotFoundException(id)
    }

    /** Deletes the playlist and its entries. Returns false if it did not exist. */
    suspend fun deletePlaylist(id: Long): Boolean = dao.deletePlaylist(id) > 0

    /**
     * Appends [songs] in order to the end of the playlist. A song already in the playlist is added
     * again as a new entry.
     * @throws PlaylistNotFoundException if there is no such playlist.
     */
    suspend fun addToPlaylist(playlistId: Long, songs: List<Song>) {
        database.withTransaction {
            if (dao.playlistRow(playlistId) == null) throw PlaylistNotFoundException(playlistId)
            if (songs.isEmpty()) return@withTransaction
            val now = clock()
            songs.distinctBy { it.videoId }.forEach { dao.putSong(it.toEntity(now), onlyIfNewer = false) }
            val start = dao.entryCount(playlistId)
            dao.insertEntries(
                songs.mapIndexed { i, song ->
                    PlaylistSongEntity(playlistId = playlistId, videoId = song.videoId, position = start + i, addedAt = now)
                },
            )
            dao.touchPlaylist(playlistId, now)
        }
    }

    /**
     * Removes one entry (see [PlaylistEntry.entryId]) and closes the gap. Returns false if the
     * entry did not exist.
     */
    suspend fun removeFromPlaylist(entryId: Long): Boolean = takeFromPlaylist(entryId) != null

    /**
     * Like [removeFromPlaylist], but returns what was removed so [restoreToPlaylist] can undo it,
     * or null if the entry did not exist.
     */
    suspend fun takeFromPlaylist(entryId: Long): RemovedPlaylistEntry? = database.withTransaction {
        val entry = dao.entry(entryId) ?: return@withTransaction null
        val song = dao.song(entry.videoId) ?: return@withTransaction null
        dao.deleteEntry(entryId)
        dao.shiftPositions(entry.playlistId, from = entry.position + 1, to = Int.MAX_VALUE, delta = -1)
        dao.touchPlaylist(entry.playlistId, clock())
        RemovedPlaylistEntry(entry.playlistId, entry.position, entry.addedAt, song.toSong())
    }

    /**
     * Puts a removed entry back at its old position (or at the end if the playlist has become
     * shorter), with its original added time. Returns false, writing nothing, if the playlist
     * no longer exists.
     */
    suspend fun restoreToPlaylist(removed: RemovedPlaylistEntry): Boolean = database.withTransaction {
        if (dao.playlistRow(removed.playlistId) == null) return@withTransaction false
        val now = clock()
        dao.putSong(removed.song.toEntity(now), onlyIfNewer = true)
        val position = removed.position.coerceIn(0, dao.entryCount(removed.playlistId))
        dao.shiftPositions(removed.playlistId, from = position, to = Int.MAX_VALUE, delta = 1)
        dao.insertEntries(
            listOf(
                PlaylistSongEntity(
                    playlistId = removed.playlistId,
                    videoId = removed.song.videoId,
                    position = position,
                    addedAt = removed.addedAt,
                ),
            ),
        )
        dao.touchPlaylist(removed.playlistId, now)
        true
    }

    /**
     * Moves the entry at [fromPosition] to [toPosition]; the entries in between shift by one.
     * @throws PlaylistNotFoundException if there is no such playlist.
     * @throws IndexOutOfBoundsException if either position is outside 0 until song count.
     */
    suspend fun moveInPlaylist(playlistId: Long, fromPosition: Int, toPosition: Int) {
        database.withTransaction {
            if (dao.playlistRow(playlistId) == null) throw PlaylistNotFoundException(playlistId)
            val count = dao.entryCount(playlistId)
            if (fromPosition !in 0 until count || toPosition !in 0 until count) {
                throw IndexOutOfBoundsException("Move $fromPosition -> $toPosition in a playlist of $count songs")
            }
            if (fromPosition == toPosition) return@withTransaction
            val moving = dao.entryAt(playlistId, fromPosition)
                ?: error("Playlist $playlistId has no entry at position $fromPosition")
            if (fromPosition < toPosition) {
                dao.shiftPositions(playlistId, from = fromPosition + 1, to = toPosition, delta = -1)
            } else {
                dao.shiftPositions(playlistId, from = toPosition, to = fromPosition - 1, delta = 1)
            }
            dao.setPosition(moving.id, toPosition)
            dao.touchPlaylist(playlistId, clock())
        }
    }

    // --- saved albums ---

    /** Saved albums with their song counts, most recently saved first. */
    fun savedAlbums(): Flow<List<SavedAlbumSummary>> =
        database.invalidationTracker.createFlow(*ALBUM_LIST_TABLES)
            .map { getSavedAlbums() }
            .distinctUntilChanged()

    suspend fun getSavedAlbums(): List<SavedAlbumSummary> = dao.savedAlbumCounts().map {
        SavedAlbumSummary(it.browseId, it.title, it.artists, it.artistId, it.year, it.thumbnailUrl, it.songCount, it.savedAt)
    }

    /** One saved album with its songs in album order, or null while it is not saved. */
    fun savedAlbum(browseId: String): Flow<SavedAlbum?> =
        database.invalidationTracker.createFlow(*ALBUM_TABLES)
            .map { getSavedAlbum(browseId) }
            .distinctUntilChanged()

    suspend fun getSavedAlbum(browseId: String): SavedAlbum? = database.withTransaction {
        val album = dao.savedAlbum(browseId) ?: return@withTransaction null
        SavedAlbum(
            details = AlbumDetails(
                album.browseId, album.title, album.artists, album.artistId, album.year, album.thumbnailUrl, album.playlistId,
            ),
            savedAt = album.savedAt,
            songs = dao.savedAlbumSongs(browseId).map { it.toSong() },
        )
    }

    fun isAlbumSaved(browseId: String): Flow<Boolean> = dao.observeIsAlbumSaved(browseId).distinctUntilChanged()

    /**
     * Saves [album] with [songs] in that order. Saving an album that is saved already replaces its
     * details and its song list and keeps the original save time (and its download pin).
     * @throws IllegalArgumentException if the browse id does not have the shape of one.
     */
    suspend fun saveAlbum(album: AlbumDetails, songs: List<Song>) {
        val browseId = requireNotNull(catalogIdOrNull(album.browseId)) { "Not an album id" }
        database.withTransaction {
            val now = clock()
            val existing = dao.savedAlbum(browseId)
            val entity = SavedAlbumEntity(
                browseId = browseId,
                title = album.title,
                artists = album.artists,
                artistId = catalogIdOrNull(album.artistId),
                year = album.year,
                thumbnailUrl = album.thumbnailUrl,
                playlistId = catalogIdOrNull(album.playlistId),
                savedAt = existing?.savedAt ?: now,
            )
            if (existing == null) dao.insertSavedAlbum(entity) else dao.updateSavedAlbum(entity)
            songs.distinctBy { it.videoId }.forEach { dao.putSong(it.toEntity(now), onlyIfNewer = false) }
            dao.deleteSavedAlbumSongs(browseId)
            dao.insertSavedAlbumSongs(songs.mapIndexed { i, song -> SavedAlbumSongEntity(browseId, i, song.videoId) })
        }
    }

    /**
     * Removes a saved album and its download pin; its songs stay in the song cache. Returns false
     * if it was not saved.
     */
    suspend fun removeAlbum(browseId: String): Boolean = dao.deleteSavedAlbum(browseId) > 0

    // --- followed artists ---

    /** Followed artists, most recently followed first. */
    fun followedArtists(): Flow<List<FollowedArtist>> =
        dao.observeFollowedArtists().map { rows -> rows.map { it.toModel() } }.distinctUntilChanged()

    suspend fun getFollowedArtists(): List<FollowedArtist> = dao.followedArtists().map { it.toModel() }

    fun isArtistFollowed(browseId: String): Flow<Boolean> = dao.observeIsArtistFollowed(browseId).distinctUntilChanged()

    /**
     * Follows an artist. Following again updates the name and artwork and keeps the original
     * follow time.
     * @throws IllegalArgumentException if the browse id does not have the shape of one.
     */
    suspend fun followArtist(browseId: String, name: String, thumbnailUrl: String?) {
        val id = requireNotNull(catalogIdOrNull(browseId)) { "Not an artist id" }
        database.withTransaction {
            val existing = dao.followedArtist(id)
            if (existing == null) {
                dao.insertFollowedArtist(FollowedArtistEntity(id, name, thumbnailUrl, clock()))
            } else {
                dao.updateFollowedArtist(existing.copy(name = name, thumbnailUrl = thumbnailUrl ?: existing.thumbnailUrl))
            }
        }
    }

    /** Returns false if the artist was not followed. */
    suspend fun unfollowArtist(browseId: String): Boolean = dao.deleteFollowedArtist(browseId) > 0

    private fun FollowedArtistEntity.toModel() = FollowedArtist(browseId, name, thumbnailUrl, followedAt)

    // --- history ---

    /** Distinct songs, most recently played first. */
    fun recentlyPlayed(limit: Int): Flow<List<Song>> {
        require(limit > 0) { "limit must be positive, was $limit" }
        return dao.observeRecentlyPlayed(limit).map { rows -> rows.map { it.toSong() } }.distinctUntilChanged()
    }

    suspend fun getRecentlyPlayed(limit: Int): List<Song> {
        require(limit > 0) { "limit must be positive, was $limit" }
        return dao.recentlyPlayed(limit).map { it.toSong() }
    }

    /** Play count and last play of every song in the history, by video id; for sorting lists. */
    fun playStats(): Flow<Map<String, PlayStats>> =
        dao.observePlayStats().map { rows -> rows.toStats() }.distinctUntilChanged()

    suspend fun getPlayStats(): Map<String, PlayStats> = dao.playStats().toStats()

    private fun List<PlayStatsRow>.toStats(): Map<String, PlayStats> =
        associate { it.videoId to PlayStats(it.plays, it.lastPlayedAt) }

    /** Records one play. History keeps the newest [HISTORY_LIMIT] plays. */
    suspend fun recordPlay(song: Song, playedAt: Long = clock()) {
        database.withTransaction {
            dao.putSong(song.toEntity(clock()), onlyIfNewer = false)
            dao.insertHistory(HistoryEntity(videoId = song.videoId, playedAt = playedAt))
            if (dao.historyCount() > historyLimit) dao.pruneHistory(historyLimit)
        }
    }

    suspend fun clearHistory() {
        dao.clearHistory()
    }

    // --- download pins ---

    /** Songs pinned for download on their own. */
    fun pinnedSongIds(): Flow<Set<String>> = dao.observePinnedSongIds().map { it.toSet() }.distinctUntilChanged()

    /** Pins or unpins [song] for download. Pinning stores its metadata; pinning twice keeps the first pin time. */
    suspend fun setSongPinned(song: Song, pinned: Boolean) {
        database.withTransaction {
            if (pinned) {
                val now = clock()
                dao.putSong(song.toEntity(now), onlyIfNewer = false)
                dao.insertPinnedSong(PinnedSongEntity(song.videoId, now))
            } else {
                dao.deletePinnedSong(song.videoId)
            }
        }
    }

    /** Playlists pinned for download. A deleted playlist loses its pin. */
    fun pinnedPlaylistIds(): Flow<Set<Long>> = dao.observePinnedPlaylistIds().map { it.toSet() }.distinctUntilChanged()

    /**
     * Pins or unpins a playlist for download. Unpinning a playlist that does not exist does nothing.
     * @throws PlaylistNotFoundException when pinning a playlist that does not exist.
     */
    suspend fun setPlaylistPinned(playlistId: Long, pinned: Boolean) {
        database.withTransaction {
            if (pinned) {
                if (dao.playlistRow(playlistId) == null) throw PlaylistNotFoundException(playlistId)
                dao.insertPinnedPlaylist(PinnedPlaylistEntity(playlistId, clock()))
            } else {
                dao.deletePinnedPlaylist(playlistId)
            }
        }
    }

    /** Saved albums pinned for download. An album removed from the library loses its pin. */
    fun pinnedAlbumIds(): Flow<Set<String>> = dao.observePinnedAlbumIds().map { it.toSet() }.distinctUntilChanged()

    /**
     * Pins or unpins a saved album for download. Unpinning an album that is not saved does nothing.
     * @throws AlbumNotFoundException when pinning an album that is not saved.
     */
    suspend fun setAlbumPinned(browseId: String, pinned: Boolean) {
        database.withTransaction {
            if (pinned) {
                if (dao.savedAlbum(browseId) == null) throw AlbumNotFoundException(browseId)
                dao.insertPinnedAlbum(PinnedAlbumEntity(browseId, clock()))
            } else {
                dao.deletePinnedAlbum(browseId)
            }
        }
    }

    /** Removes every song, playlist and album pin. */
    suspend fun unpinAll() {
        database.withTransaction {
            dao.deleteAllPinnedSongs()
            dao.deleteAllPinnedPlaylists()
            dao.deleteAllPinnedAlbums()
        }
    }

    /**
     * What could make songs wanted on the phone, read from one snapshot; emits again whenever a pin,
     * a pinned playlist's or saved album's songs or the likes change (and possibly on other writes to those tables).
     */
    fun downloadSources(): Flow<DownloadSources> =
        database.invalidationTracker.createFlow(*DOWNLOAD_TABLES)
            .map { getDownloadSources() }
            .distinctUntilChanged()

    suspend fun getDownloadSources(): DownloadSources = database.withTransaction {
        DownloadSources(
            pinnedSongIds = dao.pinnedSongIds().toSet(),
            pinnedPlaylistSongIds = dao.pinnedPlaylistSongIds().toSet(),
            likedSongIds = dao.favoriteIds().toSet(),
            pinnedAlbumSongIds = dao.pinnedAlbumSongIds().toSet(),
        )
    }

    /** The stored metadata of [videoIds], by video id; ids without a stored song are left out. */
    suspend fun getSongs(videoIds: Collection<String>): Map<String, Song> {
        val result = HashMap<String, Song>(videoIds.size)
        videoIds.distinct().chunked(MAX_QUERY_ARGS).forEach { chunk ->
            dao.songs(chunk).forEach { result[it.videoId] = it.toSong() }
        }
        return result
    }

    // --- maintenance ---

    /**
     * Deletes cached songs that no favorite, playlist entry, history row, download pin or saved
     * album refers to.
     * Never called implicitly. Returns the number of songs deleted.
     */
    suspend fun deleteUnreferencedSongs(): Int = dao.deleteUnreferencedSongs()

    companion object {
        /** SQLite before 3.32 (minSdk 26 ships 3.18) allows at most 999 bound variables per statement. */
        internal const val MAX_QUERY_ARGS = 900

        private val DOWNLOAD_TABLES = arrayOf(
            "pinned_songs", "pinned_playlists", "playlist_songs", "favorites", "pinned_albums", "saved_album_songs",
        )

        /** The list shows no song metadata, so it does not follow `songs` (written on every play). */
        private val ALBUM_LIST_TABLES = arrayOf("saved_albums", "saved_album_songs")

        private val ALBUM_TABLES = arrayOf("saved_albums", "saved_album_songs", "songs")

        /** History is pruned to this many newest plays. */
        const val HISTORY_LIMIT = 50_000

        /** Thumbnails in [PlaylistSummary.thumbnailUrls]. */
        const val COVER_THUMBNAILS = 4

        private val PLAYLIST_TABLES = arrayOf("playlists", "playlist_songs", "songs")

        internal fun validName(name: String): String {
            val trimmed = name.trim()
            require(trimmed.isNotEmpty()) { "Playlist name must not be blank" }
            return trimmed
        }
    }
}
