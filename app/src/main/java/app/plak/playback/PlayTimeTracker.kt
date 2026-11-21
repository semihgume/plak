package app.plak.playback

/**
 * Counts how long the current playthrough of a song has actually been heard and says, once per
 * playthrough, when it counts as played: after [thresholdMs] of listening, or when the song
 * finished (if any of it was heard), whichever comes first. Pure logic; times are from a
 * monotonic clock. Not thread-safe.
 */
class PlayTimeTracker(private val thresholdMs: Long = THRESHOLD_MS) {
    private var active = false
    private var reported = false
    private var heardMs = 0L
    private var playingSince: Long? = null

    /** A new playthrough starts (another song, or the same one again). */
    fun begin(now: Long, playing: Boolean) {
        active = true
        reported = false
        heardMs = 0L
        playingSince = if (playing) now else null
    }

    /** No song any more. */
    fun clear() {
        active = false
        playingSince = null
    }

    fun setPlaying(playing: Boolean, now: Long) {
        if (playing) {
            if (playingSince == null) playingSince = now
        } else {
            playingSince?.let { heardMs += (now - it).coerceAtLeast(0L) }
            playingSince = null
        }
    }

    fun heardMs(now: Long): Long = heardMs + (playingSince?.let { (now - it).coerceAtLeast(0L) } ?: 0L)

    /** True exactly once per playthrough, when the threshold has been reached. */
    fun poll(now: Long): Boolean {
        if (!active || reported || heardMs(now) < thresholdMs) return false
        reported = true
        return true
    }

    /** The song played to its end. True if this playthrough is to be reported now. */
    fun finish(now: Long): Boolean {
        if (!active || reported || heardMs(now) <= 0L) return false
        reported = true
        return true
    }

    /** How long until [poll] can report, or null if it cannot while nothing changes. */
    fun msUntilThreshold(now: Long): Long? {
        if (!active || reported || playingSince == null) return null
        return (thresholdMs - heardMs(now)).coerceAtLeast(0L)
    }

    companion object {
        const val THRESHOLD_MS = 30_000L
    }
}
