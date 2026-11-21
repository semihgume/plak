package app.plak.downloads

import app.plak.innertube.Song
import app.plak.library.catalogIdOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What Plak stores with each Media3 download request (its `data` bytes, kept in Media3's download
 * index): the song's metadata, so downloaded songs can be listed and played without the library or
 * the network, and when the song started being kept, for the "most recently added first" order.
 */
@Serializable
data class DownloadRequestData(
    val videoId: String,
    val title: String,
    val artists: String,
    val album: String? = null,
    val durationText: String? = null,
    val thumbnailUrl: String? = null,
    /** Epoch ms when the song became kept. */
    val keptSince: Long = 0L,
    /** Absent in records written before the ids were kept. */
    val artistId: String? = null,
    val albumId: String? = null,
) {
    fun toSong() = Song(
        videoId, title, artists, album, durationText, thumbnailUrl,
        catalogIdOrNull(artistId), catalogIdOrNull(albumId),
    )

    fun encode(): ByteArray = json.encodeToString(serializer(), this).toByteArray(Charsets.UTF_8)

    companion object {
        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        fun of(song: Song, keptSince: Long) = DownloadRequestData(
            song.videoId, song.title, song.artists, song.album, song.durationText, song.thumbnailUrl, keptSince,
            song.artistId, song.albumId,
        )

        /**
         * Reads back [encode]'s bytes. Anything unreadable (or for another song) gives a bare entry
         * named after the video id, so a damaged index never hides a download. A malformed artist or
         * album id becomes null.
         */
        fun decode(videoId: String, data: ByteArray?): DownloadRequestData {
            if (data != null && data.isNotEmpty()) {
                try {
                    val decoded = json.decodeFromString(serializer(), String(data, Charsets.UTF_8))
                    if (decoded.videoId == videoId) {
                        return decoded.copy(
                            artistId = catalogIdOrNull(decoded.artistId),
                            albumId = catalogIdOrNull(decoded.albumId),
                        )
                    }
                } catch (_: Exception) {
                    // Fall through to the bare entry.
                }
            }
            return DownloadRequestData(videoId, title = videoId, artists = "")
        }
    }
}
