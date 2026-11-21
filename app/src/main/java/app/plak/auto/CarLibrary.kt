package app.plak.auto

import app.plak.downloads.DownloadStatus
import app.plak.downloads.Downloads
import app.plak.innertube.Song
import app.plak.library.LibraryRepository
import app.plak.library.PlayStats
import app.plak.library.PlaylistSummary
import app.plak.library.PlaylistWithSongs
import app.plak.sorting.ListSortPrefs
import app.plak.sorting.PlaylistSort
import app.plak.sorting.SongListId
import app.plak.sorting.SongSort
import app.plak.sorting.SongSortKey
import app.plak.sorting.newestFirst
import app.plak.sorting.sortedPlaylists
import app.plak.sorting.sortedSongs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** The parts of the library the car reads; an interface so the logic can be tested with fakes. */
interface CarLibrary {
    suspend fun recentlyPlayed(): List<Song>
    suspend fun liked(): List<Song>
    suspend fun playlists(): List<PlaylistSummary>
    suspend fun playlist(id: Long): PlaylistWithSongs?

    /** Fully downloaded songs, most recently added first. */
    suspend fun downloaded(): List<Song>

    /** The order chosen on the phone for [list]. */
    fun songSort(list: SongListId): SongSort

    /** The order chosen on the phone for the list of playlists. */
    fun playlistSort(): PlaylistSort

    /** Play count and last play by video id; read only for an order that needs them. */
    suspend fun playStats(): Map<String, PlayStats>

    /** Size on disk of the fully downloaded songs by video id; read only for the size order. */
    suspend fun downloadedBytes(): Map<String, Long>

    /**
     * The songs of [folder] in the order chosen on the phone (the same rules and inputs as the
     * phone's lists); empty when the folder is empty or no longer exists.
     */
    suspend fun songsOf(folder: BrowseId.SongFolder): List<Song> = when (folder) {
        BrowseId.Recent -> recentlyPlayed().let { it.inOrder(songSort(SongListId.Recent), { s -> s }, newestFirst(it.size)) }
        BrowseId.Liked -> liked().let { it.inOrder(songSort(SongListId.Liked), { s -> s }, newestFirst(it.size)) }
        BrowseId.Downloads -> downloaded().let { it.inOrder(songSort(SongListId.Downloads), { s -> s }, newestFirst(it.size)) }
        is BrowseId.Playlist -> playlist(folder.playlistId)?.entries.orEmpty()
            .inOrder(songSort(SongListId.Playlist(folder.playlistId)), { it.song }, { _, entry -> entry.addedAt })
            .map { it.song }
    }

    /** The user's playlists in the order chosen on the phone. */
    suspend fun playlistsInOrder(): List<PlaylistSummary> = playlists().sortedPlaylists(playlistSort())

    /**
     * The receiver (in the list's own order) sorted by [sort]. Play statistics and sizes are
     * read only when [sort] needs them; the sorting itself runs off the main thread.
     */
    private suspend fun <T> List<T>.inOrder(sort: SongSort, song: (T) -> Song, added: (index: Int, item: T) -> Long): List<T> {
        if (sort.key == SongSortKey.CUSTOM || size < 2) return this
        val stats = if (sort.key == SongSortKey.PLAY_COUNT || sort.key == SongSortKey.LAST_PLAYED) playStats() else emptyMap()
        val bytes = if (sort.key == SongSortKey.SIZE) downloadedBytes() else emptyMap()
        val list = this
        return withContext(Dispatchers.Default) {
            list.sortedSongs(sort, song, added, stats, bytes = { bytes[song(it).videoId] })
        }
    }

    companion object {
        /** "Recently played" shows this many of the most recent songs. */
        const val RECENT_LIMIT = 50

        fun of(repository: LibraryRepository, downloads: Downloads, sorts: ListSortPrefs): CarLibrary = object : CarLibrary {
            override suspend fun recentlyPlayed() = repository.getRecentlyPlayed(RECENT_LIMIT)
            override suspend fun liked() = repository.getFavorites()
            override suspend fun playlists() = repository.getPlaylists()
            override suspend fun playlist(id: Long) = repository.getPlaylist(id)
            override suspend fun downloaded() = downloads.getDownloadedSongs()
            override fun songSort(list: SongListId) = sorts.currentSongSort(list)
            override fun playlistSort() = sorts.playlistSort.value
            override suspend fun playStats() = repository.getPlayStats()

            // The sizes the phone's Downloads list shows, taken from the engine's current state.
            override suspend fun downloadedBytes() = downloads.songs().first()
                .filter { it.state.status == DownloadStatus.DOWNLOADED }
                .associate { it.song.videoId to it.bytes }
        }
    }
}
