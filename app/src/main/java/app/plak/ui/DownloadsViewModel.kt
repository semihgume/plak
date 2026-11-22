package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.diagnostics.AppLog
import app.plak.downloads.DownloadState
import app.plak.downloads.DownloadedSong
import app.plak.downloads.Downloads
import app.plak.downloads.StorageUse
import app.plak.innertube.Song
import app.plak.settings.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Something a download action wants the user to know, shown once in the app-wide snackbar. */
sealed interface DownloadEvent {
    data class SongAdded(val title: String) : DownloadEvent
    data class SongRemoved(val title: String) : DownloadEvent
    /** The song is kept by something other than its own pin; says what to turn off instead. */
    data class KeptWithLiked(val title: String) : DownloadEvent
    data class KeptWithPlaylist(val title: String) : DownloadEvent
    data class KeptWithAlbum(val title: String) : DownloadEvent
    data object Retrying : DownloadEvent
    data object AllRemoved : DownloadEvent
    data object CacheCleared : DownloadEvent
    /** A download write failed; [detail] is the technical reason. */
    data class Failed(val detail: String) : DownloadEvent
}

/**
 * Downloads as the whole UI sees them: per-song states for every song row, the kept songs for the
 * Downloads screen, storage figures for settings, and every download write. Scoped to the activity
 * like [LibraryViewModel], so a write started on a screen that is then closed still completes.
 */
class DownloadsViewModel(
    private val downloads: Downloads,
    private val settings: AppSettings,
) : ViewModel() {
    private val whileShown = SharingStarted.WhileSubscribed(5_000)

    /** Changes on every progress tick: read it per song (see [DownloadUi]), never as a whole in a screen. */
    val states: StateFlow<Map<String, DownloadState>> = downloads.states

    val pinnedSongIds: StateFlow<Set<String>> = downloads.pinnedSongIds().stateIn(viewModelScope, whileShown, emptySet())
    val pinnedPlaylistIds: StateFlow<Set<Long>> =
        downloads.pinnedPlaylistIds().stateIn(viewModelScope, whileShown, emptySet())
    val pinnedAlbumIds: StateFlow<Set<String>> =
        downloads.pinnedAlbumIds().stateIn(viewModelScope, whileShown, emptySet())

    /** Songs of downloaded saved albums, for the song menu's "downloaded with an album". */
    val pinnedAlbumSongIds: StateFlow<Set<String>> =
        downloads.pinnedAlbumSongIds().stateIn(viewModelScope, whileShown, emptySet())

    /**
     * Every kept song; null until the first read. Re-emits only when the layout changes (songs,
     * their status, finished sizes), not on progress ticks: see [downloadListLayoutKey].
     */
    val songs: StateFlow<List<DownloadedSong>?> = downloads.songs()
        .distinctUntilChanged { old, new -> downloadListLayoutKey(old) == downloadListLayoutKey(new) }
        .stateIn(viewModelScope, whileShown, null)

    val storage: StateFlow<StorageUse?> = downloads.storage.stateIn(viewModelScope, whileShown, null)

    /** Downloads wait because the phone is short of free space. */
    val waitingForSpace: StateFlow<Boolean> = downloads.waitingForSpace

    private val _events = Channel<DownloadEvent>(Channel.BUFFERED)
    val events: Flow<DownloadEvent> = _events.receiveAsFlow()

    /** The song's own pin, from a menu that already chose "Download" or "Remove download". */
    fun setSongPinned(song: Song, pinned: Boolean) = write {
        downloads.setSongPinned(song, pinned)
        _events.send(if (pinned) DownloadEvent.SongAdded(song.title) else DownloadEvent.SongRemoved(song.title))
    }

    /**
     * The player's download button: pins or unpins the song, or, when something else keeps it,
     * says what that is instead of doing nothing.
     */
    fun toggleSong(song: Song, liked: Boolean) {
        val action = songDownloadAction(
            pinned = song.videoId in pinnedSongIds.value,
            kept = song.videoId in states.value,
            liked = liked,
            downloadLiked = settings.downloadLiked.value,
            inPinnedAlbum = song.videoId in pinnedAlbumSongIds.value,
        )
        when (action) {
            SongDownloadAction.DOWNLOAD -> setSongPinned(song, true)
            SongDownloadAction.REMOVE -> setSongPinned(song, false)
            SongDownloadAction.KEPT_WITH_LIKED -> _events.trySend(DownloadEvent.KeptWithLiked(song.title))
            SongDownloadAction.KEPT_WITH_ALBUM -> _events.trySend(DownloadEvent.KeptWithAlbum(song.title))
            SongDownloadAction.KEPT_WITH_PLAYLIST -> _events.trySend(DownloadEvent.KeptWithPlaylist(song.title))
        }
    }

    fun setPlaylistPinned(playlistId: Long, pinned: Boolean) = write { downloads.setPlaylistPinned(playlistId, pinned) }

    fun setAlbumPinned(albumId: String, pinned: Boolean) = write { downloads.setAlbumPinned(albumId, pinned) }

    fun setDownloadLiked(enabled: Boolean) = settings.setDownloadLiked(enabled)

    fun retry(videoId: String) = write {
        downloads.retry(videoId)
        _events.send(DownloadEvent.Retrying)
    }

    fun retryFailed() = write {
        downloads.retryFailed()
        _events.send(DownloadEvent.Retrying)
    }

    fun removeAll() = write {
        downloads.removeAll()
        _events.send(DownloadEvent.AllRemoved)
    }

    fun clearCache() = write {
        downloads.clearCache()
        _events.send(DownloadEvent.CacheCleared)
    }

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Download write failed: ${e.javaClass.simpleName}", e)
                _events.send(DownloadEvent.Failed(e.message ?: e.javaClass.simpleName))
            }
        }
    }

    companion object {
        private const val TAG = "Downloads"

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                DownloadsViewModel(app.container.downloads, app.container.settings)
            }
        }
    }
}
