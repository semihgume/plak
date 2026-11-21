package app.plak.auto

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import app.plak.diagnostics.AppLog
import app.plak.innertube.Song
import app.plak.playback.toSongOrNull
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * A heart button for the current song, offered to controllers through the session's media
 * button preferences (Android Auto's now-playing screen shows it as a custom action; the system
 * media controls may show it too). Pressing it toggles the song in the liked songs; the icon
 * follows the library, so a like from the phone shows up in the car as well.
 *
 * Main thread only.
 */
@UnstableApi
class LikeButton(
    private val player: Player,
    private val favoriteIds: Flow<Set<String>>,
    private val toggleFavorite: suspend (Song) -> Boolean,
    private val labels: Labels,
    private val scope: CoroutineScope,
) {
    class Labels(val like: String, val unlike: String)

    private var session: MediaSession? = null
    private var liked: Set<String>? = null

    /** What the session currently shows: null = no button, else whether the heart is filled. */
    private var shown: Boolean? = null
    private var shownAny = false

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = update()

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) = update()
    }

    fun start(session: MediaSession) {
        this.session = session
        player.addListener(listener)
        scope.launch {
            try {
                favoriteIds.collect {
                    liked = it
                    update()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "cannot watch liked songs; the like button stays as it is", e)
            }
        }
        update()
    }

    fun release() {
        player.removeListener(listener)
        session = null
    }

    /** Handles the like command: toggles the current song. */
    fun onCommand(): ListenableFuture<SessionResult> {
        val song = player.currentMediaItem?.toSongOrNull()
            ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        return scope.launchFuture {
            try {
                val nowLiked = toggleFavorite(song)
                AppLog.i(TAG, "${if (nowLiked) "liked" else "unliked"} ${song.videoId} from a controller")
                SessionResult(SessionResult.RESULT_SUCCESS)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "could not change the like of ${song.videoId}", e)
                SessionResult(SessionError.ERROR_UNKNOWN)
            }
        }
    }

    private fun update() {
        val s = session ?: return
        val videoId = player.currentMediaItem?.mediaId?.takeIf { BrowseId.isVideoId(it) }
        val ids = liked
        val state: Boolean? = if (videoId == null || ids == null) null else videoId in ids
        if (shownAny && state == shown) return
        shown = state
        shownAny = true
        s.setMediaButtonPreferences(buttons(state))
    }

    private fun buttons(state: Boolean?): List<CommandButton> {
        if (state == null) return emptyList()
        return listOf(
            CommandButton.Builder(if (state) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
                .setDisplayName(if (state) labels.unlike else labels.like)
                .setSessionCommand(COMMAND)
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .build(),
        )
    }

    companion object {
        private const val TAG = "auto"

        /** The custom session command behind the button. */
        val COMMAND = SessionCommand("app.plak.TOGGLE_LIKE", Bundle.EMPTY)
    }
}
