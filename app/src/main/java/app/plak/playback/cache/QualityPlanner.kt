package app.plak.playback.cache

import app.plak.innertube.AudioQuality
import app.plak.settings.AudioQualitySettings

/**
 * Which [AudioQuality] one open of a song asks the network for, as a pure function so it can be
 * tested on the JVM. Everything here only steers the request; keeping bytes of two files apart
 * stays the job of [ReadPlanner], which sees whatever file the request brings back.
 *
 * The rules, first match wins:
 * 1. A read that already served a file keeps asking for the quality it started with: a song
 *    keeps its format until it ends (seeks and retries included), whatever the network does.
 * 2. With the same quality on both networks, that quality, exactly as before the setting
 *    existed. Bytes of a file in another quality are then replaced like any other file change.
 * 3. Otherwise, if a cache holds bytes of the song (the file with the most bytes counts), and
 *    that file is in the quality the network wants, or switching would not save data, its
 *    quality, so the file on disk is continued instead of being discarded:
 *    - a low file always continues (a high file would cost more on any network);
 *    - a high file continues on mobile data only once at least half of it is on disk; finishing
 *      it then costs about what a whole low file would (measured on 2026-11-22: low files are
 *      36-51 % of the size of the high one). Below that, low is cheaper and the high bytes go.
 * 4. Otherwise the quality wanted on the current network.
 *
 * So a song is discarded for its quality at most once (high to low, on mobile data, while
 * little of it is cached) and never switched back: a phone moving between Wi-Fi and mobile
 * data cannot make the caches thrash.
 */
object QualityPlanner {

    /** A file of the song with [cachedBytes] of it on disk (complete or not). */
    data class OnDisk(val file: AudioFileId, val cachedBytes: Long)

    enum class Reason(val text: String) {
        /** Rule 1. */
        PLAYTHROUGH("as this playthrough started"),

        /** Rules 2 and 4. */
        SETTING("setting"),

        /** Rule 3. */
        ON_DISK("continuing the cached file"),
    }

    data class Choice(val quality: AudioQuality, val reason: Reason)

    /**
     * The quality to ask for. [metered] is whether the phone is on mobile data now (only read
     * when the settings differ per network); [served] the quality this read already served a
     * file in; [onDisk] the song's files with cached bytes, from either cache.
     */
    fun choose(
        settings: AudioQualitySettings,
        metered: Boolean,
        served: AudioQuality?,
        onDisk: List<OnDisk>,
    ): Choice {
        if (served != null) return Choice(served, Reason.PLAYTHROUGH)
        if (settings.isUniform) return Choice(settings.wifi, Reason.SETTING)
        val wanted = settings.wanted(metered)
        val cached = onDisk.filter { it.cachedBytes > 0 }.maxByOrNull { it.cachedBytes }
            ?: return Choice(wanted, Reason.SETTING)
        val cachedQuality = AudioQuality.of(cached.file.itag)
        return when {
            cachedQuality == wanted -> Choice(wanted, Reason.SETTING)
            cachedQuality == AudioQuality.LOW -> Choice(AudioQuality.LOW, Reason.ON_DISK)
            cached.cachedBytes * 2 >= cached.file.contentLength -> Choice(AudioQuality.HIGH, Reason.ON_DISK)
            else -> Choice(wanted, Reason.SETTING)
        }
    }
}
