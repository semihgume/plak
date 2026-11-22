package app.plak.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerVolumeTest {
    private val written = mutableListOf<Float>()
    private val volume = PlayerVolume { written += it }

    @Test
    fun `without a fade the volume is exactly the loudness gain`() {
        volume.setLoudnessGain(0.3440f)
        assertEquals(listOf(0.3440f), written)
        volume.setFade(1f)
        assertEquals("an unchanged fade writes nothing", listOf(0.3440f), written)
    }

    @Test
    fun `the fade scales the loudness gain and a new gain keeps the fade`() {
        volume.setLoudnessGain(0.5f)
        volume.setFade(0.5f)
        assertEquals(0.25f, written.last(), 1e-6f)
        volume.setLoudnessGain(0.8f) // next song, mid-fade
        assertEquals(0.4f, written.last(), 1e-6f)
        volume.setFade(1f) // timer done: back to the gain alone
        assertEquals(0.8f, written.last(), 1e-6f)
    }

    @Test
    fun `the fade is kept between silent and full`() {
        volume.setFade(-1f)
        assertEquals(0f, volume.volume)
        volume.setFade(3f)
        assertEquals(1f, volume.volume)
    }
}
