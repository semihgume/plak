package app.plak.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EqualizerSettingsTest {
    private val caps = EqualizerCapabilities(
        centerFrequenciesHz = listOf(60, 230, 910, 3600, 14000),
        minLevel = -1500,
        maxLevel = 1500,
        presets = listOf(
            EqualizerPreset("Normal", listOf(300, 0, 0, 0, 300)),
            EqualizerPreset("Rock", listOf(500, 300, -100, 300, 500)),
        ),
    )

    @Test
    fun `default is off and flat`() {
        val settings = EqualizerSettings()
        assertFalse(settings.enabled)
        assertTrue(settings.isFlat)
        assertEquals(EqualizerSettings.NO_PRESET, settings.presetIndex)
        assertEquals(0, settings.level(3))
    }

    @Test
    fun `survives encoding`() {
        val settings = EqualizerSettings(enabled = true, presetIndex = 1, levels = listOf(500, 300, -100, 300, 500))
        assertEquals(settings, EqualizerSettings.decode(settings.encode()))
    }

    @Test
    fun `unreadable or missing saved settings give the default`() {
        assertEquals(EqualizerSettings(), EqualizerSettings.decode(null))
        assertEquals(EqualizerSettings(), EqualizerSettings.decode(""))
        assertEquals(EqualizerSettings(), EqualizerSettings.decode("not json"))
        assertEquals(EqualizerSettings(), EqualizerSettings.decode("""{"enabled":"maybe"}"""))
        assertEquals(EqualizerSettings(enabled = true), EqualizerSettings.decode("""{"enabled":true,"future":1}"""))
    }

    @Test
    fun `choosing a preset copies its levels`() {
        val settings = EqualizerSettings(enabled = true).withPreset(1, caps)
        assertEquals(1, settings.presetIndex)
        assertEquals(listOf(500, 300, -100, 300, 500), settings.levels)
        assertEquals("no such preset: unchanged", settings, settings.withPreset(7, caps))
    }

    @Test
    fun `moving a band leaves the preset and keeps the other bands`() {
        val settings = EqualizerSettings(enabled = true).withPreset(1, caps).withBandLevel(2, 600, caps)
        assertEquals(EqualizerSettings.NO_PRESET, settings.presetIndex)
        assertEquals(listOf(500, 300, 600, 300, 500), settings.levels)
    }

    @Test
    fun `a band can only be moved within the range`() {
        val settings = EqualizerSettings().withBandLevel(0, 9_000, caps).withBandLevel(4, -9_000, caps)
        assertEquals(listOf(1500, 0, 0, 0, -1500), settings.levels)
        assertEquals("no such band: unchanged", settings, settings.withBandLevel(5, 100, caps))
    }

    @Test
    fun `reset flattens every band and keeps on or off`() {
        val settings = EqualizerSettings(enabled = true).withPreset(0, caps).reset()
        assertTrue(settings.enabled)
        assertTrue(settings.isFlat)
        assertEquals(EqualizerSettings.NO_PRESET, settings.presetIndex)
    }

    @Test
    fun `settings from another band layout are reset to flat`() {
        val saved = EqualizerSettings(enabled = true, presetIndex = 1, levels = listOf(100, 200, 300))
        val fitted = saved.fittedTo(caps)
        assertTrue(fitted.enabled)
        assertTrue(fitted.isFlat)
        assertEquals(EqualizerSettings.NO_PRESET, fitted.presetIndex)
    }

    @Test
    fun `fitting clamps levels and drops a preset the phone does not have`() {
        val saved = EqualizerSettings(enabled = true, presetIndex = 9, levels = listOf(2_000, 0, 0, 0, -2_000))
        val fitted = saved.fittedTo(caps)
        assertEquals(listOf(1500, 0, 0, 0, -1500), fitted.levels)
        assertEquals(EqualizerSettings.NO_PRESET, fitted.presetIndex)
        val valid = EqualizerSettings(enabled = true).withPreset(1, caps)
        assertEquals(valid, valid.fittedTo(caps))
    }

    @Test
    fun `band frequencies and levels read naturally`() {
        assertEquals("60 Hz", formatBandFrequency(60))
        assertEquals("910 Hz", formatBandFrequency(910))
        assertEquals("3.6 kHz", formatBandFrequency(3600))
        assertEquals("3,6 kHz", formatBandFrequency(3600, ','))
        assertEquals("1 kHz", formatBandFrequency(1000))
        assertEquals("14 kHz", formatBandFrequency(14000))
        assertEquals("0 dB", formatBandLevel(0))
        assertEquals("+3.0 dB", formatBandLevel(300))
        assertEquals("-1.5 dB", formatBandLevel(-150))
        assertEquals("+15.0 dB", formatBandLevel(1500))
        assertEquals("+0,5 dB", formatBandLevel(50, ','))
    }
}
