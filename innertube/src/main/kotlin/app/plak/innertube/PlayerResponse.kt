package app.plak.innertube

import kotlinx.serialization.Serializable

/** The few fields of a `player` response that playback needs. Everything else is ignored. */
@Serializable
data class PlayerResponse(
    val playabilityStatus: PlayabilityStatus? = null,
    val streamingData: StreamingData? = null,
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
    )
}
