package app.plak.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedSleepTimerTest {
    private class MemoryStorage(var text: String? = null) : SleepTimerStorage {
        override fun read(): String? = text

        override fun write(text: String?) {
            this.text = text
        }
    }

    /** A clock that only moves when told to. */
    private class Clock(var now: TimerMoment) {
        fun advance(ms: Long) {
            now = now.copy(wallMs = now.wallMs + ms, elapsedMs = now.elapsedMs + ms)
        }
    }

    private val minute = 60_000L
    private val evening = TimerMoment(wallMs = 1_700_000_000_000L, elapsedMs = 5_000_000L, bootCount = 7)

    @Test
    fun `within one boot time is measured on the monotonic clock, whatever the wall clock does`() {
        val later = evening.copy(wallMs = evening.wallMs - 3_600_000L, elapsedMs = evening.elapsedMs + 2 * minute)
        assertEquals(2 * minute, later.since(evening))
    }

    @Test
    fun `across a reboot time is measured on the wall clock, never below zero`() {
        val afterReboot = TimerMoment(wallMs = evening.wallMs + 5 * minute, elapsedMs = 30_000L, bootCount = 8)
        assertEquals(5 * minute, afterReboot.since(evening))
        val clockTurnedBack = afterReboot.copy(wallMs = evening.wallMs - minute)
        assertEquals(0L, clockTurnedBack.since(evening))
        // No boot count from the phone: the wall clock it is.
        assertEquals(5 * minute, afterReboot.copy(bootCount = null).since(evening.copy(bootCount = null)))
        // The monotonic clock went back: another boot even if the counts agree.
        assertEquals(5 * minute, afterReboot.copy(bootCount = 7).since(evening))
    }

    @Test
    fun `round-trips through text`() {
        val minutes = SavedSleepTimer.Minutes(evening, 30 * minute)
        val song = SavedSleepTimer.EndOfSong(evening.copy(bootCount = null), "abc|def")
        assertEquals(minutes, SavedSleepTimer.decode(minutes.encode()))
        assertEquals(song, SavedSleepTimer.decode(song.encode()))
    }

    @Test
    fun `unreadable text is no timer`() {
        for (text in listOf(null, "", "x", "m|10|1|2", "m|0|1|2|3", "m|abc|1|2|3", "m|10|1|2|x", "s|1|2|3|", "q|1|2|3|4")) {
            assertNull(text, SavedSleepTimer.decode(text))
        }
    }

    @Test
    fun `a timer of minutes continues with the time it has left after a restart`() {
        val storage = MemoryStorage()
        val clock = Clock(evening)
        SleepTimer(storage) { clock.now }.startMinutes(30)
        clock.advance(10 * minute)
        val restarted = SleepTimer(storage) { clock.now }
        assertEquals(SleepTimerState.Until(clock.now.elapsedMs + 20 * minute), restarted.state.value)
    }

    @Test
    fun `a timer of minutes that ran out while the app was dead is dropped and cleared`() {
        val storage = MemoryStorage()
        val clock = Clock(evening)
        SleepTimer(storage) { clock.now }.startMinutes(15)
        clock.advance(8 * 60 * minute)
        val nextMorning = SleepTimer(storage) { clock.now }
        assertEquals(SleepTimerState.Off, nextMorning.state.value)
        assertNull(storage.text)
    }

    @Test
    fun `after a reboot with the wall clock turned back the timer is never longer than chosen`() {
        val storage = MemoryStorage(SavedSleepTimer.Minutes(evening, 15 * minute).encode())
        val now = TimerMoment(wallMs = evening.wallMs - 60 * minute, elapsedMs = 20_000L, bootCount = 8)
        assertEquals(SleepTimerState.Until(20_000L + 15 * minute), SleepTimer(storage) { now }.state.value)
    }

    @Test
    fun `cancelling clears the kept timer, and so does firing (which cancels)`() {
        val storage = MemoryStorage()
        val timer = SleepTimer(storage) { evening }
        timer.startMinutes(5)
        assertTrue(storage.text != null)
        timer.cancel()
        assertNull(storage.text)
        assertEquals(SleepTimerState.Off, SleepTimer(storage) { evening }.state.value)
    }

    @Test
    fun `end of song is kept for the song the service names, and follows it in this process`() {
        val storage = MemoryStorage()
        val clock = Clock(evening)
        val timer = SleepTimer(storage) { clock.now }
        timer.startEndOfSong()
        assertNull(storage.text)
        timer.followSong("a")
        assertEquals(SavedSleepTimer.EndOfSong(evening, "a"), SavedSleepTimer.decode(storage.text))
        clock.advance(minute)
        timer.followSong("b")
        assertEquals(SavedSleepTimer.EndOfSong(clock.now, "b"), SavedSleepTimer.decode(storage.text))
        assertTrue(timer.confirmRestoredSong("anything"))
    }

    @Test
    fun `following a song does nothing for other timers`() {
        val storage = MemoryStorage()
        val timer = SleepTimer(storage) { evening }
        timer.followSong("a")
        assertNull(storage.text)
        timer.startMinutes(5)
        val kept = storage.text
        timer.followSong("a")
        assertEquals(kept, storage.text)
    }

    @Test
    fun `a kept end of song holds when its own song is played again soon`() {
        val storage = MemoryStorage(SavedSleepTimer.EndOfSong(evening, "a").encode())
        val clock = Clock(evening)
        clock.advance(2 * minute)
        val timer = SleepTimer(storage) { clock.now }
        assertEquals(SleepTimerState.EndOfSong, timer.state.value)
        assertEquals("a", timer.restoredSongId)
        // The queue being restored on another song moves nothing while unconfirmed.
        timer.followSong("b")
        assertEquals(SavedSleepTimer.EndOfSong(evening, "a"), SavedSleepTimer.decode(storage.text))
        assertTrue(timer.confirmRestoredSong("a"))
        assertNull(timer.restoredSongId)
        assertEquals(SleepTimerState.EndOfSong, timer.state.value)
        // From now on it follows the music as usual.
        timer.followSong("b")
        assertEquals("b", (SavedSleepTimer.decode(storage.text) as SavedSleepTimer.EndOfSong).songId)
    }

    @Test
    fun `a kept end of song is dropped when another song is played`() {
        val storage = MemoryStorage(SavedSleepTimer.EndOfSong(evening, "a").encode())
        val timer = SleepTimer(storage) { evening }
        assertFalse(timer.confirmRestoredSong("b"))
        assertEquals(SleepTimerState.Off, timer.state.value)
        assertNull(storage.text)
    }

    @Test
    fun `a kept end of song is dropped when played too late, even its own song`() {
        val storage = MemoryStorage(SavedSleepTimer.EndOfSong(evening, "a").encode())
        val clock = Clock(evening)
        clock.advance(10 * minute)
        val timer = SleepTimer(storage) { clock.now }
        assertEquals(SleepTimerState.EndOfSong, timer.state.value)
        // The app stays up, but play is pressed long after.
        clock.advance(SavedSleepTimer.END_OF_SONG_KEEP_MS)
        assertFalse(timer.confirmRestoredSong("a"))
        assertEquals(SleepTimerState.Off, timer.state.value)
    }

    @Test
    fun `a kept end of song that is already too old is not restored`() {
        val storage = MemoryStorage(SavedSleepTimer.EndOfSong(evening, "a").encode())
        val clock = Clock(evening)
        clock.advance(SavedSleepTimer.END_OF_SONG_KEEP_MS)
        assertEquals(SleepTimerState.Off, SleepTimer(storage) { clock.now }.state.value)
        assertNull(storage.text)
    }

    @Test
    fun `an unreadable kept timer is cleared`() {
        val storage = MemoryStorage("garbage")
        assertEquals(SleepTimerState.Off, SleepTimer(storage) { evening }.state.value)
        assertNull(storage.text)
    }
}
