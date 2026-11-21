package app.plak.playback

import android.os.Bundle
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.plak.innertube.Song
import app.plak.innertube.thumbnailUrl

/**
 * The one place where a [Song] becomes a Media3 [MediaItem] and back. The media id is the
 * video id; everything the UI, the library and car screens need travels in the metadata, so
 * an item coming back from the session (or from a saved queue) can be turned into a [Song]
 * again without a network request.
 */
object SongMediaItems {
    /** Side length of the artwork handed to the system (notification, lock screen, car). */
    const val ARTWORK_SIZE_PX = 544

    private const val EXTRA_DURATION_TEXT = "app.plak.durationText"
    private const val EXTRA_THUMBNAIL_URL = "app.plak.thumbnailUrl"

    fun fromSong(song: Song): MediaItem = MediaItem.Builder()
        .setMediaId(song.videoId)
        .setUri(YouTubeDataSource.uriFor(song.videoId))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(song.title)
                .setArtist(song.artists)
                .setAlbumTitle(song.album)
                .setArtworkUri(thumbnailUrl(song.thumbnailUrl, ARTWORK_SIZE_PX)?.toUri())
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                .setExtras(
                    Bundle().apply {
                        putString(EXTRA_DURATION_TEXT, song.durationText)
                        putString(EXTRA_THUMBNAIL_URL, song.thumbnailUrl)
                    },
                )
                .build(),
        )
        .build()

    /** The song [item] was built from, or null if it is not one of ours. */
    fun toSong(item: MediaItem): Song? {
        val videoId = item.mediaId.takeIf { YouTubeDataSource.isVideoId(it) } ?: return null
        val metadata = item.mediaMetadata
        val extras = metadata.extras
        return Song(
            videoId = videoId,
            title = metadata.title?.toString().orEmpty(),
            artists = metadata.artist?.toString().orEmpty(),
            album = metadata.albumTitle?.toString(),
            durationText = extras?.getString(EXTRA_DURATION_TEXT),
            thumbnailUrl = extras?.getString(EXTRA_THUMBNAIL_URL) ?: metadata.artworkUri?.toString(),
        )
    }
}

fun Song.toMediaItem(): MediaItem = SongMediaItems.fromSong(this)

fun MediaItem.toSongOrNull(): Song? = SongMediaItems.toSong(this)
