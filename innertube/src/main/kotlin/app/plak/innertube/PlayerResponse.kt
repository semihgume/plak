package app.plak.innertube

import kotlinx.serialization.Serializable

/** The few fields of a `player` response that playback needs. Everything else is ignored. */
@Serializable
data class PlayerResponse(
    val playabilityStatus: PlayabilityStatus? = null,
    val streamingData: StreamingData? = null,
    val playerConfig: PlayerConfig? = null,
) {
    @Serializable
    data class PlayabilityStatus(
        val status: String? = null,
        val reason: String? = null,
    )

    @Serializable
    data class StreamingData(
        /** Sent as a string, e.g. "21540". */
        val expiresInSeconds: String? = null,
        val adaptiveFormats: List<Format> = emptyList(),
    )

    @Serializable
    data class Format(
        val itag: Int,
        val url: String? = null,
        val mimeType: String = "",
        val bitrate: Int = 0,
        /** Sent as a string. */
        val contentLength: String? = null,
        /** Sent as a string. */
        val approxDurationMs: String? = null,
        val audioQuality: String? = null,
        val signatureCipher: String? = null,
        /**
         * Loudness of this format relative to YouTube's reference level in dB; positive is
         * louder. Present on every audio format from VISIONOS (measured 2026-11-21).
         */
        val loudnessDb: Double? = null,
    )

    @Serializable
    data class PlayerConfig(
        val audioConfig: AudioConfig? = null,
    )

    /**
     * Whole-track loudness. On 2026-11-21 VISIONOS sent `perceptualLoudnessDb` and
     * `trackAbsoluteLoudnessLkfs` (equal, absolute LKFS), `loudnessTargetLkfs` (-14) and
     * `enablePerFormatLoudness` (true), but no `loudnessDb`.
     */
    @Serializable
    data class AudioConfig(
        /** Relative to the reference level, like [Format.loudnessDb]; not sent by VISIONOS. */
        val loudnessDb: Double? = null,
        val perceptualLoudnessDb: Double? = null,
        val trackAbsoluteLoudnessLkfs: Double? = null,
        val loudnessTargetLkfs: Double? = null,
        val enablePerFormatLoudness: Boolean? = null,
    ) {
        /** Loudness relative to the reference level, from whichever fields are present. */
        fun relativeLoudnessDb(): Double? {
            loudnessDb?.let { return it }
            val absolute = trackAbsoluteLoudnessLkfs ?: perceptualLoudnessDb ?: return null
            val target = loudnessTargetLkfs ?: return null
            return absolute - target
        }
    }
}
