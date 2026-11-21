package app.plak.playback

import app.plak.innertube.RadioPage
import app.plak.innertube.Song
import kotlin.random.Random

/**
 * Decides when and how to extend the queue with similar songs ("autoplay"). Pure logic: the
 * caller describes the queue with plain values, carries out the returned [Action] (a radio
 * request) and hands the result back. Not thread-safe; use it from one thread.
 *
 * Rules:
 * - Extend only when fewer than [lowWaterMark] songs remain after the current one, autoplay is
 *   enabled, repeat is off and the queue is [Queue.active] (a restored, never-started queue is
 *   not, so it does not touch the network).
 * - Continue the radio of this queue if it has a continuation; otherwise start a radio seeded by
 *   the last song of the queue.
 * - Append only songs not already in the queue, and never the seed.
 * - One request at a time; a result for a replaced queue (another [Queue.generation]) is dropped.
 * - A radio that brings nothing new and has no continuation (or brought nothing new
 *   [maxEmptyPages] times in a row) ends autoplay for this queue until its songs change.
 * - After a failed request, wait [failureBackoffMs] before the next one.
 * - A request that failed for lack of a network may be followed by one offline fill: up to
 *   [maxOfflineSongs] downloaded songs not yet in the queue, shuffled ([onDownloadedSongs]).
 *   Each failed request allows one fill at most; the radio resumes once the network is back.
 */
class AutoplayPlanner(
    private val clock: () -> Long,
    private val lowWaterMark: Int = LOW_WATER_MARK,
    private val failureBackoffMs: Long = FAILURE_BACKOFF_MS,
    private val maxEmptyPages: Int = MAX_EMPTY_PAGES,
    private val maxContinuationFailures: Int = MAX_CONTINUATION_FAILURES,
    private val maxOfflineSongs: Int = MAX_OFFLINE_SONGS,
) {
    /** The queue as the player has it now. */
    data class Queue(
        /** Changes whenever the queue is replaced (not when it is edited or extended). */
        val generation: Long,
        val videoIds: List<String>,
        val currentIndex: Int,
        val repeatOff: Boolean,
        val enabled: Boolean,
        /** Playing, or meant to play, or at least prepared. */
        val active: Boolean,
    )

    sealed interface Action {
        /** Nothing to do now; [reason] is for the log. */
        data class None(val reason: Reason) : Action

        /** Fetch the first radio page of [seedVideoId]. */
        data class StartRadio(val requestId: Long, val seedVideoId: String) : Action

        /** Fetch the next page of the radio of [seedVideoId]. */
        data class ContinueRadio(val requestId: Long, val seedVideoId: String, val continuation: String) : Action
    }

    enum class Reason { DISABLED, REPEAT_ON, EMPTY, INACTIVE, ENOUGH_SONGS, IN_FLIGHT, EXHAUSTED, BACKOFF }

    sealed interface Outcome {
        /** The result belongs to a request that no longer matters. */
        data class Discarded(val why: String) : Outcome

        /**
         * Append [songs] (possibly none). [exhausted] means autoplay stops for this queue;
         * [hasMore] means the radio can be continued.
         */
        data class Append(
            val songs: List<Song>,
            val fetched: Int,
            val hasMore: Boolean,
            val exhausted: Boolean,
        ) : Outcome

        /**
         * The request failed; nothing is fetched before [retryAt]. [fillFromDownloads]: there is
         * no network, so ask for the downloaded songs and hand them to [onDownloadedSongs].
         */
        data class Failed(val retryAt: Long, val failuresInARow: Int, val fillFromDownloads: Boolean = false) : Outcome

        /** Append [songs], picked from [available] downloaded songs, while offline. */
        data class AppendOffline(val songs: List<Song>, val available: Int) : Outcome
    }

    private data class Request(
        val id: Long,
        val generation: Long,
        val seedVideoId: String,
        val continuation: String?,
    )

    private data class Radio(
        val generation: Long,
        val seedVideoId: String,
        val continuation: String?,
        val emptyPagesInARow: Int,
        val continuationFailures: Int,
    )

    private data class Exhausted(val generation: Long, val videoIds: List<String>)

    private data class OfflineFill(val requestId: Long, val generation: Long)

    private var nextRequestId = 1L
    private var inFlight: Request? = null
    private var offlineFill: OfflineFill? = null
    private var radio: Radio? = null
    private var exhausted: Exhausted? = null
    private var failedAt: Long? = null

    /** Failed requests since the last successful one. */
    var failuresInARow: Int = 0
        private set

    /** When the current backoff ends, or null if there is none. */
    val retryAt: Long? get() = failedAt?.let { it + failureBackoffMs }

    fun evaluate(queue: Queue): Action {
        inFlight?.let { request ->
            if (request.generation == queue.generation) return Action.None(Reason.IN_FLIGHT)
            // The queue was replaced while the request ran; its result will be discarded.
            inFlight = null
        }
        if (!queue.enabled) return Action.None(Reason.DISABLED)
        if (!queue.repeatOff) return Action.None(Reason.REPEAT_ON)
        if (queue.videoIds.isEmpty() || queue.currentIndex !in queue.videoIds.indices) {
            return Action.None(Reason.EMPTY)
        }
        if (!queue.active) return Action.None(Reason.INACTIVE)
        val remaining = queue.videoIds.size - 1 - queue.currentIndex
        if (remaining >= lowWaterMark) return Action.None(Reason.ENOUGH_SONGS)
        exhausted?.let {
            if (it.generation == queue.generation && it.videoIds == queue.videoIds) return Action.None(Reason.EXHAUSTED)
        }
        retryAt?.let { if (clock() < it) return Action.None(Reason.BACKOFF) }

        val current = radio?.takeIf { it.generation == queue.generation && it.continuation != null }
        val request = if (current != null) {
            Request(nextRequestId++, queue.generation, current.seedVideoId, current.continuation)
        } else {
            Request(nextRequestId++, queue.generation, queue.videoIds.last(), null)
        }
        inFlight = request
        return if (request.continuation != null) {
            Action.ContinueRadio(request.id, request.seedVideoId, request.continuation)
        } else {
            Action.StartRadio(request.id, request.seedVideoId)
        }
    }

    /** [page] arrived for [requestId]; [queue] is the queue as it is now. */
    fun onPage(requestId: Long, page: RadioPage, queue: Queue): Outcome {
        val request = inFlight?.takeIf { it.id == requestId } ?: return Outcome.Discarded("superseded")
        inFlight = null
        if (request.generation != queue.generation) return Outcome.Discarded("queue replaced")
        if (!queue.enabled) return Outcome.Discarded("autoplay turned off")
        if (!queue.repeatOff) return Outcome.Discarded("repeat turned on")
        failedAt = null
        failuresInARow = 0
        offlineFill = null

        val present = queue.videoIds.toHashSet()
        val fresh = page.songs
            .filter { it.videoId != request.seedVideoId && it.videoId !in present }
            .distinctBy { it.videoId }
        val previousEmpty = if (request.continuation != null) {
            radio?.takeIf { it.generation == request.generation }?.emptyPagesInARow ?: 0
        } else {
            0
        }
        val emptyPages = if (fresh.isEmpty()) previousEmpty + 1 else 0
        val continuation = page.continuation?.takeIf { emptyPages < maxEmptyPages }
        radio = Radio(request.generation, request.seedVideoId, continuation, emptyPages, continuationFailures = 0)
        val isExhausted = fresh.isEmpty() && continuation == null
        exhausted = if (isExhausted) Exhausted(queue.generation, queue.videoIds) else null
        return Outcome.Append(fresh, fetched = page.songs.size, hasMore = continuation != null, exhausted = isExhausted)
    }

    /** The request [requestId] failed; [offline] means for lack of a (validated) network. */
    fun onFailure(requestId: Long, offline: Boolean = false): Outcome {
        val request = inFlight?.takeIf { it.id == requestId } ?: return Outcome.Discarded("superseded")
        inFlight = null
        val now = clock()
        failedAt = now
        failuresInARow++
        offlineFill = if (offline) OfflineFill(requestId, request.generation) else null
        if (request.continuation != null) {
            radio?.takeIf { it.generation == request.generation }?.let {
                val failures = it.continuationFailures + 1
                // A continuation token that keeps failing may have expired: start a new radio.
                radio = if (failures >= maxContinuationFailures) null else it.copy(continuationFailures = failures)
            }
        }
        return Outcome.Failed(now + failureBackoffMs, failuresInARow, fillFromDownloads = offline)
    }

    /**
     * The downloaded songs, asked for after the offline failure of [requestId]. Picks the songs
     * to append; a second call for the same failure (or one for a replaced queue, a queue that is
     * no longer low, or autoplay turned off) appends nothing.
     */
    fun onDownloadedSongs(requestId: Long, downloaded: List<Song>, queue: Queue, random: Random): Outcome {
        val fill = offlineFill?.takeIf { it.requestId == requestId } ?: return Outcome.Discarded("superseded")
        offlineFill = null
        if (fill.generation != queue.generation) return Outcome.Discarded("queue replaced")
        if (!queue.enabled) return Outcome.Discarded("autoplay turned off")
        if (!queue.repeatOff) return Outcome.Discarded("repeat turned on")
        if (queue.currentIndex !in queue.videoIds.indices) return Outcome.Discarded("queue empty")
        if (queue.videoIds.size - 1 - queue.currentIndex >= lowWaterMark) return Outcome.Discarded("enough songs")
        val present = queue.videoIds.toHashSet()
        val candidates = downloaded.filter { it.videoId !in present }.distinctBy { it.videoId }
        return Outcome.AppendOffline(candidates.shuffled(random).take(maxOfflineSongs), available = candidates.size)
    }

    /** Forgets an in-flight request that was cancelled before it produced a result. */
    fun onCancelled(requestId: Long) {
        if (inFlight?.id == requestId) inFlight = null
    }

    companion object {
        const val LOW_WATER_MARK = 3
        const val FAILURE_BACKOFF_MS = 15_000L
        const val MAX_EMPTY_PAGES = 3
        const val MAX_CONTINUATION_FAILURES = 2
        const val MAX_OFFLINE_SONGS = 10
    }
}

/**
 * Tells a replaced queue from an edited one. Each playlist entry has a uid that survives moves,
 * appends and removals of other entries; a queue whose uids share nothing with the previous
 * ones (or that went from empty to non-empty or back) is a new queue.
 */
class QueueIdentity {
    private var uids: Set<Any> = emptySet()

    /** Increases each time the queue is replaced. */
    var generation: Long = 0L
        private set

    /** Records the current entry uids; returns true if they make a new queue. Idempotent. */
    fun update(entryUids: List<Any>): Boolean {
        val next = entryUids.toHashSet()
        val replaced = when {
            next.isEmpty() -> uids.isNotEmpty()
            uids.isEmpty() -> true
            else -> uids.none { it in next }
        }
        uids = next
        if (replaced) generation++
        return replaced
    }
}
