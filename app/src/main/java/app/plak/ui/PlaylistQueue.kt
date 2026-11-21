package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.catalog.PLAYLIST_SONG_LIMIT
import app.plak.catalog.QueueMark
import app.plak.catalog.QueuePlayer
import app.plak.catalog.StartedQueue
import app.plak.catalog.collectPlaylistSongs
import app.plak.diagnostics.AppLog
import app.plak.innertube.CatalogApi
import app.plak.innertube.Song
import java.util.UUID
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch

/** Something about queueing a whole playlist the user should know, shown once in the snackbar. */
sealed interface PlaylistQueueEvent {
    /** The rest of [name] could not be loaded; the queue keeps the songs it started with. */
    data class RestFailed(val name: String) : PlaylistQueueEvent

    /** Not every song of [name] could be loaded; the loaded ones were shuffled. */
    data class ShuffleIncomplete(val name: String) : PlaylistQueueEvent
}

/**
 * Plays a service playlist from its page as a whole, up to [PLAYLIST_SONG_LIMIT] songs, although
 * the page loads it a page at a time. Scoped to the activity, so the rest keeps loading when the
 * page is closed. One request at a time: a newer one ([play], [shuffle], or [cancel] for any other
 * start from the phone) replaces one that is still loading.
 */
class PlaylistQueueViewModel(
    private val catalog: CatalogApi,
    scope: CoroutineScope = mainViewModelScope(),
    private val random: Random = Random.Default,
    private val newTag: () -> String = { UUID.randomUUID().toString() },
) : ViewModel(scope) {
    private var player: QueuePlayer? = null
    private var pending: Job? = null

    private val _events = Channel<PlaylistQueueEvent>(Channel.BUFFERED)
    val events: Flow<PlaylistQueueEvent> = _events.receiveAsFlow()

    /** The player to use from now on; the activity's connection is new after each rotation. */
    fun attach(player: QueuePlayer) {
        this.player = player
    }

    /** Stops a request that is still loading; its songs are not queued. */
    fun cancel() {
        pending?.cancel()
        pending = null
    }

    /**
     * Plays [songs] (what the page has loaded of the playlist [name]) from [index] at once. When
     * [continuation] is set, the rest is loaded in the background and added right after them, if
     * the queue is still the one started here (see [StartedQueue]).
     */
    fun play(name: String, songs: List<Song>, index: Int, continuation: String?) {
        cancel()
        val player = player ?: return
        if (songs.isEmpty()) return
        val start = StartedQueue(newTag(), songs.map { it.videoId })
        pending = viewModelScope.launch {
            player.withQueue { it.start(songs, index, start.tag) } ?: return@launch
            if (continuation == null) return@launch
            val rest = try {
                collectPlaylistSongs(catalog, songs, continuation).songs.drop(songs.size)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(CATALOG_TAG, "Queueing a whole playlist: loading the rest failed: ${e.javaClass.simpleName}")
                if (player.withQueue { start.isCurrent(it.entries) } == true) {
                    _events.send(PlaylistQueueEvent.RestFailed(name))
                }
                return@launch
            }
            if (rest.isEmpty()) return@launch
            val added = player.withQueue { queue ->
                val at = start.insertionIndex(queue) ?: return@withQueue false
                queue.insert(at, rest, start.tag)
                true
            }
            AppLog.i(
                CATALOG_TAG,
                when (added) {
                    true -> "Queued the rest of a playlist: ${rest.size} more songs"
                    false -> "Dropped the rest of a playlist: the queue changed meanwhile"
                    null -> "Dropped the rest of a playlist: the player could not be reached"
                },
            )
        }
    }

    /**
     * "Shuffle" on the page of the playlist [name]: loads the songs after [continuation], then
     * plays them all with [songs], shuffled. Runs in the caller's coroutine, so the page cancels it
     * when it is closed; a newer request cancels it too. Playback starts only if no other music
     * was started meanwhile (see [QueueMark]). When loading fails, the loaded songs are shuffled
     * and the user is told.
     */
    suspend fun shuffle(name: String, songs: List<Song>, continuation: String?) {
        cancel()
        val job = currentCoroutineContext().job
        pending = job
        try {
            val player = player ?: return
            val mark = if (continuation == null) null else player.withQueue { QueueMark(it.entries) } ?: return
            var incomplete = false
            val all = if (continuation == null) {
                songs
            } else {
                try {
                    collectPlaylistSongs(catalog, songs, continuation).songs
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.w(CATALOG_TAG, "Shuffling a whole playlist: loading failed: ${e.javaClass.simpleName}")
                    incomplete = true
                    songs.take(PLAYLIST_SONG_LIMIT)
                }
            }
            if (all.isEmpty()) return
            val shuffled = all.shuffled(random)
            val tag = newTag()
            val started = player.withQueue { queue ->
                if (mark != null && !mark.holds(queue.entries)) return@withQueue false
                queue.start(shuffled, 0, tag)
                true
            } == true
            if (!started) {
                AppLog.i(CATALOG_TAG, "Shuffle dropped: other music was started while it loaded")
                return
            }
            if (incomplete) _events.send(PlaylistQueueEvent.ShuffleIncomplete(name))
        } finally {
            if (pending === job) pending = null
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                PlaylistQueueViewModel(app.container.innerTube)
            }
        }
    }
}
