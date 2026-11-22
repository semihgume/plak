package app.plak.settings

import app.plak.innertube.AudioQuality

/**
 * The audio quality the user chose for each kind of network. "Mobile data" is any metered
 * network, judged like the "download only on Wi-Fi" setting (see
 * [app.plak.playback.MeteredNetwork]). High on both by default, which is what the app always
 * played. Downloads ignore it: they are always high.
 */
data class AudioQualitySettings(
    val wifi: AudioQuality = AudioQuality.HIGH,
    val mobile: AudioQuality = AudioQuality.HIGH,
) {
    /** The quality wanted on a network that is [metered] (mobile data) or not (Wi-Fi). */
    fun wanted(metered: Boolean): AudioQuality = if (metered) mobile else wifi

    /** The same quality on both networks: which one the phone is on makes no difference. */
    val isUniform: Boolean get() = wifi == mobile

    /** For logs and the diagnostics report, e.g. `Wi-Fi high, mobile data low`. */
    fun describe(): String = "Wi-Fi ${wifi.label}, mobile data ${mobile.label}"

    companion object {
        val DEFAULT = AudioQualitySettings()
    }
}
