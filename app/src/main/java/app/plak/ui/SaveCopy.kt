package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.catalog.PLAYLIST_SONG_LIMIT
import app.plak.catalog.SavedCopies
import app.plak.catalog.collectPlaylistSongs
import app.plak.diagnostics.AppLog
import app.plak.innertube.CatalogApi
import app.plak.innertube.Song
import app.plak.library.LibraryRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/*
 * "Save to library" on a service playlist: a copy of its songs as one of the user's own
 * playlists. The copy has no link to its source and does not follow later changes. (Albums used
 * to be saved this way too; they are now saved as albums, see CollectionsViewModel. Copies made
 * earlier stay ordinary playlists.)
 */

/** Creates one of the user's playlists holding [songs] and returns its id; nothing is left behind on failure. */
fun interface PlaylistWriter {
    suspend fun createWithSongs(name: String, songs: List<Song>): Long
}

/** [PlaylistWriter] over the library; the playlist is deleted again when adding the songs fails. */
fun LibraryRepository.playlistWriter(): PlaylistWriter = PlaylistWriter { name, songs ->
    val id = createPlaylist(name)
    try {
        addToPlaylist(id, songs)
    } catch (e: Exception) {
        withContext(NonCancellable) { runCatching { deletePlaylist(id) } }
        throw e
    }
    id
}

/** The current name of one of the user's playlists, or null once it does not exist. */
fun interface PlaylistNames {
    suspend fun nameOf(playlistId: Long): String?
}

fun LibraryRepository.playlistNames(): PlaylistNames = PlaylistNames { id -> getPlaylist(id)?.name }

/** The source being saved was saved before as the playlist [playlistId], now named [playlistName]. */
data class SaveCopyQuestion(val playlistId: Long, val playlistName: String)

sealed interface SaveCopyEvent {
    /** Saved as the playlist [playlistId] named [name]; [truncated] when only the first [count] songs fit. */
    data class Saved(val name: String, val playlistId: Long, val count: Int, val truncated: Boolean) : SaveCopyEvent

    /** Not every page of the playlist could be loaded; nothing was created. */
    data class LoadFailed(val name: String) : SaveCopyEvent

    /** Every song of the source is unavailable; nothing was created. */
    data class NoSongs(val name: String) : SaveCopyEvent

    /** The library write failed; [detail] is the technical reason. */
    data class WriteFailed(val name: String, val detail: String) : SaveCopyEvent
}

/**
 * Runs "Save to library". Scoped to the activity so that a save keeps going when its page is
 * closed. Sources are told apart by a key the caller chooses ([albumKey], [playlistKey]); a
 * source that is already being saved is not saved twice at once.
 *
 * Each successful save is remembered in [copies]. Saving a source again while the playlist it was
 * last saved as still exists asks first ([question]); when that playlist is gone, the entry is
 * forgotten and the source is saved without asking.
 */
class SaveCopyViewModel(
    private val catalog: CatalogApi,
    private val writer: PlaylistWriter,
    private val copies: SavedCopies,
    private val names: PlaylistNames,
    scope: CoroutineScope = mainViewModelScope(),
) : ViewModel(scope) {
    private val _saving = MutableStateFlow<Set<String>>(emptySet())

    /** Keys of the sources being saved right now. */
    val saving: StateFlow<Set<String>> = _saving.asStateFlow()

    private val _events = Channel<SaveCopyEvent>(Channel.BUFFERED)
    val events: Flow<SaveCopyEvent> = _events.receiveAsFlow()

    private val _question = MutableStateFlow<SaveCopyQuestion?>(null)

    /** The source was saved before: the UI asks whether to open that copy or save another. */
    val question: StateFlow<SaveCopyQuestion?> = _question.asStateFlow()

    private class Request(val key: String, val name: String, val songs: List<Song>, val continuation: String?)

    /** The save waiting for an answer to [question]. */
    private var asked: Request? = null

    /** Keys whose earlier copy is being looked up. */
    private val checking = mutableSetOf<String>()

    /**
     * Saves [songs] and, when [continuation] is set, the pages after it (up to [PLAYLIST_SONG_LIMIT]
     * songs in all) as a new playlist named [name], unless [key] was saved before (see the class).
     */
    fun save(key: String, name: String, songs: List<Song>, continuation: String? = null) {
        if (songs.isEmpty() && continuation == null) return
        if (key in _saving.value || key in checking || _question.value != null) return
        val request = Request(key, name, songs, continuation)
        val copyId = copies.playlistFor(key) ?: return start(request)
        checking += key
        viewModelScope.launch {
            try {
                val copyName = try {
                    names.nameOf(copyId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Not knowing is no reason to block the save.
                    AppLog.w(CATALOG_TAG, "Save to library: earlier copy not looked up: ${e.javaClass.simpleName}")
                    start(request)
                    return@launch
                }
                if (copyName == null) {
                    copies.forget(key)
                    start(request)
                } else {
                    asked = request
                    _question.value = SaveCopyQuestion(copyId, copyName)
                }
            } finally {
                checking -= key
            }
        }
    }

    /** The answer to [question]: save another copy anyway. */
    fun saveAnother() {
        val request = asked ?: return
        dismissQuestion()
        start(request)
    }

    /** Closes [question] without saving (cancel, or after opening the earlier copy). */
    fun dismissQuestion() {
        asked = null
        _question.value = null
    }

    private fun start(request: Request) {
        val key = request.key
        val name = request.name
        if (key in _saving.value) return
        _saving.update { it + key }
        viewModelScope.launch {
            try {
                val collected = try {
                    collectPlaylistSongs(catalog, request.songs, request.continuation)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.w(CATALOG_TAG, "Save to library: loading failed: ${e.javaClass.simpleName}")
                    _events.send(SaveCopyEvent.LoadFailed(name))
                    return@launch
                }
                if (collected.songs.isEmpty()) {
                    _events.send(SaveCopyEvent.NoSongs(name))
                    return@launch
                }
                try {
                    val id = writer.createWithSongs(name, collected.songs)
                    copies.record(key, id)
                    AppLog.i(CATALOG_TAG, "Saved a copy with ${collected.songs.size} songs")
                    _events.send(SaveCopyEvent.Saved(name.trim(), id, collected.songs.size, collected.truncated))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.e(CATALOG_TAG, "Save to library: write failed: ${e.javaClass.simpleName}", e)
                    _events.send(SaveCopyEvent.WriteFailed(name, e.message ?: e.javaClass.simpleName))
                }
            } finally {
                _saving.update { it - key }
            }
        }
    }

    companion object {
        fun albumKey(browseId: String) = "album:$browseId"
        fun playlistKey(playlistId: String) = "playlist:$playlistId"

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                val library = app.container.library
                SaveCopyViewModel(
                    app.container.innerTube,
                    library.playlistWriter(),
                    app.container.savedCopies,
                    library.playlistNames(),
                )
            }
        }
    }
}
