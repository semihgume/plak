package app.plak.library

import app.plak.innertube.Song

/**
 * Everything in the library that can make a song wanted on the phone, as video ids. Whether liked
 * songs count is a setting, applied by the download engine.
 */
data class DownloadSources(
    /** Songs pinned on their own. */
    val pinnedSongIds: Set<String>,
    /** Songs of pinned playlists. */
    val pinnedPlaylistSongIds: Set<String>,
    val likedSongIds: Set<String>,
    /** Songs of pinned saved albums. */
    val pinnedAlbumSongIds: Set<String> = emptySet(),
)

/** A playlist as shown in a list: enough for a row with a cover collage. */
data class PlaylistSummary(
    val id: Long,
    val name: String,
    val songCount: Int,
    /** Up to 4 distinct thumbnail URLs, taken in playlist order, for a cover collage. */
    val thumbnailUrls: List<String>,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * One slot of a playlist. [entryId] identifies the slot (the same song can appear in several);
 * [position] is 0-based and dense.
 */
data class PlaylistEntry(
    val entryId: Long,
    val position: Int,
    val song: Song,
    val addedAt: Long,
)

/**
 * A playlist slot that was just taken out, with everything [LibraryRepository.restoreToPlaylist]
 * needs to put it back: where it was and when the song was added.
 */
data class RemovedPlaylistEntry(
    val playlistId: Long,
    val position: Int,
    val addedAt: Long,
    val song: Song,
)

data class PlaylistWithSongs(
    val id: Long,
    val name: String,
    val createdAt: Long,
    val updatedAt: Long,
    /** Ordered by [PlaylistEntry.position]. */
    val entries: List<PlaylistEntry>,
) {
    val songs: List<Song> get() = entries.map { it.song }
}

/** An album as it is saved to the library: what the album page showed, without its songs. */
data class AlbumDetails(
    /** The album's browse id. */
    val browseId: String,
    val title: String,
    /** The album's artists as display text. */
    val artists: String,
    /** Browse id of the album's first linked artist; null for compilations. */
    val artistId: String?,
    val year: String?,
    val thumbnailUrl: String?,
    /** The album's audio playlist id, when known. */
    val playlistId: String? = null,
)

/** A saved album as shown in a list. */
data class SavedAlbumSummary(
    val browseId: String,
    val title: String,
    val artists: String,
    val artistId: String?,
    val year: String?,
    val thumbnailUrl: String?,
    val songCount: Int,
    val savedAt: Long,
)

/** A saved album with its songs in album order, read from the library alone (no network). */
data class SavedAlbum(
    val details: AlbumDetails,
    val savedAt: Long,
    val songs: List<Song>,
)

/** An artist the user follows: a bookmark that opens the artist's page. */
data class FollowedArtist(
    val browseId: String,
    val name: String,
    val thumbnailUrl: String?,
    val followedAt: Long,
)

/** What [LibraryBackup.import] changed. Importing the same backup again gives [changed] == false. */
data class ImportResult(
    val songsAdded: Int,
    val songsUpdated: Int,
    val favoritesAdded: Int,
    /** Existing favorites whose `likedAt` moved earlier to match the backup. */
    val favoritesUpdated: Int,
    val playlistsAdded: Int,
    /** Playlists skipped because one with the same name and the same ordered songs exists. */
    val playlistsSkipped: Int,
    val historyAdded: Int,
    /** Saved albums the library did not have. An album already saved is left as it is. */
    val albumsAdded: Int = 0,
    /** Followed artists the library did not have. */
    val artistsAdded: Int = 0,
) {
    val changed: Boolean
        get() = songsAdded + songsUpdated + favoritesAdded + favoritesUpdated + playlistsAdded + historyAdded +
            albumsAdded + artistsAdded > 0
}

/** The backup text is not a Plak library backup this version can read. Nothing was changed. */
class InvalidBackupException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** No saved album has the given browse id (it may have been removed). */
class AlbumNotFoundException(val browseId: String) : NoSuchElementException("No saved album $browseId")

/** No playlist has the given id (it may have been deleted). */
class PlaylistNotFoundException(val playlistId: Long) : NoSuchElementException("No playlist with id $playlistId")

/** How often a song was played and when last, counted over the play history that is kept. */
data class PlayStats(val plays: Int, val lastPlayedAt: Long)
