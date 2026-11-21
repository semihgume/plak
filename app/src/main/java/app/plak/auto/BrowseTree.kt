package app.plak.auto

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import app.plak.innertube.Song
import app.plak.innertube.thumbnailUrl
import app.plak.library.PlaylistSummary

/**
 * The car's browse tree, read from the library on each request:
 *
 * ```
 * root
 * ├── Recently played   (songs, at most CarLibrary.RECENT_LIMIT of the most recent)
 * ├── Liked songs       (songs)
 * ├── Playlists         (playlists, grid)
 * │   └── <playlist>    (songs)
 * └── Downloads         (fully downloaded songs; play without a network)
 * ```
 *
 * Every list is in the order chosen for it on the phone (see [CarLibrary.songsOf]); by default
 * recently played and downloaded songs come newest first, liked songs most recently liked first.
 *
 * Songs are shown as a list, playlists as a grid with the first song's cover. Empty folders
 * return an empty list (the car shows its own empty state). See [BrowseId] for the ids.
 */
@UnstableApi
class BrowseTree(
    private val library: CarLibrary,
    private val labels: Labels,
    /** Turns a thumbnail URL into a URI the car can load (a content URI), or null. */
    private val artworkUri: (String?) -> Uri?,
    /** `android.resource://` URIs of the monochrome folder icons. */
    private val icons: Icons,
) {
    class Labels(
        val recentlyPlayed: String,
        val liked: String,
        val playlists: String,
        val downloads: String,
        val songCount: (Int) -> String,
    )

    class Icons(val recent: Uri?, val liked: Uri?, val playlists: Uri?, val downloads: Uri?, val emptyPlaylist: Uri?)

    fun root(): MediaItem = folder(BrowseId.Root, "Plak", null, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, songListStyle())

    /** The root's children: at most [limit] of them (the car's tab limit). */
    fun rootChildren(limit: Int = ROOT_CHILDREN): List<MediaItem> = listOf(
        folder(BrowseId.Recent, labels.recentlyPlayed, icons.recent, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, songListStyle()),
        folder(BrowseId.Liked, labels.liked, icons.liked, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, songListStyle()),
        folder(BrowseId.Playlists, labels.playlists, icons.playlists, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, contentStyle(
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
        )),
        folder(BrowseId.Downloads, labels.downloads, icons.downloads, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, songListStyle()),
    ).take(limit.coerceAtLeast(1))

    /**
     * The item with [id], or null if there is no such item (any more). Folders are looked up
     * cheaply; a song is found again in its folder.
     */
    suspend fun item(id: String): MediaItem? = when (val parsed = BrowseId.parse(id)) {
        BrowseId.Root -> root()
        BrowseId.Recent, BrowseId.Liked, BrowseId.Playlists, BrowseId.Downloads -> rootChildren().firstOrNull { it.mediaId == id }
        is BrowseId.Playlist -> library.playlists().firstOrNull { it.id == parsed.playlistId }?.let { playlistItem(it) }
        is BrowseId.FolderSong -> {
            val songs = library.songsOf(parsed.folder)
            PlayRequestResolver.indexIn(songs, parsed)?.let { songItem(BrowseId.FolderSong(parsed.folder, it, parsed.videoId), songs[it]) }
        }
        is BrowseId.SearchSong -> songItem(parsed, parsed.song)
        null -> null
    }

    /**
     * One page of the children of [parentId], or null if [parentId] is not a folder of this tree.
     * A playlist that no longer exists has no children rather than being an error, so a car
     * screen still showing it gets an empty list instead of a failure.
     */
    suspend fun children(parentId: String, page: Int, pageSize: Int, rootLimit: Int = ROOT_CHILDREN): List<MediaItem>? {
        val all: List<MediaItem> = when (val parsed = BrowseId.parse(parentId)) {
            BrowseId.Root -> rootChildren(rootLimit)
            BrowseId.Playlists -> library.playlistsInOrder().map { playlistItem(it) }
            is BrowseId.SongFolder -> library.songsOf(parsed).mapIndexed { i, song ->
                songItem(BrowseId.FolderSong(parsed, i, song.videoId), song)
            }
            else -> return null
        }
        return all.page(page, pageSize)
    }

    fun searchResults(songs: List<Song>): List<MediaItem> = songs.map { songItem(BrowseId.SearchSong(it), it) }

    private fun playlistItem(playlist: PlaylistSummary): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(playlist.name)
            .setSubtitle(labels.songCount(playlist.songCount))
            .setArtworkUri(artworkUri(playlist.thumbnailUrls.firstOrNull()?.let { thumbnailUrl(it, ARTWORK_PX) }) ?: icons.emptyPlaylist)
            .setIsBrowsable(true)
            // A browsable and playable item works like a playlist in the car: it gets a play button.
            .setIsPlayable(playlist.songCount > 0)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
            // Its songs as a list; the playlist itself as a grid tile. A browsable and playable
            // item would otherwise get the parent's playable style (list).
            .setExtras(songListStyle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
            })
            .build()
        return MediaItem.Builder().setMediaId(BrowseId.Playlist(playlist.id).id).setMediaMetadata(metadata).build()
    }

    private fun songItem(id: BrowseId, song: Song): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artists)
            .setSubtitle(song.artists)
            .setAlbumTitle(song.album)
            .setArtworkUri(artworkUri(thumbnailUrl(song.thumbnailUrl, ARTWORK_PX)))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
        return MediaItem.Builder().setMediaId(id.id).setMediaMetadata(metadata).build()
    }

    private fun folder(id: BrowseId, title: String, icon: Uri?, mediaType: Int, extras: Bundle): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtworkUri(icon)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(mediaType)
            .setExtras(extras)
            .build()
        return MediaItem.Builder().setMediaId(id.id).setMediaMetadata(metadata).build()
    }

    companion object {
        /** Android Auto shows at most four root tabs unless the car says otherwise. */
        const val ROOT_CHILDREN = 4

        /** Side of the thumbnails asked for browse items (lists and the playlist grid). */
        const val ARTWORK_PX = 320

        fun songListStyle() = contentStyle(
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
        )

        fun contentStyle(browsable: Int, playable: Int) = Bundle().apply {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, browsable)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, playable)
        }
    }
}

/** Items [page] * [pageSize] until the next page; empty past the end or for invalid arguments. */
fun <T> List<T>.page(page: Int, pageSize: Int): List<T> {
    if (page < 0 || pageSize <= 0) return emptyList()
    val start = page.toLong() * pageSize
    if (start >= size) return emptyList()
    val end = minOf(size.toLong(), start + pageSize).toInt()
    return subList(start.toInt(), end)
}
