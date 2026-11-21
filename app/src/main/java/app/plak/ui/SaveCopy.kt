package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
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
 * "Save to library" on an album or a service playlist: a copy of its songs as one of the user's
 * own playlists. The copy has no link to its source and does not follow later changes.
 */

/** The songs of a service playlist, all pages loaded; [truncated] when it was cut at the limit. */
data class CollectedSongs(val songs: List<Song>, val truncated: Boolean)

/**
 * Loads the pages after [continuation] and appends them to [songs], stopping at [limit] songs.
 * Throws whatever [CatalogApi.playlistContinuation] throws, so a partial list is never returned.
 */
suspend fun collectPlaylistSongs(
    catalog: CatalogApi,
    songs: List<Song>,
    continuation: String?,
    limit: Int = SAVE_COPY_LIMIT,
): CollectedSongs {
    val all = songs.toMutableList()
    var next = continuation
    while (next != null && all.size < limit) {
        val page = catalog.playlistContinuation(next)
        all += page.songs
        next = page.continuation
        // A page that adds nothing but points on would otherwise loop forever.
        if (page.songs.isEmpty() && page.unavailableCount == 0) break
    }
    val truncated = all.size > limit || (next != null && all.size >= limit)
    return CollectedSongs(all.take(limit), truncated)
}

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
 */
class SaveCopyViewModel(
    private val catalog: CatalogApi,
    private val writer: PlaylistWriter,
    scope: CoroutineScope = mainViewModelScope(),
) : ViewModel(scope) {
    private val _saving = MutableStateFlow<Set<String>>(emptySet())

    /** Keys of the sources being saved right now. */
    val saving: StateFlow<Set<String>> = _saving.asStateFlow()

    private val _events = Channel<SaveCopyEvent>(Channel.BUFFERED)
    val events: Flow<SaveCopyEvent> = _events.receiveAsFlow()

    /**
     * Saves [songs] and, when [continuation] is set, the pages after it (up to [SAVE_COPY_LIMIT]
     * songs in all) as a new playlist named [name].
     */
    fun save(key: String, name: String, songs: List<Song>, continuation: String? = null) {
        if (songs.isEmpty() && continuation == null) return
        if (key in _saving.value) return
        _saving.update { it + key }
        viewModelScope.launch {
            try {
                val collected = try {
                    collectPlaylistSongs(catalog, songs, continuation)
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
                SaveCopyViewModel(app.container.innerTube, app.container.library.playlistWriter())
            }
        }
    }
}

/** The most songs "Save to library" copies from one service playlist. */
const val SAVE_COPY_LIMIT = 2_000
