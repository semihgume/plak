package app.plak.playback

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** A preset the phone's equalizer offers, with the band levels it sets (millibels). */
data class EqualizerPreset(val name: String, val levels: List<Int>)

/**
 * What the phone's equalizer can do: its bands (centre frequencies in hertz), the range of a
 * band's level in millibels, and its presets. Differs from phone to phone.
 */
data class EqualizerCapabilities(
    val centerFrequenciesHz: List<Int>,
    val minLevel: Int,
    val maxLevel: Int,
    val presets: List<EqualizerPreset>,
) {
    val bandCount: Int get() = centerFrequenciesHz.size
}

/**
 * The user's equalizer settings, as saved: on or off, the preset chosen last ([NO_PRESET] once a
 * band was moved by hand or after a reset) and one level per band in millibels. An empty
 * [levels] means every band at 0 (flat). Default: off and flat.
 */
@Serializable
data class EqualizerSettings(
    val enabled: Boolean = false,
    val presetIndex: Int = NO_PRESET,
    val levels: List<Int> = emptyList(),
) {
    /** The level of [band], 0 when none is set. */
    fun level(band: Int): Int = levels.getOrElse(band) { 0 }

    /**
     * These settings made valid for [caps]: levels clamped to the range, the preset dropped if
     * the phone has no such preset, and levels made by another phone (another band count) reset
     * to flat. Backups do not carry these settings, but a system update may change the effect.
     */
    fun fittedTo(caps: EqualizerCapabilities): EqualizerSettings {
        val fittedLevels = if (levels.size == caps.bandCount) {
            levels.map { it.coerceIn(caps.minLevel, caps.maxLevel) }
        } else {
            emptyList()
        }
        val preset = presetIndex.takeIf { it in caps.presets.indices && fittedLevels.size == levels.size } ?: NO_PRESET
        return copy(presetIndex = preset, levels = fittedLevels)
    }

    fun withEnabled(on: Boolean): EqualizerSettings = copy(enabled = on)

    /** The levels of preset [index] of [caps]. Ignored when there is no such preset. */
    fun withPreset(index: Int, caps: EqualizerCapabilities): EqualizerSettings {
        val preset = caps.presets.getOrNull(index) ?: return this
        return copy(presetIndex = index, levels = preset.levels.map { it.coerceIn(caps.minLevel, caps.maxLevel) })
    }

    /** [band] moved by hand to [level]; the preset no longer describes the levels. */
    fun withBandLevel(band: Int, level: Int, caps: EqualizerCapabilities): EqualizerSettings {
        if (band !in 0 until caps.bandCount) return this
        val current = List(caps.bandCount) { level(it) }
        val updated = current.toMutableList().also { it[band] = level.coerceIn(caps.minLevel, caps.maxLevel) }
        return copy(presetIndex = NO_PRESET, levels = updated)
    }

    /** Every band back to 0 and no preset; on/off stays as it is. */
    fun reset(): EqualizerSettings = copy(presetIndex = NO_PRESET, levels = emptyList())

    /** True when every band is at 0. */
    val isFlat: Boolean get() = levels.all { it == 0 }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val NO_PRESET = -1

        private val json = Json { ignoreUnknownKeys = true }

        /** The settings saved as [text]; the default when there are none or they cannot be read. */
        fun decode(text: String?): EqualizerSettings {
            if (text.isNullOrBlank()) return EqualizerSettings()
            return try {
                json.decodeFromString(serializer(), text)
            } catch (_: SerializationException) {
                EqualizerSettings()
            } catch (_: IllegalArgumentException) {
                EqualizerSettings()
            }
        }
    }
}

/** Whether the phone has an equalizer to offer, as far as is known yet. */
sealed interface EqualizerAvailability {
    /** Not looked at yet, or being looked at. */
    data object Unknown : EqualizerAvailability

    /** The phone has no equalizer effect, or it could not be created. */
    data object Unavailable : EqualizerAvailability

    data class Available(val capabilities: EqualizerCapabilities) : EqualizerAvailability
}

/** "60 Hz", "230 Hz", "3.6 kHz", "14 kHz" for a band's centre frequency in hertz. ASCII digits. */
fun formatBandFrequency(hz: Int, decimalSeparator: Char = '.'): String {
    if (hz < 1000) return "$hz Hz"
    val tenths = (hz + 50) / 100 // kHz with one decimal, rounded
    val whole = tenths / 10
    val decimal = tenths % 10
    return if (decimal == 0 || whole >= 10) "${(hz + 500) / 1000} kHz" else "$whole$decimalSeparator$decimal kHz"
}

/** "+3.0 dB", "-1.5 dB", "0 dB" for a level in millibels. ASCII digits. */
fun formatBandLevel(millibels: Int, decimalSeparator: Char = '.'): String {
    if (millibels == 0) return "0 dB"
    val sign = if (millibels > 0) "+" else "-"
    val tenths = (kotlin.math.abs(millibels) + 5) / 10
    return "$sign${tenths / 10}$decimalSeparator${tenths % 10} dB"
}
