package app.plak.innertube

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelfTestTest {

    private val song = Song("abcdefghijk", "t", "a", null, null, null)

    private fun stream(length: Long = 3_000_000) = AudioStream(
        videoId = SelfTest.VIDEO_ID,
        url = "https://rr1---sn-abc.googlevideo.com/videoplayback?ip=203.0.113.7&expire=1",
        mimeType = "audio/webm; codecs=\"opus\"",
        itag = 251,
        bitrate = 136_000,
        contentLength = length,
        durationMs = 212_000,
        expiresAtEpochMs = 0,
        userAgent = "ua",
        clientName = "VISIONOS",
        maxRangeBytes = 1024 * 1024,
    )

    private open class FakeProbe(
        val resolved: AudioStream?,
        val songs: List<Song>,
    ) : SelfTest.Probe {
        val ranges = mutableListOf<LongRange>()
        val qualities = mutableListOf<AudioQuality>()
        override suspend fun visitorData() = "CgtabcdefghijklmnopqrstuvwxyzAB"
        override suspend fun search(query: String) = songs
        override suspend fun resolveFresh(videoId: String, quality: AudioQuality): AudioStream {
            qualities += quality
            return resolved ?: throw UnplayableException("LOGIN_REQUIRED", "Sign in to confirm")
        }
        override suspend fun fetchRange(stream: AudioStream, first: Long, last: Long): RangeResult {
            ranges += first..last
            return answer(first, last)
        }
        open fun answer(first: Long, last: Long) = RangeResult(206, last - first + 1)
    }

    private class Recorder : EventSink {
        val lines = mutableListOf<String>()
        override fun log(level: LogLevel, tag: String, message: String) {
            lines += "${level.letter} $tag $message"
        }
    }

    private fun selfTest(probe: SelfTest.Probe, events: EventSink = EventSink.NONE): SelfTest {
        var t = 0L
        return SelfTest(probe, events, Dispatchers.Unconfined, nanoTime = { t += 5_000_000; t })
    }

    @Test
    fun `all steps pass and the ranges cover start and end`() = runTest {
        val probe = FakeProbe(stream(), listOf(song))
        val seen = mutableListOf<SelfTest.Result>()
        val results = selfTest(probe).run { seen += it }
        assertEquals(SelfTest.Step.entries.toList(), results.map { it.step })
        assertTrue(results.all { it.outcome == SelfTest.Outcome.PASSED })
        assertEquals(results, seen)
        assertEquals(listOf(0L..65_535L, (3_000_000L - 65_536)..2_999_999L), probe.ranges)
        assertEquals(5L, results.first().durationMs)
    }

    @Test
    fun `resolves in the quality asked for and names it`() = runTest {
        val probe = FakeProbe(stream(), listOf(song))
        assertTrue(selfTest(probe).run()[2].detail.contains("high quality"))
        val low = selfTest(probe).run(AudioQuality.LOW)[2]
        assertEquals(listOf(AudioQuality.HIGH, AudioQuality.LOW), probe.qualities)
        assertTrue(low.detail, low.detail.contains("low quality"))
    }

    @Test
    fun `a stream that stops serving after the start fails only the last range`() = runTest {
        val probe = object : FakeProbe(stream(), listOf(song)) {
            override fun answer(first: Long, last: Long) =
                if (first == 0L) RangeResult(206, last - first + 1) else RangeResult(403, 0)
        }
        val results = selfTest(probe).run()
        assertEquals(SelfTest.Outcome.PASSED, results[3].outcome)
        assertEquals(SelfTest.Outcome.FAILED, results[4].outcome)
        assertTrue(results[4].detail, results[4].detail.contains("HTTP 403"))
    }

    @Test
    fun `short body fails the range`() = runTest {
        val probe = object : FakeProbe(stream(), listOf(song)) {
            override fun answer(first: Long, last: Long) = RangeResult(206, 100)
        }
        val result = selfTest(probe).run()[3]
        assertEquals(SelfTest.Outcome.FAILED, result.outcome)
        assertTrue(result.detail, result.detail.contains("got 100 of 65536 bytes"))
    }

    @Test
    fun `small files are ranged whole`() = runTest {
        val probe = FakeProbe(stream(length = 1000), listOf(song))
        selfTest(probe).run()
        assertEquals(listOf(0L..999L, 0L..999L), probe.ranges)
    }

    @Test
    fun `failed resolution skips the ranges and keeps the reason`() = runTest {
        val probe = FakeProbe(null, listOf(song))
        val results = selfTest(probe).run()
        assertEquals(SelfTest.Outcome.FAILED, results[2].outcome)
        assertTrue(results[2].detail, results[2].detail.contains("LOGIN_REQUIRED"))
        assertEquals(SelfTest.Outcome.SKIPPED, results[3].outcome)
        assertEquals(SelfTest.Outcome.SKIPPED, results[4].outcome)
        assertTrue(probe.ranges.isEmpty())
    }

    @Test
    fun `empty search fails that step only`() = runTest {
        val results = selfTest(FakeProbe(stream(), emptyList())).run()
        assertEquals(SelfTest.Outcome.FAILED, results[1].outcome)
        assertEquals(SelfTest.Outcome.PASSED, results[2].outcome)
    }

    @Test
    fun `events carry no url, token or ip`() = runTest {
        val recorder = Recorder()
        val results = selfTest(FakeProbe(stream(), listOf(song)), recorder).run()
        val all = recorder.lines.joinToString("\n") + results.joinToString("\n") { it.detail }
        assertFalse(all, all.contains("videoplayback"))
        assertFalse(all, all.contains("203.0.113.7"))
        assertFalse(all, all.contains("Cgtabc"))
        assertTrue(all, all.contains("*.googlevideo.com"))
        assertTrue(recorder.lines.last(), recorder.lines.last().contains("all 5 steps passed"))
    }
}
