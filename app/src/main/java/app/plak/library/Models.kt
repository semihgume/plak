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
) {
    val changed: Boolean
        get() = songsAdded + songsUpdated + favoritesAdded + favoritesUpdated + playlistsAdded + historyAdded > 0
}

/** The backup text is not a Plak library backup this version can read. Nothing was changed. */
class InvalidBackupException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** No playlist has the given id (it may have been deleted). */
class PlaylistNotFoundException(val playlistId: Long) : NoSuchElementException("No playlist with id $playlistId")

/** How often a song was played and when last, counted over the play history that is kept. */
data class PlayStats(val plays: Int, val lastPlayedAt: Long)
