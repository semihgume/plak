package app.plak.playback

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.plak.innertube.Song
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlayerUiState(
    val hasMedia: Boolean = false,
    val title: String? = null,
    val artist: String? = null,
    val artworkUri: String? = null,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    /** Latest playback error not yet shown to the user. */
    val error: PlayerError? = null,
)

data class PlayerError(val id: Long, val message: String)

/**
 * The UI's handle on [PlaybackService]: owns a [MediaController] between [connect] and
 * [disconnect] and mirrors the player into [state]. Must be used on the main thread.
 */
class PlayerConnection(context: Context) {
    private val context = context.applicationContext
    private val scope = MainScope()
    private val _state = MutableStateFlow(PlayerUiState())
    val state: StateFlow<PlayerUiState> = _state.asStateFlow()

    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var pending: ((MediaController) -> Unit)? = null
    private var pollJob: Job? = null
    private var errorCounter = 0L

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh(player)

        override fun onPlayerError(error: PlaybackException) = reportError(describe(error))
    }

    fun connect() {
        if (future != null) return
        val token = SessionToken(context, ComponentName(context, PlaybackService::class.java))
        val f = MediaController.Builder(context, token).buildAsync()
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
            refresh(c)
            pending?.invoke(c)
            pending = null
        }, ContextCompat.getMainExecutor(context))
    }

    fun disconnect() {
        pollJob?.cancel()
        pollJob = null
        controller?.removeListener(listener)
        controller = null
        future?.let { MediaController.releaseFuture(it) }
        future = null
        pending = null
    }

    fun play(song: Song) = withController { c ->
        val item = MediaItem.Builder()
            .setMediaId(song.videoId)
            .setUri(YouTubeDataSource.uriFor(song.videoId))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(song.title)
                    .setArtist(song.artists)
                    .setAlbumTitle(song.album)
                    .setArtworkUri(song.thumbnailUrl?.toUri())
                    .build(),
            )
            .build()
        c.setMediaItem(item)
        c.prepare()
        c.play()
    }

    fun togglePlayPause() = withController { c ->
        if (c.isPlaying) {
            c.pause()
        } else {
            when (c.playbackState) {
                Player.STATE_IDLE -> c.prepare()
                Player.STATE_ENDED -> c.seekToDefaultPosition()
                else -> Unit
            }
            c.play()
        }
    }

    fun consumeError(id: Long) = _state.update { if (it.error?.id == id) it.copy(error = null) else it }

    private fun withController(action: (MediaController) -> Unit) {
        val c = controller
        if (c != null) action(c) else {
            pending = action
            connect()
        }
    }

    private fun refresh(player: Player) {
        val metadata = player.mediaMetadata
        _state.update {
            it.copy(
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

    private fun reportError(message: String) {
        errorCounter++
        _state.update { it.copy(error = PlayerError(errorCounter, message)) }
    }

    private fun describe(error: PlaybackException): String =
        error.cause?.message?.takeIf { it.isNotBlank() } ?: error.message ?: error.errorCodeName
}
