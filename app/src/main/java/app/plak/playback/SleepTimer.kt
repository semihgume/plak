package app.plak.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the sleep timer is set to. */
sealed interface SleepTimerState {
    /** No timer. */
    data object Off : SleepTimerState

    /**
     * Pause at [deadlineMs], a time on the monotonic clock (`SystemClock.elapsedRealtime`), after
     * fading out over the last [SleepTimerPlan.FADE_MS].
     */
    data class Until(val deadlineMs: Long) : SleepTimerState {
        fun remainingMs(now: Long): Long = (deadlineMs - now).coerceAtLeast(0L)
    }

    /** Pause when the song playing at that moment ends, without starting the next one. */
    data object EndOfSong : SleepTimerState
}

/**
 * The sleep timer as the UI sets it and the playback service carries it out (see
 * [SleepTimerDriver]). Owned by the app container, so both sides see the same one. Main thread only.
 *
 * Every change is written to [storage], so a timer outlives the process (a crash, the system
 * killing the app): a new process starts with the timer it finds there.
 * - A timer of minutes continues with the time it has left; one whose time ran out while the app
 *   was not running is dropped silently (see [SavedSleepTimer.Minutes.remainingMs]).
 * - An "end of this song" timer is kept for its song only ([restoredSongId]): it holds when that
 *   same song is the one played next, and is dropped when another song is played or it has grown
 *   too old (see [confirmRestoredSong]).
 *
 * [clock] gives the moment now; its monotonic part is the clock of [SleepTimerState.Until].
 */
class SleepTimer(
    private val storage: SleepTimerStorage = SleepTimerStorage.None,
    private val clock: () -> TimerMoment,
) {
    private val mutableState = MutableStateFlow<SleepTimerState>(SleepTimerState.Off)
    val state: StateFlow<SleepTimerState> = mutableState.asStateFlow()

    /**
     * The song a kept "end of this song" timer was set for, until playback is asked for again;
     * null for a timer set in this process (which follows whatever plays, see [followSong]).
     */
    var restoredSongId: String? = null
        private set

    /** Until when, on the monotonic clock, [restoredSongId] may still be confirmed. */
    private var restoredSongUntil = 0L

    init {
        restore()
    }

    /** Pause after [minutes] from now. Replaces any timer already set. */
    fun startMinutes(minutes: Int) {
        require(minutes > 0) { "minutes must be positive" }
        val now = clock()
        val length = minutes * 60_000L
        restoredSongId = null
        mutableState.value = SleepTimerState.Until(now.elapsedMs + length)
        storage.write(SavedSleepTimer.Minutes(now, length).encode())
    }

    /**
     * Pause at the end of the current song. Replaces any timer already set. The song is written
     * down when the playback service names it ([followSong]).
     */
    fun startEndOfSong() {
        restoredSongId = null
        mutableState.value = SleepTimerState.EndOfSong
        storage.write(null)
    }

    /**
     * [songId] is the song now playing: an "end of this song" timer set in this process now waits
     * for its end, and is kept as that song's. Ignored for other timers, and for a kept one not yet
     * confirmed: that one is about the song it was set for, not about a queue being restored.
     */
    fun followSong(songId: String?) {
        if (mutableState.value != SleepTimerState.EndOfSong || restoredSongId != null || songId == null) return
        storage.write(SavedSleepTimer.EndOfSong(clock(), songId).encode())
    }

    /**
     * Playback was asked for with [songId] as the current song. A kept "end of this song" timer
     * holds only for its own song and while still fresh; otherwise it is cancelled. Returns false
     * when it was cancelled here.
     */
    fun confirmRestoredSong(songId: String?): Boolean {
        val restored = restoredSongId ?: return true
        val now = clock()
        if (songId != restored || now.elapsedMs > restoredSongUntil) {
            cancel()
            return false
        }
        restoredSongId = null
        storage.write(SavedSleepTimer.EndOfSong(now, songId).encode())
        return true
    }

    fun cancel() {
        restoredSongId = null
        mutableState.value = SleepTimerState.Off
        storage.write(null)
    }

    private fun restore() {
        val text = storage.read() ?: return
        val now = clock()
        when (val saved = SavedSleepTimer.decode(text)) {
            is SavedSleepTimer.Minutes -> {
                val remaining = saved.remainingMs(now)
                if (remaining != null) {
                    mutableState.value = SleepTimerState.Until(now.elapsedMs + remaining)
                    return
                }
            }
            is SavedSleepTimer.EndOfSong -> {
                val keep = saved.keepMs(now)
                if (keep != null) {
                    mutableState.value = SleepTimerState.EndOfSong
                    restoredSongId = saved.songId
                    restoredSongUntil = now.elapsedMs + keep
                    return
                }
            }
            null -> Unit
        }
        // Ran out, too old or unreadable: nothing to carry on.
        storage.write(null)
    }

    companion object {
        /** The durations offered, in minutes; "end of this song" is offered besides them. */
        val MINUTE_CHOICES = listOf(5, 10, 15, 30, 45, 60)
    }
}

/**
 * The sleep timer's decisions, apart from the player: how far away the pause is, how loud the
 * player should be on the way there, and when to look again. Pure logic.
 */
object SleepTimerPlan {
    /** The volume fades out over this last stretch before the pause. */
    const val FADE_MS = 10_000L

    /** How often the volume is updated during the fade. */
    const val FADE_STEP_MS = 100L

    /**
     * Longest wait between two looks before the fade. The wait is timed by a handler, whose
     * clock does not run while the phone sleeps; looking again now and then keeps the timer on
     * the monotonic clock even if the phone slept (it does not while music plays).
     */
    const val MAX_WAIT_MS = 30_000L

    /**
     * Until the end of the song, a seek or a speed change moves the pause; the driver hears of
     * those, but looks again at least this often anyway.
     */
    const val MAX_SONG_WAIT_MS = 5_000L

    /**
     * Time left until the pause, in real time; null when it cannot be told (the song's length is
     * unknown, or there is no timer). For [SleepTimerState.EndOfSong] it is the rest of the song
     * divided by the playback [speed].
     */
    fun remainingMs(state: SleepTimerState, now: Long, positionMs: Long, durationMs: Long?, speed: Float): Long? =
        when (state) {
            SleepTimerState.Off -> null
            is SleepTimerState.Until -> state.remainingMs(now)
            SleepTimerState.EndOfSong -> {
                if (durationMs == null || durationMs <= 0L) {
                    null
                } else {
                    val left = (durationMs - positionMs).coerceAtLeast(0L)
                    (left / speed.coerceAtLeast(MIN_SPEED)).toLong()
                }
            }
        }

    /**
     * The volume factor with [remainingMs] left: 1 before the fade, then falling to 0. The square
     * of the linear ramp sounds more even than the ramp itself, which seems to drop late.
     */
    fun fadeVolume(remainingMs: Long?): Float {
        if (remainingMs == null || remainingMs >= FADE_MS) return 1f
        val linear = remainingMs.coerceAtLeast(0L).toFloat() / FADE_MS
        return linear * linear
    }

    /** How long to wait before looking again, with [remainingMs] left (null: unknown). */
    fun nextCheckMs(state: SleepTimerState, remainingMs: Long?): Long {
        val cap = if (state == SleepTimerState.EndOfSong) MAX_SONG_WAIT_MS else MAX_WAIT_MS
        if (remainingMs == null) return cap
        if (remainingMs <= FADE_MS) return FADE_STEP_MS.coerceAtMost(remainingMs.coerceAtLeast(1L))
        return (remainingMs - FADE_MS).coerceIn(FADE_STEP_MS, cap)
    }

    /** True when a [SleepTimerState.Until] timer is due: pause now. */
    fun isDue(state: SleepTimerState, now: Long): Boolean = state is SleepTimerState.Until && now >= state.deadlineMs

    /**
     * Whether a due timer of minutes pauses the player, or is only cleared: it pauses only music
     * that was asked to play before the deadline and still is. Music started at or after the
     * deadline ([playRequestedAt], monotonic clock; null when not since this player exists) is
     * left alone: the timer was meant for what played then, and stopping something started later
     * would be a surprise. That happens when the deadline passed while nothing could act on it
     * (the app was not running, or the phone slept with the music paused).
     */
    fun pausesWhenDue(deadlineMs: Long, playWhenReady: Boolean, playRequestedAt: Long?): Boolean =
        playWhenReady && (playRequestedAt == null || playRequestedAt < deadlineMs)

    private const val MIN_SPEED = 0.1f
}
