package app.plak.playback

import kotlin.math.pow

/**
 * Volume factor that brings a song to YouTube's reference loudness. Attenuates only, like
 * YouTube's own player: songs quieter than the reference are left as they are, so the
 * output can never clip and no limiter is needed.
 */
object LoudnessGain {
    /**
     * [loudnessDb] is the song's loudness relative to the reference level (positive means
     * louder); null means unknown. Returns a factor in (0, 1].
     */
    fun forLoudness(loudnessDb: Double?, enabled: Boolean): Float {
        if (!enabled || loudnessDb == null || !loudnessDb.isFinite() || loudnessDb <= 0.0) return 1f
        return 10.0.pow(-loudnessDb / 20.0).toFloat()
    }
}
