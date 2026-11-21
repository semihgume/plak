package app.plak.playback

import app.plak.innertube.AudioStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class ResolvedStreamsTest {
    private fun stream(videoId: String, itag: Int = 251, loudnessDb: Double? = 1.0) = AudioStream(
        videoId = videoId, url = "https://cdn.example/$videoId/$itag", mimeType = "audio/webm",
        itag = itag, bitrate = 1, contentLength = 1, durationMs = null, expiresAtEpochMs = 0,
        userAgent = "ua", clientName = "VISIONOS", maxRangeBytes = 1, loudnessDb = loudnessDb,
    )

    @Test
    fun `latest stream per video wins`() {
        val registry = ResolvedStreams()
        registry.record(stream("a", itag = 251))
        registry.record(stream("b"))
        registry.record(stream("a", itag = 140))
        assertEquals(140, registry["a"]?.itag)
        assertEquals(setOf("a", "b"), registry.streams.value.keys)
        assertNull(registry["c"])
    }

    @Test
    fun `equal stream does not replace the map`() {
        val registry = ResolvedStreams()
        registry.record(stream("a"))
        val before = registry.streams.value
        registry.record(stream("a"))
        assertSame(before, registry.streams.value)
    }

    @Test
    fun `oldest entries are dropped beyond capacity`() {
        val registry = ResolvedStreams(capacity = 2)
        registry.record(stream("a"))
        registry.record(stream("b"))
        registry.record(stream("a", itag = 140)) // re-recording makes "a" the newest
        registry.record(stream("c"))
        assertEquals(listOf("a", "c"), registry.streams.value.keys.toList())
    }
}
