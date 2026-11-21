package app.plak.playback

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import app.plak.diagnostics.AppLog

/**
 * Carries out [RecoveryPolicy] on [player]: skips songs that cannot be played and prepares the
 * same song again after network failures (on a timer and when [network] comes back).
 *
 * While a network retry is pending a partial wake lock is held (bounded by the policy's give-up
 * time) so the timer also fires with the screen off; the player holds none while it is idle.
 *
 * Must be created, started and released on the main thread (the player's application thread).
 */
class PlaybackRecovery(
    context: Context,
    private val player: Player,
    private val queueIdentity: QueueIdentity,
    private val network: NetworkMonitor,
    /** Whether a song (by video id) plays without a network, i.e. is fully cached. */
    private val isAvailableOffline: (String) -> Boolean,
) {
    private val policy = RecoveryPolicy(SystemClock::elapsedRealtime)
    private val handler = Handler(Looper.getMainLooper())
    private val retryRunnable = Runnable { retry("timer") }
    private val wakeLock = context.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "plak:recovery")
        ?.apply { setReferenceCounted(false) }
    private var seenGeneration = queueIdentity.generation
    private var released = false

    /** Kind of the error the player is currently stuck on, or null when it is not stuck. */
    var currentErrorKind: RecoveryPolicy.Kind? = null
        private set

    /** True after the policy gave up on the current error; nothing moves on by itself then. */
    var gaveUp: Boolean = false
        private set

    private val listener = object : Player.Listener {
        override fun onPlayerError(error: PlaybackException) = handleError(error)

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) return
            if (currentErrorKind != null || policy.isWaitingToRetry) AppLog.i(TAG, "playing again")
            policy.onPlaying()
            currentErrorKind = null
            gaveUp = false
            cancelRetry()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady) {
                gaveUp = false
                return
            }
            if (policy.isWaitingToRetry) AppLog.i(TAG, "paused: pending retry cancelled")
            policy.onIntentChanged()
            cancelRetry()
        }

        override fun onPlayerErrorChanged(error: PlaybackException?) {
            if (error == null && player.playbackState == Player.STATE_IDLE) {
                // stop() cleared the error: the user does not want to play this any more.
                if (policy.isWaitingToRetry) AppLog.i(TAG, "stopped: pending retry cancelled")
                policy.onIntentChanged()
                cancelRetry()
                currentErrorKind = null
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            queueIdentity.update(entryUids(player))
            if (queueIdentity.generation == seenGeneration) return
            seenGeneration = queueIdentity.generation
            if (policy.isWaitingToRetry) AppLog.i(TAG, "new queue: pending retry cancelled")
            policy.onIntentChanged()
            cancelRetry()
            currentErrorKind = null
            gaveUp = false
        }
    }

    fun start() {
        player.addListener(listener)
        network.addListener { retry("network back") }
    }

    fun release() {
        released = true
        player.removeListener(listener)
        cancelRetry()
    }

    private fun handleError(error: PlaybackException) {
        val classification = RecoveryPolicy.classify(error.errorCode, error)
        currentErrorKind = classification.kind
        val id = player.currentMediaItem?.mediaId ?: "none"
        val decision = policy.onError(classification.kind, player.playWhenReady, player.hasNextMediaItem(), offlineView)
        AppLog.i(TAG, "$id failed (${classification.label}, ${error.errorCodeName}): ${describe(decision)}")
        when (decision) {
            is RecoveryPolicy.Decision.SkipToOffline -> {
                cancelRetry()
                handler.post {
                    // Re-check: the user may have acted between the error and now.
                    val index = decision.index
                    if (released || player.playerError == null || index >= player.mediaItemCount) return@post
                    player.seekToDefaultPosition(index)
                    player.prepare()
                }
            }
            is RecoveryPolicy.Decision.SkipToNext -> handler.post {
                // Re-check: the user may have acted between the error and now.
                if (released || player.playerError == null || !player.hasNextMediaItem()) return@post
                player.seekToNextMediaItem()
                player.prepare()
            }
            is RecoveryPolicy.Decision.RetryLater -> {
                handler.removeCallbacks(retryRunnable)
                handler.postDelayed(retryRunnable, decision.delayMs)
                wakeLock?.acquire(RecoveryPolicy.GIVE_UP_AFTER_MS)
                // If the network is already back (the error came from a hiccup), the timer
                // still decides: retrying at once could spin on a server that fails fast.
            }
            is RecoveryPolicy.Decision.GiveUp -> {
                gaveUp = true
                cancelRetry()
                player.pause()
            }
            is RecoveryPolicy.Decision.Stay -> cancelRetry()
        }
    }

    private fun retry(trigger: String) {
        if (released || !policy.isWaitingToRetry) return
        if (player.playerError == null || player.playbackState != Player.STATE_IDLE || !player.playWhenReady) {
            AppLog.i(TAG, "retry ($trigger) not needed any more")
            policy.onIntentChanged()
            cancelRetry()
            return
        }
        if (!policy.takeRetry()) return
        cancelRetry()
        AppLog.i(TAG, "retrying ${player.currentMediaItem?.mediaId ?: "none"} at ${player.currentPosition / 1000} s ($trigger)")
        player.prepare()
    }

    private fun cancelRetry() {
        handler.removeCallbacks(retryRunnable)
        if (wakeLock?.isHeld == true) wakeLock.release()
    }

    private fun describe(decision: RecoveryPolicy.Decision) = when (decision) {
        is RecoveryPolicy.Decision.SkipToNext -> "skipping to the next song (${decision.failedSongsInARow} in a row)"
        is RecoveryPolicy.Decision.RetryLater -> "retry ${decision.attempt} in ${decision.delayMs / 1000} s or when the network is back"
        is RecoveryPolicy.Decision.Stay -> "staying (${decision.why})"
        is RecoveryPolicy.Decision.GiveUp -> "giving up and pausing (${decision.why})"
        is RecoveryPolicy.Decision.SkipToOffline -> {
            val ahead = decision.index - player.currentMediaItemIndex
            val target = player.getMediaItemAt(decision.index).mediaId
            "no network: skipping $ahead song(s) ahead to $target, which is available offline"
        }
    }

    /** Asked by the policy only after a retry failed too. */
    private val offlineView = object : RecoveryPolicy.OfflineView {
        override fun hasValidatedNetwork(): Boolean = network.hasValidatedNetwork()

        override fun nearestOfflineIndex(): Int? {
            val current = player.currentMediaItemIndex
            val last = minOf(player.mediaItemCount - 1, current + RecoveryPolicy.OFFLINE_LOOKAHEAD)
            return (current + 1..last).firstOrNull { isAvailableOffline(player.getMediaItemAt(it).mediaId) }
        }
    }

    private companion object {
        const val TAG = "recovery"
    }
}

/** Per-entry uids of the player's playlist; see [QueueIdentity]. */
fun entryUids(player: Player): List<Any> {
    val timeline = player.currentTimeline
    val window = Timeline.Window()
    return List(timeline.windowCount) { timeline.getWindow(it, window).uid }
}

/**
 * ExoPlayer's default policy retries a failed load a few times before reporting it. A refusal
 * from YouTube ([RecoveryPolicy.isRefusal]) will not change on retry, so it is reported at once:
 * one player request per unplayable song instead of four, and a quicker skip. Neither will a
 * changed stream ([RecoveryPolicy.isStreamChange]): only preparing the song again helps.
 */
@UnstableApi
class RefusalAwareLoadErrorPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (RecoveryPolicy.isRefusal(loadErrorInfo.exception) || RecoveryPolicy.isStreamChange(loadErrorInfo.exception)) C.TIME_UNSET
        else super.getRetryDelayMsFor(loadErrorInfo)
}
