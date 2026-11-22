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
 * [SleepTimerDriver]). Owned by the app container, so both sides see the same one; it lives in
 * memory only, so a restarted process has no timer. Main thread only.
 */
class SleepTimer {
    private val mutableState = MutableStateFlow<SleepTimerState>(SleepTimerState.Off)
    val state: StateFlow<SleepTimerState> = mutableState.asStateFlow()

    /** Pause after [minutes] from [now] (monotonic clock). Replaces any timer already set. */
    fun startMinutes(minutes: Int, now: Long) {
        require(minutes > 0) { "minutes must be positive" }
        mutableState.value = SleepTimerState.Until(now + minutes * 60_000L)
    }

    /** Pause at the end of the current song. Replaces any timer already set. */
    fun startEndOfSong() {
        mutableState.value = SleepTimerState.EndOfSong
    }

    fun cancel() {
        mutableState.value = SleepTimerState.Off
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

    private const val MIN_SPEED = 0.1f
}
