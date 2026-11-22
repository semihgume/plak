package app.plak.playback

/**
 * The player's volume as the product of independent parts: the loudness-normalization gain
 * ([LoudnessController]) and the sleep timer's fade ([SleepTimerDriver]). Each part sets only its
 * own factor, so neither undoes the other. With no fade the volume is exactly the loudness gain,
 * as it was before the fade existed.
 *
 * [write] receives the combined volume whenever it changes. Main thread only.
 */
class PlayerVolume(private val write: (Float) -> Unit) {
    private var loudnessGain = 1f
    private var fade = 1f

    /** The volume last written, the product of both factors. */
    val volume: Float get() = loudnessGain * fade

    fun setLoudnessGain(gain: Float) {
        loudnessGain = gain
        write(volume)
    }

    /** 1 means no fade; 0 is silent. */
    fun setFade(factor: Float) {
        val clamped = factor.coerceIn(0f, 1f)
        if (clamped == fade) return
        fade = clamped
        write(volume)
    }
}
