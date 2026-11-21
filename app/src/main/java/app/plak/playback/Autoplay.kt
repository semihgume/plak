package app.plak.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import app.plak.diagnostics.AppLog
import app.plak.innertube.InnerTube
import app.plak.innertube.RadioPage
import app.plak.innertube.Song
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Keeps the queue from running out: carries out [AutoplayPlanner] on [player], fetching radio
 * pages through [innerTube] and appending the new songs. When the player already reached the
 * end of the queue (or is stuck on a failed last song) while meant to play, it continues into
 * the first appended song. Without a network it falls back to downloaded songs
 * ([downloadedSongs]) as [AutoplayPlanner] allows.
 *
 * Must be created, started and released on the main thread (the player's application thread).
 */
class Autoplay(
    private val player: Player,
    private val innerTube: InnerTube,
    private val enabled: StateFlow<Boolean>,
    private val queueIdentity: QueueIdentity,
    private val network: NetworkMonitor,
    private val recovery: PlaybackRecovery,
    /** Fully downloaded songs (`Downloads.getDownloadedSongs`). */
    private val downloadedSongs: suspend () -> List<Song>,
) {
    private val planner = AutoplayPlanner(SystemClock::elapsedRealtime)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val backoffRunnable = Runnable { evaluate("backoff over") }
    private var fetch: Job? = null
    private var lastLoggedReason: AutoplayPlanner.Reason? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED,
                    Player.EVENT_MEDIA_ITEM_TRANSITION,
                    Player.EVENT_PLAYBACK_STATE_CHANGED,
                    Player.EVENT_PLAY_WHEN_READY_CHANGED,
                    Player.EVENT_REPEAT_MODE_CHANGED,
                )
            ) {
                evaluate("player")
            }
        }
    }

    fun start() {
        player.addListener(listener)
        scope.launch { enabled.collect { evaluate("setting") } }
        network.addListener { evaluate("network back") }
    }

    fun release() {
        player.removeListener(listener)
        handler.removeCallbacks(backoffRunnable)
        scope.cancel()
    }

    private fun queue(): AutoplayPlanner.Queue {
        queueIdentity.update(entryUids(player))
        val count = player.mediaItemCount
        return AutoplayPlanner.Queue(
            generation = queueIdentity.generation,
            videoIds = List(count) { player.getMediaItemAt(it).mediaId },
            currentIndex = if (count == 0) -1 else player.currentMediaItemIndex,
            repeatOff = player.repeatMode == Player.REPEAT_MODE_OFF,
            enabled = enabled.value,
            active = player.playWhenReady || player.playbackState != Player.STATE_IDLE,
        )
    }

    private fun evaluate(trigger: String) {
        if (!scope.isActive) return
        when (val action = planner.evaluate(queue())) {
            is AutoplayPlanner.Action.None -> onIdle(action.reason)
            is AutoplayPlanner.Action.StartRadio -> {
                lastLoggedReason = null
                AppLog.i(TAG, "queue running low ($trigger): starting radio of ${action.seedVideoId}")
                launchFetch(action.requestId) { innerTube.radio(action.seedVideoId) }
            }
            is AutoplayPlanner.Action.ContinueRadio -> {
                lastLoggedReason = null
                AppLog.i(TAG, "queue running low ($trigger): continuing radio of ${action.seedVideoId}")
                launchFetch(action.requestId) { innerTube.radioContinuation(action.continuation) }
            }
        }
    }

    private fun onIdle(reason: AutoplayPlanner.Reason) {
        if (reason == AutoplayPlanner.Reason.BACKOFF) {
            // Without a timer nothing may trigger again while the last song plays; a few timed
            // attempts, then only player events and the network coming back.
            val retryAt = planner.retryAt
            if (retryAt != null && planner.failuresInARow < MAX_TIMED_RETRIES) {
                handler.removeCallbacks(backoffRunnable)
                handler.postDelayed(backoffRunnable, (retryAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L) + 50L)
            }
        }
        if (reason != lastLoggedReason && reason in LOGGED_REASONS) {
            AppLog.i(TAG, "not extending the queue: ${reason.name.lowercase()}")
        }
        lastLoggedReason = reason
    }

    private fun launchFetch(requestId: Long, request: suspend () -> RadioPage) {
        fetch?.cancel()
        fetch = scope.launch {
            val started = SystemClock.elapsedRealtime()
            val page = try {
                withContext(Dispatchers.IO) { request() }
            } catch (e: CancellationException) {
                planner.onCancelled(requestId)
                throw e
            } catch (e: Exception) {
                val offline = RecoveryPolicy.classify(0, e).kind == RecoveryPolicy.Kind.NETWORK &&
                    !network.hasValidatedNetwork()
                val outcome = planner.onFailure(requestId, offline)
                if (outcome is AutoplayPlanner.Outcome.Failed) {
                    AppLog.w(
                        TAG,
                        "radio request failed (${outcome.failuresInARow} in a row${if (offline) ", no network" else ""}), " +
                            "next try in ${AutoplayPlanner.FAILURE_BACKOFF_MS / 1000} s at the earliest: " +
                            "${e.javaClass.simpleName}: ${e.message}",
                    )
                    if (outcome.fillFromDownloads) fillFromDownloads(requestId)
                }
                evaluate("after failure")
                return@launch
            }
            when (val outcome = planner.onPage(requestId, page, queue())) {
                is AutoplayPlanner.Outcome.Discarded -> AppLog.i(TAG, "radio page discarded: ${outcome.why}")
                is AutoplayPlanner.Outcome.Append -> append(outcome, SystemClock.elapsedRealtime() - started)
                is AutoplayPlanner.Outcome.Failed, is AutoplayPlanner.Outcome.AppendOffline -> Unit
            }
            evaluate("after page")
        }
    }

    /** No network for the radio: extend the queue with downloaded songs instead (once per failure). */
    private suspend fun fillFromDownloads(requestId: Long) {
        val downloaded = try {
            withContext(Dispatchers.IO) { downloadedSongs() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "could not read the downloaded songs", e)
            emptyList()
        }
        when (val outcome = planner.onDownloadedSongs(requestId, downloaded, queue(), Random.Default)) {
            is AutoplayPlanner.Outcome.AppendOffline -> {
                AppLog.i(TAG, "no network: adding ${outcome.songs.size} of ${outcome.available} downloaded songs not in the queue")
                appendSongs(outcome.songs)
            }
            is AutoplayPlanner.Outcome.Discarded -> AppLog.i(TAG, "no network: not adding downloaded songs (${outcome.why})")
            else -> Unit
        }
    }

    private fun append(outcome: AutoplayPlanner.Outcome.Append, elapsedMs: Long) {
        AppLog.i(
            TAG,
            "radio page: ${outcome.fetched} songs, ${outcome.songs.size} new, " +
                (if (outcome.hasMore) "more available" else "no continuation") +
                (if (outcome.exhausted) ", radio exhausted for this queue" else "") + " ($elapsedMs ms)",
        )
        appendSongs(outcome.songs)
    }

    private fun appendSongs(songs: List<Song>) {
        if (songs.isEmpty()) return
        val waiting = isWaitingForSongs()
        val firstNew = player.mediaItemCount
        player.addMediaItems(songs.map { it.toMediaItem() })
        if (waiting && player.playbackState in WAITING_STATES) {
            AppLog.i(TAG, "queue had run out: continuing with ${songs.first().videoId}")
            player.seekToDefaultPosition(firstNew)
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
        }
    }

    /** At the end of the queue (or stuck on its failed last song) while meant to play. */
    private fun isWaitingForSongs(): Boolean {
        val count = player.mediaItemCount
        if (count == 0 || !player.playWhenReady || player.currentMediaItemIndex != count - 1) return false
        return when (player.playbackState) {
            Player.STATE_ENDED -> true
            Player.STATE_IDLE -> player.playerError != null &&
                recovery.currentErrorKind == RecoveryPolicy.Kind.SONG && !recovery.gaveUp
            else -> false
        }
    }

    private companion object {
        const val TAG = "autoplay"
        const val MAX_TIMED_RETRIES = 3
        val WAITING_STATES = setOf(Player.STATE_ENDED, Player.STATE_IDLE)
        val LOGGED_REASONS = setOf(AutoplayPlanner.Reason.EXHAUSTED, AutoplayPlanner.Reason.BACKOFF)
    }
}
