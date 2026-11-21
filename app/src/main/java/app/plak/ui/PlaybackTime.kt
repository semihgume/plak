package app.plak.ui

/**
 * Formats a playback position as `m:ss`, or `h:mm:ss` from one hour up. Negative values count
 * as zero. Built by hand so the digits are ASCII whatever the locale.
 */
fun formatPlaybackTime(ms: Long): String {
    val totalSeconds = ms.coerceAtLeast(0L) / 1000
    val hours = totalSeconds / 3600
    val minutes = (totalSeconds / 60) % 60
    val seconds = totalSeconds % 60
    fun Long.twoDigits() = if (this < 10) "0$this" else toString()
    return if (hours > 0) "$hours:${minutes.twoDigits()}:${seconds.twoDigits()}"
    else "$minutes:${seconds.twoDigits()}"
}
