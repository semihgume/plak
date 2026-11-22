package app.plak.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.plak.catalog.QueueAccess
import app.plak.catalog.QueueEntry
import app.plak.catalog.QueuePlayer
import app.plak.diagnostics.AppLog
import app.plak.innertube.Song
import com.google.common.util.concurrent.ListenableFuture
import kotlin.coroutines.resume
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

data class PlayerUiState(
    val hasMedia: Boolean = false,
    val title: String? = null,
    val artist: String? = null,
    val artworkUri: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    /** The play queue in playing order; the player's playlist. */
    val queue: List<Song> = emptyList(),
    /** Index of the current song in [queue], or -1 when the queue is empty. */
    val currentIndex: Int = -1,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val repeat: RepeatMode = RepeatMode.OFF,
    /** Playback speed; 1 is normal (see [PlaybackSpeed]). Positions and durations are song time. */
    val speed: Float = PlaybackSpeed.NORMAL,
    /** Latest playback error not yet shown to the user. */
    val error: PlayerError? = null,
) {
    val current: Song? get() = queue.getOrNull(currentIndex)
}

enum class RepeatMode { OFF, ALL, ONE }

data class PlayerError(val id: Long, val message: String)

/**
 * The UI's handle on [PlaybackService]: owns a [MediaController] between [connect] and
 * [disconnect] and mirrors the player into [state]. Must be used on the main thread.
 *
 * Songs it adds to the queue may carry a tag in their metadata extras (see [QueueEntry]), so a
 * whole-playlist start can later tell whether the queue is still its own.
 */
class PlayerConnection(context: Context, private val timer: SleepTimer) : QueuePlayer {
    private val context = context.applicationContext

    /** The sleep timer; the playback service carries it out (see [SleepTimerDriver]). */
    val sleepTimer: StateFlow<SleepTimerState> get() = timer.state
    private val scope = MainScope()
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pending: ((MediaController) -> Unit)? = null
    private var pollJob: Job? = null
    private var errorCounter = 0L
    private var errorJob: Job? = null
    private var lastShownMessage: String? = null
    private var lastShownAtMs = 0L

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) =
            refresh(player, queueChanged = events.contains(Player.EVENT_TIMELINE_CHANGED))

        override fun onPlayerError(error: PlaybackException) = reportErrorUnlessRecovered(describe(error))
    }

    fun connect() {
        if (future != null) return
        val f = MediaController.Builder(context, sessionToken()).buildAsync()
        future = f
        f.addListener({
            if (future !== f) return@addListener
            val c = try {
                f.get()
            } catch (e: Exception) {
                future = null
                pending = null
                reportError(e.cause?.message ?: e.message ?: e.javaClass.simpleName)
                return@addListener
            }
            controller = c
            c.addListener(listener)
            refresh(c, queueChanged = true)
            pending?.invoke(c)
            pending = null
        }, ContextCompat.getMainExecutor(context))
    }

    fun disconnect() {
        pollJob?.cancel()
        pollJob = null
        errorJob?.cancel()
        errorJob = null
        controller?.removeListener(listener)
        controller = null
        future?.let { MediaController.releaseFuture(it) }
        future = null
        pending = null
    }

    /**
     * Replaces the queue with [song] and plays it. The service continues with similar songs
     * by itself when the queue runs out (if autoplay is on).
     */
    fun play(song: Song) = playAll(listOf(song), 0)

    /** Replaces the queue with [songs] and plays from [startIndex]. */
    fun playAll(songs: List<Song>, startIndex: Int = 0) {
        if (songs.isEmpty()) return
        withController { c -> setQueue(c, songs, startIndex, tag = null) }
    }

    /**
     * Inserts [song] right after the current one; starts playing it if the queue is empty. The
     * song is tagged as added from the phone (see [QueueEntry]).
     */
    fun playNext(song: Song) = withController { c ->
        if (c.mediaItemCount == 0) playAll(listOf(song))
        else c.addMediaItem(c.currentMediaItemIndex + 1, song.toTaggedItem(ADDED_TAG))
    }

    /** Appends [song] to the queue; starts playing it if the queue is empty. Tagged as [playNext] does. */
    fun addToQueue(song: Song) = withController { c ->
        if (c.mediaItemCount == 0) playAll(listOf(song)) else c.addMediaItem(song.toTaggedItem(ADDED_TAG))
    }

    /**
     * [QueuePlayer]: runs [action] on the queue with the connected controller; while the app is
     * in the background (disconnected), with a short-lived controller of its own, released soon
     * after.
     */
    override suspend fun <T> withQueue(action: (QueueAccess) -> T): T? = suspendCancellableCoroutine { cont ->
        onController { c ->
            if (!cont.isActive) return@onController
            val result = if (c == null) {
                null
            } else {
                try {
                    action(ControllerQueue(c))
                } catch (e: Exception) {
                    AppLog.e(TAG, "Queue change failed: ${e.javaClass.simpleName}", e)
                    null
                }
            }
            cont.resume(result)
        }
    }

    /**
     * Calls [action] on the main thread with a controller: the connected one, the one being
     * connected once it is ready, or else one connected just for [action]; null if that fails.
     */
    private fun onController(action: (MediaController?) -> Unit) {
        controller?.let { return action(it) }
        val connecting = future
        if (connecting != null) {
            // Runs after connect()'s own listener, which sets the controller (or gives up).
            connecting.addListener({ onController(action) }, ContextCompat.getMainExecutor(context))
            return
        }
        val f = MediaController.Builder(context, sessionToken()).buildAsync()
        f.addListener({
            val c = try {
                f.get()
            } catch (e: Exception) {
                AppLog.w(TAG, "Could not reach the player: ${e.javaClass.simpleName}")
                null
            }
            try {
                action(c)
            } finally {
                // Kept a moment so that the commands just sent are carried out before it goes.
                scope.launch {
                    delay(SHORT_LIVED_CONTROLLER_MS)
                    MediaController.releaseFuture(f)
                }
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun sessionToken() = SessionToken(context, ComponentName(context, PlaybackService::class.java))

    private fun setQueue(c: MediaController, songs: List<Song>, startIndex: Int, tag: String?, positionMs: Long = 0L) {
        c.setMediaItems(songs.map { it.toTaggedItem(tag) }, startIndex.coerceIn(0, songs.lastIndex), positionMs.coerceAtLeast(0L))
        c.prepare()
        c.play()
    }

    /** The queue as [c] has it, for [withQueue]. */
    private inner class ControllerQueue(private val c: MediaController) : QueueAccess {
        override val entries: List<QueueEntry>
            get() = List(c.mediaItemCount) { i ->
                val item = c.getMediaItemAt(i)
                QueueEntry(item.mediaId, item.mediaMetadata.extras?.getString(EXTRA_QUEUE_TAG))
            }

        override val currentIndex: Int get() = if (c.mediaItemCount == 0) -1 else c.currentMediaItemIndex

        override fun start(songs: List<Song>, startIndex: Int, tag: String) {
            if (songs.isNotEmpty()) setQueue(c, songs, startIndex, tag)
        }

        override fun start(songs: List<Song>, startIndex: Int, tag: String, positionMs: Long) {
            if (songs.isNotEmpty()) setQueue(c, songs, startIndex, tag, positionMs)
        }

        override fun insert(index: Int, songs: List<Song>, tag: String) {
            if (songs.isEmpty()) return
            val at = index.coerceIn(0, c.mediaItemCount)
            // Like autoplay: a player that ran out of songs before these arrived goes on with them.
            val ended = c.playbackState == Player.STATE_ENDED && c.currentMediaItemIndex == at - 1
            c.addMediaItems(at, songs.map { it.toTaggedItem(tag) })
            if (ended && c.playWhenReady) c.seekToDefaultPosition(at)
        }
    }

    fun skipNext() = withController { c ->
        if (!c.hasNextMediaItem()) return@withController
        c.seekToNextMediaItem()
        resume(c)
    }

    /** Restarts the current song, or goes to the previous one when near its start. */
    fun skipPrevious() = withController { c ->
        c.seekToPrevious()
        resume(c)
    }

    /** Jumps to the song at [index] of the queue and plays it. */
    fun skipTo(index: Int) = withController { c ->
        if (index !in 0 until c.mediaItemCount) return@withController
        c.seekToDefaultPosition(index)
        resume(c)
    }

    fun seekTo(positionMs: Long) = withController { c ->
        c.seekTo(positionMs.coerceAtLeast(0L))
        _state.update { it.copy(positionMs = positionMs.coerceAtLeast(0L)) }
    }

    fun removeAt(index: Int) = withController { c ->
        if (index in 0 until c.mediaItemCount) c.removeMediaItem(index)
    }

    fun move(fromIndex: Int, toIndex: Int) = withController { c ->
        val range = 0 until c.mediaItemCount
        if (fromIndex in range && toIndex in range && fromIndex != toIndex) c.moveMediaItem(fromIndex, toIndex)
    }

    /** Shuffles the songs after the current one, once. There is no lasting shuffle mode. */
    fun shuffleUpcoming() = withController { c ->
        val from = c.currentMediaItemIndex + 1
        val count = c.mediaItemCount
        if (count - from < 2) return@withController
        val upcoming = (from until count).map { c.getMediaItemAt(it) }.shuffled()
        c.replaceMediaItems(from, count, upcoming)
    }

    fun cycleRepeat() = withController { c ->
        c.repeatMode = when (c.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Pause after [minutes]. */
    fun startSleepTimer(minutes: Int) = timer.startMinutes(minutes, SystemClock.elapsedRealtime())

    /** Pause at the end of the song now playing. */
    fun startSleepTimerAtEndOfSong() = timer.startEndOfSong()

    fun cancelSleepTimer() = timer.cancel()

    /** Plays at [speed] (one of [PlaybackSpeed.CHOICES]); the pitch stays as it is. */
    fun setSpeed(speed: Float) = withController { c -> c.setPlaybackSpeed(speed) }

    fun togglePlayPause() = withController { c ->
        if (c.isPlaying) {
            c.pause()
        } else {
            if (c.playbackState == Player.STATE_ENDED) c.seekToDefaultPosition()
            resume(c)
        }
    }

    /** Starts playback, preparing first if the player is idle (fresh, restored, or after an error). */
    private fun resume(c: MediaController) {
        if (c.playbackState == Player.STATE_IDLE) c.prepare()
        c.play()
    }

    fun consumeError(id: Long) = _state.update { if (it.error?.id == id) it.copy(error = null) else it }

    private fun withController(action: (MediaController) -> Unit) {
        val c = controller
        if (c != null) action(c) else {
            pending = action
            connect()
        }
    }

    private fun refresh(player: Player, queueChanged: Boolean) {
        val metadata = player.mediaMetadata
        // Rebuilding the queue walks the whole playlist, so only do it when the playlist changed.
        val queue = if (queueChanged) {
            // One entry per playlist item, always: the UI addresses songs by their index here.
            (0 until player.mediaItemCount).map { index ->
                val item = player.getMediaItemAt(index)
                item.toSongOrNull() ?: Song(
                    videoId = item.mediaId,
                    title = item.mediaMetadata.title?.toString().orEmpty(),
                    artists = item.mediaMetadata.artist?.toString().orEmpty(),
                    album = null,
                    durationText = null,
                    thumbnailUrl = item.mediaMetadata.artworkUri?.toString(),
                )
            }
        } else null
        _state.update {
            it.copy(
                queue = queue ?: it.queue,
                currentIndex = if (player.mediaItemCount == 0) -1 else player.currentMediaItemIndex,
                hasNext = player.hasNextMediaItem(),
                hasPrevious = player.hasPreviousMediaItem(),
                speed = player.playbackParameters.speed,
                repeat = when (player.repeatMode) {
                    Player.REPEAT_MODE_ALL -> RepeatMode.ALL
                    Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                    else -> RepeatMode.OFF
                },
                hasMedia = player.currentMediaItem != null,
                title = metadata.title?.toString(),
                artist = metadata.artist?.toString(),
                artworkUri = metadata.artworkUri?.toString(),
                isPlaying = player.isPlaying,
                isBuffering = player.playbackState == Player.STATE_BUFFERING,
                positionMs = player.currentPosition,
                durationMs = player.duration.takeIf { d -> d != C.TIME_UNSET } ?: 0L,
            )
        }
        updatePolling(player.isPlaying)
    }

    /** Position only changes while playing, so poll (twice a second) only then. */
    private fun updatePolling(playing: Boolean) {
        if (playing && pollJob?.isActive != true) {
            pollJob = scope.launch {
                while (isActive) {
                    controller?.let { c ->
                        _state.update {
                            it.copy(
                                positionMs = c.currentPosition,
                                durationMs = c.duration.takeIf { d -> d != C.TIME_UNSET } ?: 0L,
                            )
                        }
                    }
                    delay(500)
                }
            }
        } else if (!playing) {
            pollJob?.cancel()
            pollJob = null
        }
    }

    /**
     * The service skips unplayable songs and retries after network failures by itself, so an
     * error is only worth showing if the player is still stuck on it a moment later, and the
     * same message is not repeated while the service keeps retrying.
     */
    private fun reportErrorUnlessRecovered(message: String) {
        errorJob?.cancel()
        errorJob = scope.launch {
            delay(ERROR_GRACE_MS)
            if (controller?.playerError == null) return@launch
            val now = SystemClock.elapsedRealtime()
            if (message == lastShownMessage && now - lastShownAtMs < ERROR_REPEAT_MS) return@launch
            lastShownMessage = message
            lastShownAtMs = now
            reportError(message)
        }
    }

    private fun reportError(message: String) {
        errorCounter++
        _state.update { it.copy(error = PlayerError(errorCounter, message)) }
    }

    /**
     * The service already replaces exception text with a short localized message (see
     * `UserFacingErrorPlayer`); the technical detail is in the event log, not on screen.
     */
    private fun describe(error: PlaybackException): String =
        error.message?.takeIf { it.isNotBlank() } ?: error.cause?.message?.takeIf { it.isNotBlank() }
            ?: error.errorCodeName

    private companion object {
        const val TAG = "player"

        /** How long the service gets to skip or retry before an error is shown. */
        const val ERROR_GRACE_MS = 1_500L

        /** The same error message is shown at most once in this period. */
        const val ERROR_REPEAT_MS = 120_000L

        /** How long a controller connected for one [withQueue] call is kept. */
        const val SHORT_LIVED_CONTROLLER_MS = 2_000L

        /** Metadata extra holding a queue entry's tag ([QueueEntry.tag]). */
        const val EXTRA_QUEUE_TAG = "app.plak.queueTag"

        /** The tag of a song added with [playNext] or [addToQueue]. */
        const val ADDED_TAG = "added"

        /** [toMediaItem], with [tag] in the metadata extras when it is set. */
        fun Song.toTaggedItem(tag: String?): MediaItem {
            val item = toMediaItem()
            if (tag == null) return item
            val metadata = item.mediaMetadata
            val extras = Bundle(metadata.extras ?: Bundle.EMPTY).apply { putString(EXTRA_QUEUE_TAG, tag) }
            return item.buildUpon().setMediaMetadata(metadata.buildUpon().setExtras(extras).build()).build()
        }
    }
}
