package app.plak.playback

import androidx.media3.common.PlaybackException
import app.plak.innertube.NetworkException
import app.plak.innertube.NoStreamException
import app.plak.innertube.UnplayableException
import app.plak.playback.cache.StreamChangedException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * What to do when playback fails. Pure logic; the caller carries out the [Decision]s. Not
 * thread-safe; use it from one thread.
 *
 * - A song that cannot be played is skipped while the user wants to play, but after
 *   [maxFailedSongs] failed songs in a row (no successful playback in between) playback stops:
 *   the breakage is probably not about one song.
 * - A network failure does not skip while there is hope. While the user wants to play, the same
 *   song is prepared again after each delay in [retryDelaysMs] (then every [repeatDelayMs]) or as
 *   soon as the network is back, whichever comes first. Retrying ends when the next retry would
 *   start more than [giveUpAfterMs] after the first failure.
 * - Offline: when a network failure comes after at least one retry, the phone has no validated
 *   network and one of the next [OFFLINE_LOOKAHEAD] songs is fully cached ([OfflineView]),
 *   playback moves on to the nearest such song instead of waiting.
 * - A changed stream ([app.plak.playback.cache.StreamChangedException]) is retried like a
 *   network failure: preparing the song again starts it over on one file.
 * - Successful playback resets everything; a change of intent (pause, stop, new queue) cancels
 *   pending retries.
 */
class RecoveryPolicy(
    private val clock: () -> Long,
    private val maxFailedSongs: Int = MAX_FAILED_SONGS,
    private val retryDelaysMs: List<Long> = RETRY_DELAYS_MS,
    private val repeatDelayMs: Long = REPEAT_DELAY_MS,
    private val giveUpAfterMs: Long = GIVE_UP_AFTER_MS,
) {
    enum class Kind {
        /** Something about this song: skip it. */
        SONG,

        /** The connection: wait and try the same song again. */
        NETWORK,
    }

    data class Classification(val kind: Kind, val label: String)

    sealed interface Decision {
        /** Move to the next song and prepare it. */
        data class SkipToNext(val failedSongsInARow: Int) : Decision

        /** Prepare the same song again after [delayMs] or when the network is back. */
        data class RetryLater(val delayMs: Long, val attempt: Int) : Decision

        /** Leave the error in place; the user (or new songs arriving) decides what happens next. */
        data class Stay(val why: String) : Decision

        /** Stop trying: pause and leave the error in place. */
        data class GiveUp(val why: String) : Decision

        /** No network, but the song at [index] (in the queue) plays without one: go there. */
        data class SkipToOffline(val index: Int) : Decision
    }

    /** What the caller can tell about playing on without a network; asked only when it matters. */
    interface OfflineView {
        fun hasValidatedNetwork(): Boolean

        /** Queue index of the nearest of the next [OFFLINE_LOOKAHEAD] songs that is fully cached, or null. */
        fun nearestOfflineIndex(): Int?
    }

    private var failedSongs = 0
    private var networkFailingSince: Long? = null
    private var networkAttempts = 0

    /** A network retry is pending (waiting for its timer or for the network). */
    var isWaitingToRetry: Boolean = false
        private set

    fun onError(kind: Kind, playWhenReady: Boolean, hasNext: Boolean, offline: OfflineView? = null): Decision =
        when (kind) {
            Kind.SONG -> onSongError(playWhenReady, hasNext)
            Kind.NETWORK -> onNetworkError(playWhenReady, offline)
        }

    private fun onSongError(playWhenReady: Boolean, hasNext: Boolean): Decision {
        clearNetwork()
        failedSongs++
        return when {
            failedSongs >= maxFailedSongs -> Decision.GiveUp("$failedSongs songs in a row failed")
            !playWhenReady -> Decision.Stay("paused")
            !hasNext -> Decision.Stay("no next song")
            else -> Decision.SkipToNext(failedSongs)
        }
    }

    private fun onNetworkError(playWhenReady: Boolean, offline: OfflineView?): Decision {
        if (!playWhenReady) {
            clearNetwork()
            return Decision.Stay("paused")
        }
        // The first retry is always made: a single failure is often a hiccup, not an outage.
        if (networkAttempts >= 1 && offline != null && !offline.hasValidatedNetwork()) {
            offline.nearestOfflineIndex()?.let { index ->
                clearNetwork()
                return Decision.SkipToOffline(index)
            }
        }
        val now = clock()
        val since = networkFailingSince ?: now.also {
            networkFailingSince = it
            networkAttempts = 0
        }
        val delay = retryDelaysMs.getOrElse(networkAttempts) { repeatDelayMs }
        val elapsed = now - since
        if (elapsed + delay > giveUpAfterMs) {
            clearNetwork()
            return Decision.GiveUp("network failing for ${elapsed / 1000} s")
        }
        networkAttempts++
        isWaitingToRetry = true
        return Decision.RetryLater(delay, networkAttempts)
    }

    /**
     * The retry timer fired or the network came back. Returns true if the song should be
     * prepared again now; a pending retry is consumed, so a second trigger does nothing.
     */
    fun takeRetry(): Boolean {
        if (!isWaitingToRetry) return false
        isWaitingToRetry = false
        return true
    }

    /** Audio is playing: whatever was wrong is fixed. */
    fun onPlaying() {
        failedSongs = 0
        clearNetwork()
    }

    /** The user paused, stopped or replaced the queue: pending retries no longer apply. */
    fun onIntentChanged() {
        failedSongs = 0
        clearNetwork()
    }

    private fun clearNetwork() {
        networkFailingSince = null
        networkAttempts = 0
        isWaitingToRetry = false
    }

    companion object {
        const val MAX_FAILED_SONGS = 3
        val RETRY_DELAYS_MS = listOf(3_000L, 10_000L, 30_000L)
        const val REPEAT_DELAY_MS = 60_000L
        const val GIVE_UP_AFTER_MS = 10 * 60_000L

        /** How many songs ahead an offline-playable song is looked for. */
        const val OFFLINE_LOOKAHEAD = 10

        private val NETWORK_ERROR_CODES = setOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
        )

        /**
         * Sorts a playback failure by its error code and cause chain. A refusal from YouTube
         * ([UnplayableException], [NoStreamException]) is about the song even if the network
         * was involved; any other failure that is not clearly the network (bad HTTP status,
         * parse or decoder errors) is treated as a song failure too, so the skip limit bounds it.
         */
        fun classify(errorCode: Int, error: Throwable?): Classification {
            val chain = causeChain(error)
            return when {
                chain.any { it is UnplayableException } -> Classification(Kind.SONG, "unplayable")
                chain.any { it is NoStreamException } -> Classification(Kind.SONG, "no stream")
                chain.any { it is StreamChangedException } -> Classification(Kind.NETWORK, "stream changed")
                chain.any { it is NetworkException } -> Classification(Kind.NETWORK, "network (resolve)")
                errorCode in NETWORK_ERROR_CODES -> Classification(Kind.NETWORK, "network")
                chain.any { it.isTransportFailure() } -> Classification(Kind.NETWORK, "network (transport)")
                else -> Classification(Kind.SONG, "other")
            }
        }

        /** YouTube refused the song: retrying the same request will not help. */
        fun isRefusal(error: Throwable?): Boolean =
            causeChain(error).any { it is UnplayableException || it is NoStreamException }

        /**
         * The song's bytes changed files mid-read: retrying the load would hit the same wall,
         * only preparing the song again helps.
         */
        fun isStreamChange(error: Throwable?): Boolean = causeChain(error).any { it is StreamChangedException }

        private fun Throwable.isTransportFailure() =
            this is UnknownHostException || this is ConnectException || this is NoRouteToHostException ||
                this is SocketTimeoutException || this is SocketException || this is SSLException

        private fun causeChain(error: Throwable?): List<Throwable> {
            val seen = LinkedHashSet<Throwable>()
            var current = error
            while (current != null && seen.size < 16 && seen.add(current)) current = current.cause
            return seen.toList()
        }
    }
}
