package app.plak.playback

/**
 * A moment on both of the phone's clocks: the wall clock ([wallMs], which the user or the network
 * may move) and the monotonic clock ([elapsedMs], `SystemClock.elapsedRealtime`, which starts again
 * at every boot). [bootCount] tells boots apart; null when the phone does not say.
 */
data class TimerMoment(val wallMs: Long, val elapsedMs: Long, val bootCount: Int?) {
    /**
     * Time passed from [earlier] to this moment, never negative. Within one boot it is measured on
     * the monotonic clock, so a change of the wall clock (by hand, by the network, a time zone)
     * does not count; across a reboot only the wall clock can tell.
     */
    fun since(earlier: TimerMoment): Long {
        val sameBoot = bootCount != null && bootCount == earlier.bootCount && elapsedMs >= earlier.elapsedMs
        val passed = if (sameBoot) elapsedMs - earlier.elapsedMs else wallMs - earlier.wallMs
        return passed.coerceAtLeast(0L)
    }
}

/**
 * The sleep timer as kept on the phone, so it outlives the process (see [SleepTimer]). Pure logic:
 * the text form, and what a kept timer means at a later moment.
 */
sealed interface SavedSleepTimer {
    /** Pause [lengthMs] after [setAt]. */
    data class Minutes(val setAt: TimerMoment, val lengthMs: Long) : SavedSleepTimer {
        /**
         * Time left at [now]; null when it ran out meanwhile. Never more than [lengthMs], so a wall
         * clock turned back across a reboot cannot stretch the timer past what was chosen.
         */
        fun remainingMs(now: TimerMoment): Long? = (lengthMs - now.since(setAt)).takeIf { it > 0L }
    }

    /** Pause at the end of the song [songId], which started playing (or the timer was set) at [setAt]. */
    data class EndOfSong(val setAt: TimerMoment, val songId: String) : SavedSleepTimer {
        /**
         * How much longer, from [now], the timer may wait for its song to be played again; null when
         * it is too old to mean anything (see [END_OF_SONG_KEEP_MS]).
         */
        fun keepMs(now: TimerMoment): Long? = (END_OF_SONG_KEEP_MS - now.since(setAt)).takeIf { it > 0L }
    }

    fun encode(): String = when (this) {
        is Minutes -> listOf(MINUTES, lengthMs, setAt.wallMs, setAt.elapsedMs, setAt.bootCount ?: NO_BOOT).joinToString(SEP)
        is EndOfSong -> listOf(SONG, setAt.wallMs, setAt.elapsedMs, setAt.bootCount ?: NO_BOOT, songId).joinToString(SEP)
    }

    companion object {
        /**
         * A kept "end of this song" timer is dropped once its song started this long ago: a song
         * is rarely longer than 15 minutes, and 30 leaves room for half speed. Past that, pausing
         * after the song would be a surprise, not what was asked for.
         */
        const val END_OF_SONG_KEEP_MS = 30 * 60_000L

        /** Longest timer accepted when read back; anything longer is taken as damaged. */
        private const val MAX_LENGTH_MS = 24 * 60 * 60_000L

        private const val SEP = "|"
        private const val MINUTES = "m"
        private const val SONG = "s"
        private const val NO_BOOT = "-"

        /** The timer in [text], or null for none or anything unreadable. */
        fun decode(text: String?): SavedSleepTimer? {
            if (text.isNullOrEmpty()) return null
            val parts = text.split(SEP, limit = 5)
            if (parts.size != 5) return null
            return when (parts[0]) {
                MINUTES -> {
                    val length = parts[1].toLongOrNull()?.takeIf { it in 1..MAX_LENGTH_MS } ?: return null
                    Minutes(moment(parts[2], parts[3], parts[4]) ?: return null, length)
                }
                SONG -> {
                    val id = parts[4].takeIf { it.isNotEmpty() } ?: return null
                    EndOfSong(moment(parts[1], parts[2], parts[3]) ?: return null, id)
                }
                else -> null
            }
        }

        private fun moment(wall: String, elapsed: String, boot: String): TimerMoment? {
            val bootCount = if (boot == NO_BOOT) null else boot.toIntOrNull() ?: return null
            return TimerMoment(wall.toLongOrNull() ?: return null, elapsed.toLongOrNull() ?: return null, bootCount)
        }
    }
}

/** Where [SleepTimer] keeps its [SavedSleepTimer] text; null means no timer. */
interface SleepTimerStorage {
    fun read(): String?

    fun write(text: String?)

    /** Keeps nothing: the timer lives in memory only. */
    object None : SleepTimerStorage {
        override fun read(): String? = null

        override fun write(text: String?) = Unit
    }
}
