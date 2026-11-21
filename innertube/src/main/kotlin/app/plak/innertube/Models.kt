package app.plak.innertube

data class Song(
    val videoId: String,
    val title: String,
    val artists: String,
    val album: String?,
    val durationText: String?,
    val thumbnailUrl: String?,
    /** Browse id (`UC…`) of the first artist that links to an artist page, when the source gave one. */
    val artistId: String? = null,
    /** Browse id (`MPREb_…`) of the album, when the source gave one. */
    val albumId: String? = null,
) : CatalogItem

/** One page of a song radio: [continuation] is null when there is nothing more to load. */
data class RadioPage(val songs: List<Song>, val continuation: String?)

/**
 * A directly fetchable audio file. Every request for [url] must carry a `Range` header no
 * larger than [maxRangeBytes] and should send [userAgent].
 */
data class AudioStream(
    val videoId: String,
    val url: String,
    val mimeType: String,
    val itag: Int,
    val bitrate: Int,
    val contentLength: Long,
    val durationMs: Long?,
    val expiresAtEpochMs: Long,
    val userAgent: String,
    val clientName: String,
    val maxRangeBytes: Long,
    /**
     * Loudness relative to YouTube's reference level in dB (positive means louder), or null
     * when the response did not say. Taken from the chosen format, else from the whole track.
     */
    val loudnessDb: Double? = null,
)
