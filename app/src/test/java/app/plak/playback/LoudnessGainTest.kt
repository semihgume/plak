package app.plak.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class LoudnessGainTest {
    @Test
    fun `louder than reference is attenuated`() {
        // Values measured from VISIONOS on 2026-11-21.
        assertEquals(0.3440f, LoudnessGain.forLoudness(9.27, enabled = true), 1e-4f)
        assertEquals(0.5188f, LoudnessGain.forLoudness(5.70, enabled = true), 1e-4f)
        assertEquals(0.5f, LoudnessGain.forLoudness(6.0206, enabled = true), 1e-4f)
    }

    @Test
    fun `quieter than reference is never boosted`() {
        assertEquals(1f, LoudnessGain.forLoudness(-6.79, enabled = true))
        assertEquals(1f, LoudnessGain.forLoudness(0.0, enabled = true))
    }

    @Test
    fun `unknown loudness or disabled plays at full volume`() {
        assertEquals(1f, LoudnessGain.forLoudness(null, enabled = true))
        assertEquals(1f, LoudnessGain.forLoudness(Double.NaN, enabled = true))
        assertEquals(1f, LoudnessGain.forLoudness(Double.POSITIVE_INFINITY, enabled = true))
        assertEquals(1f, LoudnessGain.forLoudness(9.27, enabled = false))
    }
}
