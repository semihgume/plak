package app.plak.innertube

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

/**
 * End-to-end check of everything playback depends on, in the order it is used: visitor data,
 * search, audio resolution, then one bounded range at the start and one at the end of the
 * resolved file. A client whose URLs only serve the first minute or so of audio (the known
 * failure mode of a bad playback identity) passes the first range and fails the last.
 *
 * Steps never throw; each one becomes a [Result]. The range steps are skipped when resolution
 * failed. Every result is also emitted to [events].
 */
class SelfTest internal constructor(
    private val probe: Probe,
    private val events: EventSink = EventSink.NONE,
    private val ioContext: CoroutineContext = Dispatchers.IO,
    private val nanoTime: () -> Long = System::nanoTime,
) {
    /** The operations the test exercises; the real one is wired in [InnerTube]. */
    internal interface Probe {
        suspend fun visitorData(): String
        suspend fun search(query: String): List<Song>
        /** Resolves [videoId] in [quality] bypassing the cache. */
        suspend fun resolveFresh(videoId: String, quality: AudioQuality): AudioStream
        suspend fun fetchRange(stream: AudioStream, first: Long, last: Long): RangeResult
    }

    enum class Step(val title: String) {
        VISITOR_DATA("Visitor data"),
        SEARCH("Search"),
        RESOLVE("Resolve audio"),
        RANGE_START("First range"),
        RANGE_END("Last range"),
    }

    enum class Outcome { PASSED, FAILED, SKIPPED }

    data class Result(val step: Step, val outcome: Outcome, val durationMs: Long, val detail: String)

    /** Raised inside a step when its answer arrived but is wrong. */
    private class CheckFailed(message: String) : Exception(message)

    /** Runs every step, resolving the audio in [quality]. */
    suspend fun run(quality: AudioQuality = AudioQuality.HIGH, onStep: (Result) -> Unit = {}): List<Result> {
        val results = mutableListOf<Result>()
        fun record(result: Result) {
            results += result
            val level = when (result.outcome) {
                Outcome.PASSED -> LogLevel.INFO
                Outcome.FAILED -> LogLevel.ERROR
                Outcome.SKIPPED -> LogLevel.WARN
            }
            events.log(
                level, TAG,
                "${result.step.title}: ${result.outcome.name.lowercase()} in ${result.durationMs} ms — ${result.detail}",
            )
            onStep(result)
        }

        events.log(LogLevel.INFO, TAG, "started")
        record(step(Step.VISITOR_DATA) {
            val token = probe.visitorData()
            "token received (${token.length} characters)"
        })
        record(step(Step.SEARCH) {
            val songs = probe.search(SEARCH_QUERY)
            if (songs.isEmpty()) throw CheckFailed("no songs returned")
            "${songs.size} songs"
        })
        var stream: AudioStream? = null
        record(step(Step.RESOLVE) {
            val s = probe.resolveFresh(VIDEO_ID, quality)
            stream = s
            "${s.clientName} itag ${s.itag} ${s.mimeType}, ${s.bitrate / 1000} kbps, " +
                "${s.contentLength} bytes, ${quality.label} quality, host ${Redaction.host(s.url)}"
        })
        val resolved = stream
        if (resolved == null) {
            record(Result(Step.RANGE_START, Outcome.SKIPPED, 0, "no stream to download"))
            record(Result(Step.RANGE_END, Outcome.SKIPPED, 0, "no stream to download"))
        } else {
            val size = minOf(RANGE_BYTES, resolved.contentLength)
            record(step(Step.RANGE_START) { checkRange(resolved, 0, size - 1) })
            record(step(Step.RANGE_END) {
                checkRange(resolved, resolved.contentLength - size, resolved.contentLength - 1)
            })
        }
        val failed = results.count { it.outcome != Outcome.PASSED }
        events.log(
            if (failed == 0) LogLevel.INFO else LogLevel.ERROR, TAG,
            if (failed == 0) "all ${results.size} steps passed" else "$failed of ${results.size} steps did not pass",
        )
        return results
    }

    private suspend fun checkRange(stream: AudioStream, first: Long, last: Long): String {
        val expected = last - first + 1
        val result = withContext(ioContext) { probe.fetchRange(stream, first, last) }
        val what = "bytes $first-$last of ${stream.contentLength}: HTTP ${result.httpCode}"
        if (result.httpCode != 206) throw CheckFailed(what)
        if (result.bytesRead != expected) throw CheckFailed("$what, got ${result.bytesRead} of $expected bytes")
        return "$what, $expected bytes"
    }

    private suspend fun step(step: Step, body: suspend () -> String): Result {
        val started = nanoTime()
        fun ms() = (nanoTime() - started) / 1_000_000
        return try {
            Result(step, Outcome.PASSED, 0, body()).copy(durationMs = ms())
        } catch (e: CancellationException) {
            throw e
        } catch (e: CheckFailed) {
            Result(step, Outcome.FAILED, ms(), Redaction.scrub(e.message.orEmpty()))
        } catch (e: Exception) {
            Result(step, Outcome.FAILED, ms(), describe(e))
        }
    }

    companion object {
        private const val TAG = "selftest"

        /** Fixed, so nothing the user typed is involved. */
        const val SEARCH_QUERY = "daft punk get lucky"

        /**
         * A long-lived, widely known music video (Rick Astley, "Never Gonna Give You Up").
         * Resolved and fully ranged successfully on 2026-11-21.
         */
        const val VIDEO_ID = "dQw4w9WgXcQ"

        /** Size of each downloaded range. */
        const val RANGE_BYTES = 64L * 1024
    }
}
