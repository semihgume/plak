package app.plak.downloads

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import app.plak.playback.RecoveryPolicy

/**
 * What to do when a download fails. Pure; tested on the JVM.
 *
 * - A song the server refuses to play ([Failure.UNPLAYABLE]) fails at once: trying again would
 *   only ask the server the same question.
 * - A network failure while the phone has no working network is not counted: the download waits
 *   (Media3 holds it until its network requirement is met) and tries again after [offlineDelayMs].
 * - Anything else (a network failure on a working network, a server error, a changed file, a
 *   download that ended incomplete) is tried again after the next of [delaysMs], at most
 *   [maxAttempts] times; then the download stays failed until the user retries it.
 *
 * Each attempt runs on a fresh downloader, so an attempt after an integrity discard starts over
 * from byte 0 (see `AudioCaches.downloadDataSourceFactory`).
 */
class RetryPolicy(
    private val delaysMs: List<Long> = DELAYS_MS,
    private val maxAttempts: Int = MAX_ATTEMPTS,
    private val offlineDelayMs: Long = OFFLINE_DELAY_MS,
) {
    enum class Failure {
        /** The server refused the song (unplayable, no stream). */
        UNPLAYABLE,

        /** The file changed under the download; its bytes were discarded. */
        STREAM_CHANGED,

        /** No connection, a timeout, a broken transfer. */
        NETWORK,

        /** Anything else, including a finished download whose bytes are not all on disk. */
        OTHER,
    }

    sealed interface Decision {
        /** Try again after [delayMs]; [counted] says whether this failure used up an attempt. */
        data class RetryAfter(val delayMs: Long, val counted: Boolean) : Decision

        data class GiveUp(val why: String) : Decision
    }

    /** [failedAttempts] counts earlier counted failures of the same download, not this one. */
    fun decide(failure: Failure, failedAttempts: Int, networkAvailable: Boolean): Decision = when {
        failure == Failure.UNPLAYABLE -> Decision.GiveUp("the song cannot be played")
        failure == Failure.NETWORK && !networkAvailable -> Decision.RetryAfter(offlineDelayMs, counted = false)
        failedAttempts + 1 >= maxAttempts -> Decision.GiveUp("failed ${failedAttempts + 1} times")
        failure == Failure.STREAM_CHANGED -> Decision.RetryAfter(STREAM_CHANGED_DELAY_MS, counted = true)
        else -> Decision.RetryAfter(delaysMs[failedAttempts.coerceIn(0, delaysMs.lastIndex)], counted = true)
    }

    companion object {
        val DELAYS_MS = listOf(15_000L, 60_000L, 5 * 60_000L, 20 * 60_000L)

        /** The fifth counted failure is final: about 26 minutes after the first one at the earliest. */
        const val MAX_ATTEMPTS = 5
        const val OFFLINE_DELAY_MS = 5_000L
        const val STREAM_CHANGED_DELAY_MS = 2_000L

        /** Sorts a download's final exception into a [Failure]. */
        fun classify(error: Throwable?): Failure {
            if (RecoveryPolicy.isRefusal(error)) return Failure.UNPLAYABLE
            if (RecoveryPolicy.isStreamChange(error)) return Failure.STREAM_CHANGED
            val code = causes(error).filterIsInstance<DataSourceException>().firstOrNull()?.reason
                ?: PlaybackException.ERROR_CODE_UNSPECIFIED
            return when (RecoveryPolicy.classify(code, error).kind) {
                RecoveryPolicy.Kind.NETWORK -> Failure.NETWORK
                RecoveryPolicy.Kind.SONG -> Failure.OTHER
            }
        }

        /** "HttpDataSourceException < NetworkException: timeout" style summary, without URLs (the log scrubs them too). */
        fun describe(error: Throwable?): String {
            val chain = causes(error)
            if (chain.isEmpty()) return "unknown"
            val names = chain.joinToString(" < ") { it.javaClass.simpleName }
            val message = chain.lastOrNull { !it.message.isNullOrBlank() }?.message?.lineSequence()?.firstOrNull()?.take(160)
            return if (message == null) names else "$names: $message"
        }

        private fun causes(error: Throwable?): List<Throwable> {
            val seen = LinkedHashSet<Throwable>()
            var current = error
            while (current != null && seen.size < 16 && seen.add(current)) current = current.cause
            return seen.toList()
        }
    }
}
