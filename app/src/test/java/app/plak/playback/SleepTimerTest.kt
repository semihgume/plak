package app.plak.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepTimerTest {
    private fun timerAt(elapsedMs: Long) = SleepTimer { TimerMoment(wallMs = 0L, elapsedMs = elapsedMs, bootCount = 1) }

    @Test
    fun `starts off and a timer of minutes runs from now`() {
        val timer = timerAt(1_000L)
        assertEquals(SleepTimerState.Off, timer.state.value)
        timer.startMinutes(15)
        assertEquals(SleepTimerState.Until(1_000L + 15 * 60_000L), timer.state.value)
    }

    @Test
    fun `a new choice replaces the timer and cancel turns it off`() {
        val timer = timerAt(10L)
        timer.startMinutes(5)
        timer.startEndOfSong()
        assertEquals(SleepTimerState.EndOfSong, timer.state.value)
        timer.startMinutes(30)
        assertEquals(SleepTimerState.Until(10L + 30 * 60_000L), timer.state.value)
        timer.cancel()
        assertEquals(SleepTimerState.Off, timer.state.value)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `zero minutes is refused`() {
        timerAt(0L).startMinutes(0)
    }

    @Test
    fun `offers the agreed durations`() {
        assertEquals(listOf(5, 10, 15, 30, 45, 60), SleepTimer.MINUTE_CHOICES)
    }

    @Test
    fun `time left of a timer of minutes never goes below zero`() {
        val state = SleepTimerState.Until(deadlineMs = 100_000L)
        assertEquals(40_000L, SleepTimerPlan.remainingMs(state, now = 60_000L, positionMs = 0L, durationMs = null, speed = 1f))
        assertEquals(0L, SleepTimerPlan.remainingMs(state, now = 200_000L, positionMs = 0L, durationMs = null, speed = 1f))
    }

    @Test
    fun `time left to the end of the song follows position, length and speed`() {
        val end = SleepTimerState.EndOfSong
        assertEquals(60_000L, SleepTimerPlan.remainingMs(end, 0L, positionMs = 120_000L, durationMs = 180_000L, speed = 1f))
        assertEquals(30_000L, SleepTimerPlan.remainingMs(end, 0L, positionMs = 120_000L, durationMs = 180_000L, speed = 2f))
        assertEquals(120_000L, SleepTimerPlan.remainingMs(end, 0L, positionMs = 120_000L, durationMs = 180_000L, speed = 0.5f))
        assertEquals(0L, SleepTimerPlan.remainingMs(end, 0L, positionMs = 190_000L, durationMs = 180_000L, speed = 1f))
    }

    @Test
    fun `time left is unknown without a timer or a song length`() {
        assertNull(SleepTimerPlan.remainingMs(SleepTimerState.Off, 0L, 0L, 180_000L, 1f))
        assertNull(SleepTimerPlan.remainingMs(SleepTimerState.EndOfSong, 0L, 0L, null, 1f))
        assertNull(SleepTimerPlan.remainingMs(SleepTimerState.EndOfSong, 0L, 0L, 0L, 1f))
    }

    @Test
    fun `volume is full until the last ten seconds, then falls to silence`() {
        assertEquals(1f, SleepTimerPlan.fadeVolume(null))
        assertEquals(1f, SleepTimerPlan.fadeVolume(60_000L))
        assertEquals(1f, SleepTimerPlan.fadeVolume(SleepTimerPlan.FADE_MS))
        assertEquals(0.25f, SleepTimerPlan.fadeVolume(5_000L), 1e-6f)
        assertEquals(0.01f, SleepTimerPlan.fadeVolume(1_000L), 1e-6f)
        assertEquals(0f, SleepTimerPlan.fadeVolume(0L))
        assertEquals(0f, SleepTimerPlan.fadeVolume(-5L))
    }

    @Test
    fun `fade only ever goes down as the time runs out`() {
        var previous = 1f
        for (left in SleepTimerPlan.FADE_MS downTo 0L step 50L) {
            val volume = SleepTimerPlan.fadeVolume(left)
            assertTrue("at $left ms", volume <= previous)
            previous = volume
        }
    }

    @Test
    fun `waits until the fade starts, then steps through it`() {
        val until = SleepTimerState.Until(0L)
        // Far away: looks again at the longest wait, not at the fade.
        assertEquals(SleepTimerPlan.MAX_WAIT_MS, SleepTimerPlan.nextCheckMs(until, 15 * 60_000L))
        // Close: wakes exactly when the fade starts.
        assertEquals(5_000L, SleepTimerPlan.nextCheckMs(until, 15_000L))
        // Within the fade: small steps, but never past the end.
        assertEquals(SleepTimerPlan.FADE_STEP_MS, SleepTimerPlan.nextCheckMs(until, 9_000L))
        assertEquals(40L, SleepTimerPlan.nextCheckMs(until, 40L))
        assertEquals(1L, SleepTimerPlan.nextCheckMs(until, 0L))
    }

    @Test
    fun `end of song looks again more often, and keeps looking while the length is unknown`() {
        val end = SleepTimerState.EndOfSong
        assertEquals(SleepTimerPlan.MAX_SONG_WAIT_MS, SleepTimerPlan.nextCheckMs(end, 3 * 60_000L))
        assertEquals(SleepTimerPlan.MAX_SONG_WAIT_MS, SleepTimerPlan.nextCheckMs(end, null))
        assertEquals(2_000L, SleepTimerPlan.nextCheckMs(end, 12_000L))
    }

    @Test
    fun `only a timer of minutes falls due, the end of a song is left to the player`() {
        assertFalse(SleepTimerPlan.isDue(SleepTimerState.Until(1_000L), now = 999L))
        assertTrue(SleepTimerPlan.isDue(SleepTimerState.Until(1_000L), now = 1_000L))
        assertFalse(SleepTimerPlan.isDue(SleepTimerState.EndOfSong, now = Long.MAX_VALUE))
        assertFalse(SleepTimerPlan.isDue(SleepTimerState.Off, now = Long.MAX_VALUE))
    }

    @Test
    fun `a due timer pauses only music asked to play before the deadline`() {
        // Playing since before the deadline (or since before this player knew): pause.
        assertTrue(SleepTimerPlan.pausesWhenDue(deadlineMs = 1_000L, playWhenReady = true, playRequestedAt = 500L))
        assertTrue(SleepTimerPlan.pausesWhenDue(deadlineMs = 1_000L, playWhenReady = true, playRequestedAt = null))
        // Started at or after the deadline, or not playing at all: only cleared.
        assertFalse(SleepTimerPlan.pausesWhenDue(deadlineMs = 1_000L, playWhenReady = true, playRequestedAt = 1_000L))
        assertFalse(SleepTimerPlan.pausesWhenDue(deadlineMs = 1_000L, playWhenReady = true, playRequestedAt = 9_000L))
        assertFalse(SleepTimerPlan.pausesWhenDue(deadlineMs = 1_000L, playWhenReady = false, playRequestedAt = 500L))
    }
}
