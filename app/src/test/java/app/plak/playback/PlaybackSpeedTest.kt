package app.plak.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackSpeedTest {
    @Test
    fun `offers the agreed speeds, normal among them`() {
        assertEquals(listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f), PlaybackSpeed.CHOICES)
        assertTrue(PlaybackSpeed.CHOICES.any { PlaybackSpeed.isNormal(it) })
    }

    @Test
    fun `labels have no trailing zeros`() {
        assertEquals(listOf("0.5×", "0.75×", "1×", "1.25×", "1.5×", "2×"), PlaybackSpeed.CHOICES.map { PlaybackSpeed.label(it) })
    }

    @Test
    fun `labels use the given decimal separator`() {
        assertEquals("1,25×", PlaybackSpeed.label(1.25f, ','))
        assertEquals("2×", PlaybackSpeed.label(2f, ','))
    }

    @Test
    fun `speeds are compared with room for float rounding`() {
        assertTrue(PlaybackSpeed.isNormal(1.0000001f))
        assertFalse(PlaybackSpeed.isNormal(1.25f))
        assertTrue(PlaybackSpeed.matches(0.7500001f, 0.75f))
        assertFalse(PlaybackSpeed.matches(0.5f, 0.75f))
    }

    @Test
    fun `a kept speed is restored only when it is one of the choices`() {
        assertEquals(1.5f, PlaybackSpeed.restore(1.5f))
        assertEquals(0.75f, PlaybackSpeed.restore(0.7500001f))
        assertEquals(PlaybackSpeed.NORMAL, PlaybackSpeed.restore(null))
        assertEquals(PlaybackSpeed.NORMAL, PlaybackSpeed.restore(3.3f))
        assertEquals(PlaybackSpeed.NORMAL, PlaybackSpeed.restore(Float.NaN))
    }
}
