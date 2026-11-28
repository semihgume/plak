package app.plak.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import app.plak.diagnostics.AppLog
import app.plak.innertube.Song
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Saves [player]'s queue to [store] and brings it back:
 * - saves shortly after the queue or the current song changes, at once on pause, every
 *   [PERIODIC_SAVE_MS] while playing, and on [saveNow] (task removed, service destroyed);
 * - [restore] puts the saved queue into an empty player without preparing it, so nothing plays,
 *   no notification appears and no network is used until the user presses play;
 * - [load] serves playback resumption.
 *
 * File access runs on one background thread, in order, so a load always sees the last save.
 * Must be used on the main thread (the player's application thread).
 */
class QueuePersistence(
    private val player: Player,
    private val store: QueueStore,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val io: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "plak-queue-store") }
    private val debouncedSave = Runnable { saveNow("changed") }
    private val periodicSave = object : Runnable {
        override fun run() {
            // Only the position moved: not worth a line in the event log every 30 seconds.
            saveNow("periodic", logged = false)
            handler.postDelayed(this, PERIODIC_SAVE_MS)
        }
    }

    /** Saving starts only after the restore attempt, so an empty starting player cannot erase the file. */
    private var restored = false
    private var released = false

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                )
            ) {
                handler.removeCallbacks(debouncedSave)
                handler.postDelayed(debouncedSave, DEBOUNCE_MS)
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady) saveNow("paused")
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            handler.removeCallbacks(periodicSave)
            if (isPlaying) handler.postDelayed(periodicSave, PERIODIC_SAVE_MS)
        }
    }

    /** Starts listening and restores the saved queue if the player is still empty by then. */
    fun start(onRestored: () -> Unit = {}) {
        player.addListener(listener)
        submit {
            val saved = store.read()
            handler.post {
                if (released) return@post
                restore(saved)
                restored = true
                onRestored()
            }
        }
    }

    private fun restore(saved: SavedQueue?) {
        if (saved == null) {
            AppLog.i(TAG, "no saved queue")
            return
        }
        if (player.mediaItemCount > 0) {
            AppLog.i(TAG, "saved queue not restored: the player already has a queue")
            return
        }
        player.setMediaItems(saved.toSongs().map { it.toMediaItem() }, saved.currentIndex, saved.positionMs)
        player.repeatMode = saved.repeatMode
        AppLog.i(
            TAG,
            "restored ${saved.songs.size} songs, current ${saved.songs[saved.currentIndex].videoId} " +
                "(#${saved.currentIndex}) at ${saved.positionMs / 1000} s; not prepared",
        )
    }

    /** Reads the saved queue in the background for playback resumption. */
    fun load(): ListenableFuture<SavedQueue?> {
        val future = SettableFuture.create<SavedQueue?>()
        if (!submit { future.set(store.read()) }) future.set(null)
        return future
    }

    /**
     * Captures the queue now (main thread) and writes it in the background. Unless [logged] is
     * false the event log gets a line; a failure always does.
     */
    fun saveNow(why: String, logged: Boolean = true) {
        if (!restored || released) return
        handler.removeCallbacks(debouncedSave)
        val count = player.mediaItemCount
        val songs = ArrayList<Song>(count)
        var currentIndex = 0
        var currentIsSong = false
        val current = player.currentMediaItemIndex
        for (i in 0 until count) {
            // Items that are not songs (none are expected) are left out.
            val song = player.getMediaItemAt(i).toSongOrNull() ?: continue
            if (i <= current) currentIndex = songs.size
            if (i == current) currentIsSong = true
            songs += song
        }
        val position = player.currentPosition.takeIf { it != C.TIME_UNSET && currentIsSong } ?: 0L
        val snapshot = SavedQueue.of(songs, currentIndex, position, player.repeatMode)
        submit {
            try {
                store.write(snapshot)
                if (logged) AppLog.d(TAG, "saved ${snapshot?.songs?.size ?: 0} songs ($why)")
            } catch (e: Exception) {
                AppLog.e(TAG, "saving the queue failed", e)
            }
        }
    }

    /** Saves one last time and stops; queued file work still completes. */
    fun release() {
        saveNow("released")
        released = true
        player.removeListener(listener)
        handler.removeCallbacks(debouncedSave)
        handler.removeCallbacks(periodicSave)
        io.shutdown()
    }

    private fun submit(task: () -> Unit): Boolean = try {
        io.execute(task)
        true
    } catch (_: RejectedExecutionException) {
        false
    }

    private companion object {
        const val TAG = "queue"
        const val DEBOUNCE_MS = 2_000L
        const val PERIODIC_SAVE_MS = 30_000L
    }
}
