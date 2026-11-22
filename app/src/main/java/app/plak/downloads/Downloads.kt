package app.plak.downloads

import app.plak.innertube.Song
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

/** Where a song stands on its way to being playable without a network. */
enum class DownloadStatus { QUEUED, DOWNLOADING, DOWNLOADED, FAILED }

/** [percent] is 0..100 and only meaningful while [status] is [DownloadStatus.DOWNLOADING]. */
data class DownloadState(val status: DownloadStatus, val percent: Int = 0)

/** A song that is kept for offline play, or on its way there. */
data class DownloadedSong(val song: Song, val state: DownloadState, val bytes: Long)

/** [cacheBytes] is the automatic cache of played songs; downloads do not count towards its limit. */
data class StorageUse(val downloadBytes: Long, val cacheBytes: Long, val cacheLimitBytes: Long)

/**
 * Songs kept on the phone for playing without a network.
 *
 * A song is kept as long as something wants it: the song itself was pinned, a pinned playlist or
 * a pinned saved album contains it, or it is liked while "download liked songs" is on (a setting in
 * [app.plak.settings.AppSettings]). The implementation works out that set, downloads what is
 * missing and deletes what nothing wants any more; callers only pin and unpin.
 *
 * Reads are flows, writes are main-safe suspend functions.
 */
interface Downloads {
    /** State of every kept song by video id. A song that is absent is not kept. */
    val states: StateFlow<Map<String, DownloadState>>

    /** True while downloads wait because the phone is short of free space; they go on by themselves. */
    val waitingForSpace: StateFlow<Boolean> get() = NOT_WAITING_FOR_SPACE

    /** Every kept song, most recently added first; includes those still downloading or failed. */
    fun songs(): Flow<List<DownloadedSong>>

    /** Fully downloaded songs, most recently added first. One-shot, for car browsing and offline playback. */
    suspend fun getDownloadedSongs(): List<Song>

    /** Songs pinned on their own (not through a playlist or a like). */
    fun pinnedSongIds(): Flow<Set<String>>

    suspend fun setSongPinned(song: Song, pinned: Boolean)

    /** Playlists whose songs are all kept, including songs added to them later. */
    fun pinnedPlaylistIds(): Flow<Set<Long>>

    suspend fun setPlaylistPinned(playlistId: Long, pinned: Boolean)

    /** Saved albums whose songs are all kept. Removing an album from the library removes its pin. */
    fun pinnedAlbumIds(): Flow<Set<String>>

    /** Songs of pinned saved albums, so a song's menu can say why it is kept. */
    fun pinnedAlbumSongIds(): Flow<Set<String>>

    suspend fun setAlbumPinned(albumId: String, pinned: Boolean)

    /** Tries the failed download of one song again. Does nothing if that song has not failed. */
    suspend fun retry(videoId: String)

    /** Tries every failed download again. */
    suspend fun retryFailed()

    /** Unpins every song, playlist and album and turns "download liked songs" off, deleting all downloads. */
    suspend fun removeAll()

    val storage: Flow<StorageUse>

    /** Deletes the automatic cache of played songs. Downloads stay. */
    suspend fun clearCache()
}

private val NOT_WAITING_FOR_SPACE: StateFlow<Boolean> = MutableStateFlow(false)

/** Placeholder until the download engine exists: nothing is kept, every write is ignored. */
object NoDownloads : Downloads {
    override val states: StateFlow<Map<String, DownloadState>> = MutableStateFlow(emptyMap())
    override fun songs(): Flow<List<DownloadedSong>> = flowOf(emptyList())
    override suspend fun getDownloadedSongs(): List<Song> = emptyList()
    override fun pinnedSongIds(): Flow<Set<String>> = flowOf(emptySet())
    override suspend fun setSongPinned(song: Song, pinned: Boolean) = Unit
    override fun pinnedPlaylistIds(): Flow<Set<Long>> = flowOf(emptySet())
    override suspend fun setPlaylistPinned(playlistId: Long, pinned: Boolean) = Unit
    override fun pinnedAlbumIds(): Flow<Set<String>> = flowOf(emptySet())
    override fun pinnedAlbumSongIds(): Flow<Set<String>> = flowOf(emptySet())
    override suspend fun setAlbumPinned(albumId: String, pinned: Boolean) = Unit
    override suspend fun retry(videoId: String) = Unit
    override suspend fun retryFailed() = Unit
    override suspend fun removeAll() = Unit
    override val storage: Flow<StorageUse> = flowOf(StorageUse(0, 0, 0))
    override suspend fun clearCache() = Unit
}
