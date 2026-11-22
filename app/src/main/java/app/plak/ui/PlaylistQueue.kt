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
import app.plak.catalog.RadioOutcome
import app.plak.catalog.StartedQueue
import app.plak.catalog.collectPlaylistSongs
import app.plak.catalog.radioFailureMatters
import app.plak.catalog.radioOutcome
import app.plak.catalog.radioSongsToAdd
import app.plak.catalog.seed
import app.plak.diagnostics.AppLog
import app.plak.innertube.CatalogApi
import app.plak.innertube.NetworkException
import app.plak.innertube.RadioPage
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

    /** The radio of [title] could not be loaded; the song plays on its own. */
    data class RadioFailed(val title: String) : PlaylistQueueEvent

    /** A song link could not be opened; [network] when the service could not be reached. */
    data class SongLinkFailed(val network: Boolean) : PlaylistQueueEvent
}

/**
 * Starts the phone's queues that need the service while they start: a service playlist from its
 * page as a whole, up to [PLAYLIST_SONG_LIMIT] songs, although the page loads it a page at a
 * time; a song followed by its radio ([startRadio]); a song known only by its link
 * ([playSongLink]). Scoped to the activity, so loading goes on when the page is closed. One
 * request at a time: a newer one ([play], [shuffle], [startRadio], [playSongLink], or [cancel]
 * for any other start from the phone) replaces one that is still loading.
 */
class PlaylistQueueViewModel(
    private val catalog: CatalogApi,
    scope: CoroutineScope = mainViewModelScope(),
    private val random: Random = Random.Default,
    private val newTag: () -> String = { UUID.randomUUID().toString() },
    /** The first page of a song's radio (`InnerTube.radio`). */
    private val radio: suspend (String) -> RadioPage,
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

    /**
     * "Start radio": replaces the queue with [song] and plays it at once, then puts its radio
     * after it when that arrives, whether or not autoplay is on. The radio is added only while
     * the queue is still just this song (see [RadioOutcome]); when it cannot be loaded, the song
     * plays on and the user is told. [positionMs] is where the song starts: from the player, the
     * song that is playing goes on from where it is.
     */
    fun startRadio(song: Song, positionMs: Long = 0L) {
        cancel()
        val player = player ?: return
        val start = StartedQueue(newTag(), listOf(song.videoId))
        pending = viewModelScope.launch {
            player.withQueue { it.start(listOf(song), 0, start.tag, positionMs) } ?: return@launch
            val page = try {
                radio(song.videoId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(RADIO_TAG, "Start radio: the radio request failed: ${e.javaClass.simpleName}")
                if (player.withQueue { radioFailureMatters(start, it) } == true) {
                    _events.send(PlaylistQueueEvent.RadioFailed(song.title))
                }
                return@launch
            }
            val outcome = player.withQueue { queue ->
                radioOutcome(start, page.songs, queue).also {
                    if (it is RadioOutcome.Added) queue.insert(start.videoIds.size, it.songs, start.tag)
                }
            }
            AppLog.i(
                RADIO_TAG,
                when (outcome) {
                    is RadioOutcome.Added -> "Start radio: added ${outcome.songs.size} songs after the seed"
                    RadioOutcome.QueueChanged -> "Start radio: dropped, the queue changed meanwhile"
                    RadioOutcome.AlreadyExtended -> "Start radio: autoplay had already continued the queue"
                    RadioOutcome.NothingNew -> "Start radio: the radio brought nothing new"
                    null -> "Start radio: dropped, the player could not be reached"
                },
            )
        }
    }

    /**
     * Plays the song [videoId] of a shared link, followed by its radio. The link carries only
     * the id; the song's own details come from its radio, whose first entry is the song itself,
     * so one request gives both. On failure the queue is left as it was and the user is told.
     */
    fun playSongLink(videoId: String) {
        cancel()
        val player = player ?: return
        pending = viewModelScope.launch {
            val page = try {
                radio(videoId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(RADIO_TAG, "Song link: the radio request failed: ${e.javaClass.simpleName}")
                // An unknown id brings a page without a queue, which reads as a ParseException.
                _events.send(PlaylistQueueEvent.SongLinkFailed(network = e is NetworkException))
                return@launch
            }
            val seed = page.seed(videoId)
            if (seed == null) {
                AppLog.w(RADIO_TAG, "Song link: the radio did not start with the linked song (${page.songs.size} songs)")
                _events.send(PlaylistQueueEvent.SongLinkFailed(network = false))
                return@launch
            }
            val songs = listOf(seed) + radioSongsToAdd(videoId, page.songs)
            player.withQueue { it.start(songs, 0, newTag()) }
            AppLog.i(RADIO_TAG, "Song link: playing it with ${songs.size - 1} radio songs after it")
        }
    }

    companion object {
        private const val RADIO_TAG = "radio"

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                val innerTube = app.container.innerTube
                PlaylistQueueViewModel(innerTube, radio = innerTube::radio)
            }
        }
    }
}
