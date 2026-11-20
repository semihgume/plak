package app.plak.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ByteRangesTest {
    private val mib = 1024L * 1024
    private val unset = ByteRanges.LENGTH_UNSET

    /** Walks a whole read the way the data source does and returns the Range headers. */
    private fun plan(position: Long, length: Long, contentLength: Long, max: Long): List<String> {
        var pos = position
        var remaining = ByteRanges.remaining(position, length, contentLength)
        val headers = mutableListOf<String>()
        while (remaining > 0) {
            val range = ByteRanges.nextRange(pos, remaining, max)
            headers += ByteRanges.header(range)
            val size = range.last - range.first + 1
            pos += size
            remaining -= size
        }
        return headers
    }

    @Test
    fun `open ended read from zero covers the file`() {
        assertEquals(3_000_000L, ByteRanges.remaining(0, unset, 3_000_000))
        assertEquals(
            listOf("bytes=0-1048575", "bytes=1048576-2097151", "bytes=2097152-2999999"),
            plan(0, unset, 3_000_000, mib),
        )
    }

    @Test
    fun `start offset after a seek`() {
        assertEquals(1_000_000L, ByteRanges.remaining(2_000_000, unset, 3_000_000))
        assertEquals(listOf("bytes=2000000-2999999"), plan(2_000_000, unset, 3_000_000, mib))
    }

    @Test
    fun `bounded dataSpec length is honoured`() {
        assertEquals(100L, ByteRanges.remaining(500, 100, 3_000_000))
        assertEquals(listOf("bytes=500-599"), plan(500, 100, 3_000_000, mib))
    }

    @Test
    fun `bounded length never reaches past the file`() {
        assertEquals(50L, ByteRanges.remaining(950, 100, 1000))
    }

    @Test
    fun `last chunk is short and android vr sized chunks stay within limit`() {
        val chunk = 512L * 1024
        val headers = plan(0, unset, chunk * 2 + 10, chunk)
        assertEquals(listOf("bytes=0-524287", "bytes=524288-1048575", "bytes=1048576-1048585"), headers)
    }

    @Test
    fun `position at end leaves nothing`() {
        assertEquals(0L, ByteRanges.remaining(1000, unset, 1000))
        assertEquals(emptyList<String>(), plan(1000, unset, 1000, mib))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `position past end is rejected`() {
        ByteRanges.remaining(1001, unset, 1000)
    }

    @Test
    fun `content range start parsing`() {
        assertEquals(1048576L, ByteRanges.contentRangeStart("bytes 1048576-2097151/6214234"))
        assertNull(ByteRanges.contentRangeStart(null))
        assertNull(ByteRanges.contentRangeStart("garbage"))
    }
}
