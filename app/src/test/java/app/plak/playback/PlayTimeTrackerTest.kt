package app.plak.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayTimeTrackerTest {
    private val tracker = PlayTimeTracker(thresholdMs = 30_000)

    @Test
    fun `reports once after 30 seconds of listening`() {
        tracker.begin(now = 0, playing = true)
        assertEquals(30_000L, tracker.msUntilThreshold(0))
        assertFalse(tracker.poll(29_999))
        assertTrue(tracker.poll(30_000))
        assertFalse(tracker.poll(60_000))
        assertFalse(tracker.finish(200_000))
        assertNull(tracker.msUntilThreshold(60_000))
    }

    @Test
    fun `paused time does not count`() {
        tracker.begin(now = 0, playing = true)
        tracker.setPlaying(false, 20_000)
        assertNull(tracker.msUntilThreshold(25_000))
        assertFalse(tracker.poll(100_000))
        tracker.setPlaying(true, 100_000)
        assertEquals(10_000L, tracker.msUntilThreshold(100_000))
        assertFalse(tracker.poll(109_999))
        assertTrue(tracker.poll(110_000))
    }

    @Test
    fun `a short song that finished is reported`() {
        tracker.begin(now = 0, playing = true)
        assertTrue(tracker.finish(12_000))
        assertFalse(tracker.poll(40_000))
    }

    @Test
    fun `a song skipped before 30 seconds is not reported`() {
        tracker.begin(now = 0, playing = true)
        tracker.begin(now = 10_000, playing = true) // next song
        assertFalse(tracker.poll(39_999))
        assertTrue(tracker.poll(40_000))
    }

    @Test
    fun `finished without being heard is not reported`() {
        tracker.begin(now = 0, playing = false)
        assertFalse(tracker.finish(5_000))
    }

    @Test
    fun `each playthrough is reported, also of the same song`() {
        tracker.begin(now = 0, playing = true)
        assertTrue(tracker.finish(20_000))
        tracker.begin(now = 20_000, playing = true)
        assertTrue(tracker.poll(50_000))
    }

    @Test
    fun `cleared tracker reports nothing`() {
        tracker.begin(now = 0, playing = true)
        tracker.clear()
        assertFalse(tracker.poll(60_000))
        assertFalse(tracker.finish(60_000))
    }
}
