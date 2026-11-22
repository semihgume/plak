package app.plak.playback

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The playback speeds offered in the player. The pitch stays as it is at every speed. The speed
 * is a property of the player in the playback service and is never saved, so a new process (or a
 * new player) starts at normal speed: music should not stay sped up by accident.
 */
object PlaybackSpeed {
    const val NORMAL = 1f

    val CHOICES = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

    fun isNormal(speed: Float): Boolean = matches(speed, NORMAL)

    /** True when [speed] is the offered [choice], allowing for float rounding. */
    fun matches(speed: Float, choice: Float): Boolean = abs(speed - choice) < EPSILON

    /**
     * "1.25×", "0.5×", "2×": at most two decimals, no trailing zeros, with [decimalSeparator]
     * (a comma in Turkish). Built by hand so the digits are ASCII whatever the locale.
     */
    fun label(speed: Float, decimalSeparator: Char = '.'): String {
        val hundredths = (speed * 100).roundToInt().coerceAtLeast(0)
        val whole = hundredths / 100
        val fraction = (hundredths % 100).toString().padStart(2, '0').trimEnd('0')
        return if (fraction.isEmpty()) "$whole×" else "$whole$decimalSeparator$fraction×"
    }

    private const val EPSILON = 0.001f
}
