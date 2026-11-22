@file:OptIn(UnstableApi::class)

package app.plak.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.plak.diagnostics.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Carries out the [SleepTimer] on [player], inside the playback service, so it works with the
 * screen off and the app in the background: fades the volume (through [volume], so the loudness
 * gain stays as it is) over the last seconds, pauses, then restores the volume.
 *
 * - A timer of minutes runs on the monotonic clock and pauses when due.
 * - "End of this song" uses the player's own pause at the end of a media item, so the next song
 *   is not started; the player stops there as if the user had paused, which is neither an error
 *   for recovery nor an end of the queue for autoplay. If the song is skipped meanwhile, the
 *   timer follows the song now playing.
 * - A timer kept from before a restart (see [SleepTimer]) is carried out the same way, with two
 *   checks so it never stops music started after it was meant to act: a timer of minutes whose
 *   deadline passed before playback was asked for is only cleared
 *   ([SleepTimerPlan.pausesWhenDue]), and an "end of this song" timer holds only when its own song
 *   is the one played ([SleepTimer.confirmRestoredSong]).
 * - Pausing by any other means (the user, headphones unplugged, another app taking the audio,
 *   recovery giving up) cancels the timer: there is nothing left to put to sleep.
 * - With no timer it does nothing to the player.
 *
 * Main thread only. The handler's clock stops while the phone sleeps, but it does not sleep
 * while the player plays (the player holds a wake lock); see [SleepTimerPlan.MAX_WAIT_MS].
 */
class SleepTimerDriver(
    private val player: ExoPlayer,
    private val timer: SleepTimer,
    private val volume: PlayerVolume,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val check = Runnable { update() }

    /** True while this driver itself pauses the player, so that pause does not count as the user's. */
    private var pausing = false

    /** Whether this driver set the player's pause at the end of media items. */
    private var pauseAtEndSet = false

    /** When playback was last asked for (monotonic clock); null while it has not been. */
    private var playRequestedAt: Long? = null

    private val listener = object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                playRequestedAt = SystemClock.elapsedRealtime()
                onPlayRequested()
                return
            }
            if (pausing || timer.state.value == SleepTimerState.Off) return
            if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
                timer.state.value == SleepTimerState.EndOfSong
            ) {
                AppLog.i(TAG, "paused at the end of the song")
            } else {
                AppLog.i(TAG, "cancelled: playback paused (${PlaybackEventLogger.playWhenReadyReason(reason)})")
            }
            timer.cancel()
            reset()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // The last song of the queue ended: nothing more to wait for.
            if (playbackState == Player.STATE_ENDED && timer.state.value == SleepTimerState.EndOfSong) {
                AppLog.i(TAG, "queue ended before the end-of-song pause")
                fire()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            timer.followSong(mediaItem?.mediaId)
            onSongMoved()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) = onSongMoved()

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) = onSongMoved()

        override fun onIsPlayingChanged(isPlaying: Boolean) = onSongMoved()
    }

    fun start() {
        player.addListener(listener)
        if (player.playWhenReady) playRequestedAt = SystemClock.elapsedRealtime()
        if (timer.state.value != SleepTimerState.Off) AppLog.i(TAG, "kept from before a restart")
        scope.launch {
            timer.state.collect { state ->
                when (state) {
                    SleepTimerState.Off -> reset()
                    is SleepTimerState.Until -> {
                        AppLog.i(TAG, "set: ${state.remainingMs(SystemClock.elapsedRealtime()) / 1000} s")
                        setPauseAtEnd(false)
                        update()
                    }
                    SleepTimerState.EndOfSong -> {
                        AppLog.i(TAG, "set: end of the song")
                        timer.followSong(player.currentMediaItem?.mediaId)
                        setPauseAtEnd(true)
                        update()
                    }
                }
            }
        }
    }

    /** The service is going: a timer cannot outlive the player it was meant for. */
    fun release() {
        scope.cancel()
        player.removeListener(listener)
        handler.removeCallbacks(check)
        if (timer.state.value != SleepTimerState.Off) timer.cancel()
        reset()
    }

    /**
     * Playback was asked for: a kept "end of this song" timer is checked against the song, and a
     * timer of minutes looks at once, so one already past its deadline is cleared before any fade.
     */
    private fun onPlayRequested() {
        when (timer.state.value) {
            SleepTimerState.Off -> Unit
            is SleepTimerState.Until -> update()
            SleepTimerState.EndOfSong -> {
                if (!timer.confirmRestoredSong(player.currentMediaItem?.mediaId)) {
                    AppLog.i(TAG, "dropped: the kept end-of-song timer was for another song, or too old")
                } else {
                    update()
                }
            }
        }
    }

    /** The end of the song moved (seek, skip, speed, stall): look again at once. */
    private fun onSongMoved() {
        if (timer.state.value == SleepTimerState.EndOfSong) update()
    }

    private fun update() {
        handler.removeCallbacks(check)
        val state = timer.state.value
        if (state == SleepTimerState.Off) return
        val now = SystemClock.elapsedRealtime()
        if (SleepTimerPlan.isDue(state, now)) {
            val deadline = (state as SleepTimerState.Until).deadlineMs
            if (SleepTimerPlan.pausesWhenDue(deadline, player.playWhenReady, playRequestedAt)) {
                AppLog.i(TAG, "time is up: pausing")
                fire()
            } else {
                // Nothing was playing at the deadline: clear the timer, leave the player alone.
                AppLog.i(TAG, "time is up with nothing playing since before: cleared")
                timer.cancel()
            }
            return
        }
        val duration = player.duration.takeIf { it != C.TIME_UNSET }
        val remaining = SleepTimerPlan.remainingMs(state, now, player.currentPosition, duration, player.playbackParameters.speed)
        volume.setFade(SleepTimerPlan.fadeVolume(remaining))
        handler.postDelayed(check, SleepTimerPlan.nextCheckMs(state, remaining))
    }

    /** Pauses, then clears the timer and restores the volume. */
    private fun fire() {
        pausing = true
        try {
            player.pause()
        } finally {
            pausing = false
        }
        timer.cancel()
        reset()
    }

    /** Back to no timer: full volume (the loudness gain alone), no pause at the end of songs. */
    private fun reset() {
        handler.removeCallbacks(check)
        setPauseAtEnd(false)
        volume.setFade(1f)
    }

    private fun setPauseAtEnd(pause: Boolean) {
        if (pause == pauseAtEndSet) return
        pauseAtEndSet = pause
        player.pauseAtEndOfMediaItems = pause
    }

    private companion object {
        const val TAG = "sleep"
    }
}
