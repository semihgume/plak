package app.plak.auto

import app.plak.downloads.Downloads
import app.plak.innertube.Song
import app.plak.library.LibraryRepository
import app.plak.library.PlaylistSummary
import app.plak.library.PlaylistWithSongs

/** The parts of the library the car reads; an interface so the logic can be tested with fakes. */
interface CarLibrary {
    suspend fun recentlyPlayed(): List<Song>
    suspend fun liked(): List<Song>
    suspend fun playlists(): List<PlaylistSummary>
    suspend fun playlist(id: Long): PlaylistWithSongs?

    /** Fully downloaded songs, most recently added first. */
    suspend fun downloaded(): List<Song>

    /** The songs of [folder] in order; empty when the folder is empty or no longer exists. */
    suspend fun songsOf(folder: BrowseId.SongFolder): List<Song> = when (folder) {
        BrowseId.Recent -> recentlyPlayed()
        BrowseId.Liked -> liked()
        BrowseId.Downloads -> downloaded()
        is BrowseId.Playlist -> playlist(folder.playlistId)?.songs.orEmpty()
    }

    companion object {
        /** "Recently played" shows this many of the most recent songs. */
        const val RECENT_LIMIT = 50

        fun of(repository: LibraryRepository, downloads: Downloads): CarLibrary = object : CarLibrary {
            override suspend fun recentlyPlayed() = repository.getRecentlyPlayed(RECENT_LIMIT)
            override suspend fun liked() = repository.getFavorites()
            override suspend fun playlists() = repository.getPlaylists()
            override suspend fun playlist(id: Long) = repository.getPlaylist(id)
            override suspend fun downloaded() = downloads.getDownloadedSongs()
        }
    }
}
