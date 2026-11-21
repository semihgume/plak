package app.plak.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import app.plak.diagnostics.AppLog
import app.plak.innertube.Song

/**
 * Told once per playthrough that a song was really played: 30 seconds of it were heard, or it
 * played to its end, whichever came first. Called on the main thread; keep it quick.
 */
fun interface SongPlayedListener {
    fun onSongPlayed(song: Song)

    companion object {
        val NONE = SongPlayedListener { }
    }
}

/**
 * Feeds [player]'s playthroughs into a [PlayTimeTracker] and reports played songs to the
 * listener [listener] returns at that moment. Main thread only.
 */
class PlayTracking(
    private val player: Player,
    private val listener: () -> SongPlayedListener,
) {
    private val tracker = PlayTimeTracker()
    private val handler = Handler(Looper.getMainLooper())
    private val check = Runnable { poll() }
    private var song: Song? = null

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val now = SystemClock.elapsedRealtime()
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
            ) {
                if (tracker.finish(now)) report("finished")
            }
            song = mediaItem?.toSongOrNull()
            if (song != null) tracker.begin(now, player.isPlaying) else tracker.clear()
            schedule()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED && tracker.finish(SystemClock.elapsedRealtime())) {
                report("finished")
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            tracker.setPlaying(isPlaying, SystemClock.elapsedRealtime())
            schedule()
        }
    }

    fun start() {
        player.addListener(playerListener)
        song = player.currentMediaItem?.toSongOrNull()
        if (song != null) tracker.begin(SystemClock.elapsedRealtime(), player.isPlaying)
        schedule()
    }

    fun release() {
        player.removeListener(playerListener)
        handler.removeCallbacks(check)
    }

    private fun poll() {
        if (tracker.poll(SystemClock.elapsedRealtime())) report("30 s heard")
        schedule()
    }

    private fun schedule() {
        handler.removeCallbacks(check)
        val wait = tracker.msUntilThreshold(SystemClock.elapsedRealtime()) ?: return
        handler.postDelayed(check, wait + 20L)
    }

    private fun report(why: String) {
        val played = song ?: return
        AppLog.i(TAG, "played ${played.videoId} ($why)")
        try {
            listener().onSongPlayed(played)
        } catch (e: Exception) {
            AppLog.e(TAG, "play listener failed", e)
        }
    }

    private companion object {
        const val TAG = "plays"
    }
}
