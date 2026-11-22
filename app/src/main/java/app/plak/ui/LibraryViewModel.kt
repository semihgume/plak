package app.plak.ui

import android.content.ContentResolver
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.diagnostics.AppLog
import app.plak.innertube.Song
import app.plak.library.ImportResult
import app.plak.library.InvalidBackupException
import app.plak.library.LibraryBackup
import app.plak.library.LibraryRepository
import app.plak.library.PlaylistSummary
import app.plak.library.RemovedPlaylistEntry
import app.plak.sorting.ListSortPrefs
import app.plak.sorting.PlaylistSort
import app.plak.sorting.PlaylistSortKey
import app.plak.sorting.sortedPlaylists
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Something a library action wants the user to know, shown once in the app-wide snackbar. */
sealed interface LibraryEvent {
    data class Liked(val title: String) : LibraryEvent
    data class Unliked(val title: String) : LibraryEvent
    data class AddedToPlaylist(val playlistName: String, val count: Int) : LibraryEvent
    data class PlaylistCreated(val name: String) : LibraryEvent
    data class PlaylistDeleted(val name: String) : LibraryEvent
    /** A song left a playlist; the snackbar offers [removed] for undo through [LibraryViewModel.undoRemoval]. */
    data class RemovedFromPlaylist(val removed: RemovedPlaylistEntry) : LibraryEvent
    data object HistoryCleared : LibraryEvent
    data object BackupSaved : LibraryEvent
    /** A library write failed; [detail] is the technical reason. */
    data class Failed(val detail: String) : LibraryEvent
}

sealed interface BackupUiState {
    data object Idle : BackupUiState
    data object Exporting : BackupUiState
    data object Importing : BackupUiState
    data class Imported(val result: ImportResult) : BackupUiState
    /** [invalidFile] is true when the file was read but is not a backup this version understands. */
    data class Failed(val export: Boolean, val invalidFile: Boolean, val detail: String) : BackupUiState
}

/**
 * The library as the whole UI sees it: the lists on the library screens, the like state shown
 * on every song row, and every library write. Scoped to the activity, so a write started on a
 * screen that is then closed (delete a playlist, go back) still completes, and so the "add to
 * playlist" picker and a running backup survive rotation.
 */
class LibraryViewModel(
    private val library: LibraryRepository,
    private val backup: LibraryBackup,
    private val resolver: ContentResolver,
    private val sorts: ListSortPrefs,
) : ViewModel() {
    private val whileShown = SharingStarted.WhileSubscribed(5_000)

    /** Null until the first read finishes, so screens can tell "loading" from "empty". */
    val favorites: StateFlow<List<Song>?> = library.favorites().stateIn(viewModelScope, whileShown, null)
    val favoriteIds: StateFlow<Set<String>> = library.favoriteIds().stateIn(viewModelScope, whileShown, emptySet())
    val playlists: StateFlow<List<PlaylistSummary>?> = library.playlists().stateIn(viewModelScope, whileShown, null)

    /** The order of the playlists on the Library screen, remembered on this phone. */
    val playlistSort: StateFlow<PlaylistSort> = sorts.playlistSort

    /** [playlists] in [playlistSort] order, for the Library screen. */
    val sortedPlaylists: StateFlow<List<PlaylistSummary>?> =
        combine(library.playlists(), sorts.playlistSort) { playlists, sort -> playlists.sortedPlaylists(sort) }
            .stateIn(viewModelScope, whileShown, null)

    val recentlyPlayed: StateFlow<List<Song>?> =
        library.recentlyPlayed(RECENTLY_PLAYED_LIMIT).stateIn(viewModelScope, whileShown, null)

    private val _events = Channel<LibraryEvent>(Channel.BUFFERED)
    val events: Flow<LibraryEvent> = _events.receiveAsFlow()

    private val _picker = MutableStateFlow<List<Song>?>(null)

    /** Songs waiting for the user to choose a playlist, or null when the picker is closed. */
    val playlistPicker: StateFlow<List<Song>?> = _picker.asStateFlow()

    private val _backup = MutableStateFlow<BackupUiState>(BackupUiState.Idle)
    val backupState: StateFlow<BackupUiState> = _backup.asStateFlow()

    fun setLiked(song: Song, liked: Boolean) = write {
        library.setFavorite(song, liked)
        _events.send(if (liked) LibraryEvent.Liked(song.title) else LibraryEvent.Unliked(song.title))
    }

    // --- playlists ---

    fun openPlaylistPicker(songs: List<Song>) {
        if (songs.isNotEmpty()) _picker.value = songs
    }

    fun dismissPlaylistPicker() {
        _picker.value = null
    }

    /** Adds the picker's songs to [playlist] and closes the picker. */
    fun addPickedTo(playlist: PlaylistSummary) {
        val songs = _picker.value ?: return
        _picker.value = null
        write {
            library.addToPlaylist(playlist.id, songs)
            _events.send(LibraryEvent.AddedToPlaylist(playlist.name, songs.size))
        }
    }

    /** Creates a playlist named [name] holding the picker's songs, and closes the picker. */
    fun addPickedToNewPlaylist(name: String) {
        val songs = _picker.value ?: return
        _picker.value = null
        write {
            val id = library.createPlaylist(name)
            library.addToPlaylist(id, songs)
            _events.send(LibraryEvent.AddedToPlaylist(name.trim(), songs.size))
        }
    }

    fun createPlaylist(name: String) = write {
        library.createPlaylist(name)
        _events.send(LibraryEvent.PlaylistCreated(name.trim()))
    }

    fun renamePlaylist(id: Long, name: String) = write { library.renamePlaylist(id, name) }

    fun deletePlaylist(id: Long, name: String) = write {
        if (library.deletePlaylist(id)) {
            sorts.forgetPlaylist(id)
            _events.send(LibraryEvent.PlaylistDeleted(name))
        }
    }

    /** Picks how the Library screen orders the playlists; the current key again flips the direction. */
    fun selectPlaylistSort(key: PlaylistSortKey) = sorts.setPlaylistSort(sorts.playlistSort.value.select(key))

    fun removeFromPlaylist(entryId: Long) = write {
        library.takeFromPlaylist(entryId)?.let { _events.send(LibraryEvent.RemovedFromPlaylist(it)) }
    }

    /** Puts a song removed from a playlist back where it was; does nothing if the playlist is gone. */
    fun undoRemoval(removed: RemovedPlaylistEntry) = write { library.restoreToPlaylist(removed) }

    fun moveInPlaylist(playlistId: Long, from: Int, to: Int) = write { library.moveInPlaylist(playlistId, from, to) }

    fun clearHistory() = write {
        library.clearHistory()
        _events.send(LibraryEvent.HistoryCleared)
    }

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Library write failed: ${e.javaClass.simpleName}", e)
                _events.send(LibraryEvent.Failed(e.message ?: e.javaClass.simpleName))
            }
        }
    }

    // --- backup ---

    fun exportTo(uri: Uri) {
        if (_backup.value.isBusy) return
        _backup.value = BackupUiState.Exporting
        viewModelScope.launch {
            _backup.value = try {
                val json = backup.export()
                withContext(Dispatchers.IO) {
                    val out = resolver.openOutputStream(uri, "wt") ?: throw IOException("The file could not be opened")
                    out.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                }
                AppLog.i(TAG, "Library exported (${json.length} chars)")
                _events.send(LibraryEvent.BackupSaved)
                BackupUiState.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Library export failed: ${e.javaClass.simpleName}", e)
                BackupUiState.Failed(export = true, invalidFile = false, detail = e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun importFrom(uri: Uri) {
        if (_backup.value.isBusy) return
        _backup.value = BackupUiState.Importing
        viewModelScope.launch {
            _backup.value = try {
                val text = withContext(Dispatchers.IO) {
                    val input = resolver.openInputStream(uri) ?: throw IOException("The file could not be opened")
                    input.use { it.readCapped(MAX_BACKUP_BYTES) }.toString(Charsets.UTF_8)
                }
                val result = backup.import(text)
                AppLog.i(TAG, "Library imported: $result")
                BackupUiState.Imported(result)
            } catch (e: CancellationException) {
                throw e
            } catch (e: InvalidBackupException) {
                AppLog.w(TAG, "Library import rejected: ${e.message}")
                BackupUiState.Failed(export = false, invalidFile = true, detail = e.message ?: "")
            } catch (e: Exception) {
                AppLog.e(TAG, "Library import failed: ${e.javaClass.simpleName}", e)
                BackupUiState.Failed(export = false, invalidFile = false, detail = e.message ?: e.javaClass.simpleName)
            }
        }
    }

    /** Closes the result of the last import or failed export. */
    fun dismissBackupResult() {
        if (!_backup.value.isBusy) _backup.value = BackupUiState.Idle
    }

    private val BackupUiState.isBusy: Boolean
        get() = this == BackupUiState.Exporting || this == BackupUiState.Importing

    companion object {
        private const val TAG = "Library"

        /** What "Recently played" shows. */
        const val RECENTLY_PLAYED_LIMIT = 100

        /** A backup of the largest library the app keeps is a few MB; anything far larger is the wrong file. */
        private const val MAX_BACKUP_BYTES = 64 * 1024 * 1024

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                LibraryViewModel(
                    app.container.library,
                    app.container.libraryBackup,
                    app.contentResolver,
                    app.container.listSorts,
                )
            }
        }
    }
}

/** Reads the whole stream, failing instead of exhausting memory when it is longer than [limit] bytes. */
internal fun InputStream.readCapped(limit: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val n = read(buffer)
        if (n < 0) break
        if (out.size() + n > limit) throw IOException("The file is too large to be a Plak backup")
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}
