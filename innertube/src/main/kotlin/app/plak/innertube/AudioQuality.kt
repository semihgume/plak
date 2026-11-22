package app.plak.innertube

/**
 * Which audio file to pick from a `player` response. Every song offers both kinds in the same
 * response (measured 2026-11-22 with VISIONOS: 251, 140, 250, 249 and 139 for every song tried,
 * all direct URLs serving whole files), so the choice costs no extra request.
 *
 * Formats are chosen by codec and itag rank, never by comparing bitrates across codecs: the
 * peak `bitrate` of HE-AAC 139 can be above that of Opus 249.
 */
enum class AudioQuality {
    /** The highest-bitrate Opus (251, ~140 kbps), else the highest-bitrate AAC (140, ~130 kbps). */
    HIGH,

    /** Opus 250 (~65 kbps), else Opus 249 (~50 kbps), else HE-AAC 139 (~49 kbps), else what [HIGH] picks. */
    LOW,
    ;

    /** `high` or `low`, for logs and reports. */
    val label: String get() = name.lowercase()

    companion object {
        /** The itags [LOW] picks, best first. */
        val LOW_ITAGS: List<Int> = listOf(250, 249, 139)

        /**
         * The quality whose pick a file with [itag] is: [LOW] for the itags [LOW] picks, [HIGH]
         * for everything else (including what [LOW] falls back to when none of them is offered).
         * Asking again with this quality picks the same itag from the same response (within
         * Opus, 251 > 250 > 249 by bitrate held for every song measured).
         */
        fun of(itag: Int): AudioQuality = if (itag in LOW_ITAGS) LOW else HIGH
    }
}
