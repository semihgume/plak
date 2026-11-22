package app.plak.playback

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The playback speeds offered in the player. The pitch stays as it is at every speed. The speed
 * is a property of the player in the playback service, which keeps the last one chosen
 * ([PlaybackSpeedStore]) and starts every new player at it, so it stays until it is changed, also
 * for playback started from the car, the widget or a headset. The player shows a chip while it is
 * not normal, so a kept speed does not go unnoticed.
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

    /** The speed to start at, given the one kept from before ([stored]): an offered choice, or normal. */
    fun restore(stored: Float?): Float = CHOICES.firstOrNull { stored != null && matches(stored, it) } ?: NORMAL

    private const val EPSILON = 0.001f
}
