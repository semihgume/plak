package app.plak.auto

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaConstants
import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistItem
import app.plak.innertube.CatalogItem
import app.plak.innertube.PlaylistItem
import app.plak.innertube.Shelf
import app.plak.innertube.Song
import app.plak.innertube.thumbnailUrl
import app.plak.library.PlaylistSummary

/**
 * The car's browse tree. The library is read on each request, the catalog through
 * [CatalogFolders] (which keeps what it loaded for a while):
 *
 * ```
 * root
 * ├── Liked songs       (songs)
 * ├── Playlists         (grid)
 * │   ├── Recently played  (songs, at most CarLibrary.RECENT_LIMIT of the most recent)
 * │   └── <playlist>       (songs)
 * ├── Downloads         (fully downloaded songs; play without a network)
 * └── Explore           (the shelves of the home page)
 *     └── <shelf>       (songs as a list; albums, artists and playlists as a grid)
 *         ├── <album>             (songs)
 *         ├── <service playlist>  (songs, at most CarCatalog.PLAYLIST_SONG_LIMIT)
 *         └── <artist>            (every item of the artist page, grouped by shelf)
 * ```
 *
 * A list of songs (every library folder, an album, a service playlist) starts with a "Shuffle"
 * row when it has at least [SHUFFLE_MIN_SONGS] songs; the car has no shuffle control of its own.
 *
 * Every library list is in the order chosen for it on the phone (see [CarLibrary.songsOf]); by
 * default recently played and downloaded songs come newest first, liked songs most recently liked
 * first. Catalog folders keep the service's order.
 *
 * Songs are list rows; playlists, albums and artists are grid tiles with their cover. Every tile
 * is only browsable, so tapping it opens its list: Android Auto plays a tile that is also playable
 * from the top instead of opening it. Playing the list from the top is its first song, or its
 * "Shuffle" row.
 * Empty folders return an empty list (the car shows its own empty state). See [BrowseId] for the
 * ids.
 */
@UnstableApi
class BrowseTree(
    private val library: CarLibrary,
    private val catalog: CatalogFolders,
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
        val explore: String,
        /** Group titles of the search results. */
        val songsGroup: String,
        val albumsGroup: String,
        val artistsGroup: String,
        val playlistsGroup: String,
        /** The row at the top of a song list that plays it in random order. */
        val shuffle: String,
        val songCount: (Int) -> String,
    )

    class Icons(
        val recent: Uri?,
        val liked: Uri?,
        val playlists: Uri?,
        val downloads: Uri?,
        val explore: Uri?,
        /** The cover of an empty playlist and of a catalog item without a picture. */
        val emptyPlaylist: Uri?,
        val shuffle: Uri?,
    )

    fun root(): MediaItem = folder(BrowseId.Root, "Plak", null, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, songListStyle())

    /** The root's children (the car's tabs): at most [limit] of them. */
    fun rootChildren(limit: Int = ROOT_CHILDREN): List<MediaItem> = listOf(
        folder(BrowseId.Liked, labels.liked, icons.liked, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, songListStyle()),
        folder(BrowseId.Playlists, labels.playlists, icons.playlists, MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS, tileStyle()),
        folder(BrowseId.Downloads, labels.downloads, icons.downloads, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, songListStyle()),
        // Its children are the shelves: folders shown as list rows.
        folder(BrowseId.Explore, labels.explore, icons.explore, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, songListStyle()),
    ).take(limit.coerceAtLeast(1))

    /**
     * The item with [id], or null if there is no such item (any more). Library folders are looked
     * up cheaply; a catalog folder is loaded (or taken from memory) to get its title and cover; a
     * song is found again in its folder. Throws when a catalog folder cannot be loaded.
     */
    suspend fun item(id: String): MediaItem? = when (val parsed = BrowseId.parse(id)) {
        BrowseId.Root -> root()
        BrowseId.Liked, BrowseId.Playlists, BrowseId.Downloads, BrowseId.Explore -> rootChildren().firstOrNull { it.mediaId == id }
        BrowseId.Recent -> recentItem()
        is BrowseId.Playlist -> library.playlists().firstOrNull { it.id == parsed.playlistId }?.let { playlistItem(it) }
        // A shelf past the end of the home page in memory is an empty folder, not an error.
        is BrowseId.HomeShelf -> catalog.content(parsed).let { shelfItem(parsed, it.title.ifEmpty { labels.explore }, it.thumbnailUrl) }
        is BrowseId.Album, is BrowseId.Artist, is BrowseId.ServicePlaylist -> catalog.content(parsed).let {
            catalogTile(parsed, it.title, it.subtitle, it.thumbnailUrl, group = null)
        }
        is BrowseId.FolderSong -> {
            val songs = songsOf(parsed.folder)
            PlayRequestResolver.indexIn(songs, parsed)?.let { songItem(BrowseId.FolderSong(parsed.folder, it, parsed.videoId), songs[it]) }
        }
        is BrowseId.SearchSong -> songItem(parsed, parsed.song)
        is BrowseId.Shuffle -> if (offersShuffle(parsed.folder)) shuffleRow(parsed.folder, songsOf(parsed.folder).size).firstOrNull() else null
        null -> null
    }

    /**
     * One page of the children of [parentId], or null if [parentId] is not a folder of this tree.
     * A playlist that no longer exists has no children rather than being an error, so a car
     * screen still showing it gets an empty list instead of a failure. Throws when a catalog
     * folder cannot be loaded.
     */
    suspend fun children(parentId: String, page: Int, pageSize: Int, rootLimit: Int = ROOT_CHILDREN): List<MediaItem>? {
        val all: List<MediaItem> = when (val parsed = BrowseId.parse(parentId)) {
            BrowseId.Root -> rootChildren(rootLimit)
            BrowseId.Playlists -> listOf(recentItem()) +
                library.playlistsInOrder().map { playlistItem(it) }
            // The first page is where the tab is opened: the moment to show a newer home page.
            BrowseId.Explore -> catalog.shelves(refresh = page == 0).mapIndexed { i, shelf -> shelfItem(BrowseId.HomeShelf(i), shelf) }
            is BrowseId.SongFolder -> library.songsOf(parsed).let { songs ->
                shuffleRow(parsed, songs.size) + songs.mapIndexed { i, song ->
                    songItem(BrowseId.FolderSong(parsed, i, song.videoId), song)
                }
            }
            is BrowseId.CatalogFolder -> catalog.content(parsed).let { content ->
                (if (offersShuffle(parsed)) shuffleRow(parsed, content.songs.size) else emptyList()) +
                    catalogChildren(parsed, content)
            }
            else -> return null
        }
        return all.page(page, pageSize)
    }

    /**
     * Search results: the songs, then the albums, artists and playlists, each kind under its
     * own group title.
     */
    fun searchResults(songs: List<Song>, more: CatalogSearch.Results = CatalogSearch.Results.EMPTY): List<MediaItem> =
        songs.map { songItem(BrowseId.SearchSong(it), it, labels.songsGroup) } +
            more.albums.map { albumTile(it, labels.albumsGroup) } +
            more.artists.map { artistTile(it, labels.artistsGroup) } +
            more.playlists.map { playlistTile(it, labels.playlistsGroup) }

    private suspend fun songsOf(folder: BrowseId.SongContainer): List<Song> = when (folder) {
        is BrowseId.SongFolder -> library.songsOf(folder)
        is BrowseId.CatalogFolder -> catalog.songsOf(folder)
    }

    /** The children of a catalog folder; a song's id carries its position among the folder's songs. */
    private fun catalogChildren(folder: BrowseId.CatalogFolder, content: CatalogContent): List<MediaItem> {
        var songIndex = 0
        return content.entries.map { entry ->
            catalogItem(entry.item, entry.group) { song -> BrowseId.FolderSong(folder, songIndex++, song.videoId) }
        }
    }

    private fun catalogItem(item: CatalogItem, group: String?, songId: (Song) -> BrowseId): MediaItem = when (item) {
        is Song -> songItem(songId(item), item, group)
        is AlbumItem -> albumTile(item, group)
        is ArtistItem -> artistTile(item, group)
        is PlaylistItem -> playlistTile(item, group)
    }

    // An album on an artist's own page names no artist: its year says more there.
    private fun albumTile(album: AlbumItem, group: String?) =
        catalogTile(BrowseId.Album(album.browseId), album.title, album.artists.ifEmpty { album.year }, album.thumbnailUrl, group)

    private fun artistTile(artist: ArtistItem, group: String?) =
        catalogTile(BrowseId.Artist(artist.browseId), artist.name, artist.subtitle, artist.thumbnailUrl, group)

    private fun playlistTile(playlist: PlaylistItem, group: String?) =
        catalogTile(BrowseId.ServicePlaylist(playlist.playlistId), playlist.title, playlist.subtitle, playlist.thumbnailUrl, group)

    /**
     * An album, artist or service playlist as a grid tile. Only browsable: tapping it opens it
     * (a playable tile would play instead).
     */
    private fun catalogTile(id: BrowseId.CatalogFolder, title: String, subtitle: String?, thumbnail: String?, group: String?): MediaItem {
        val isArtist = id is BrowseId.Artist
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setArtworkUri(cover(thumbnail) ?: icons.emptyPlaylist)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(
                when (id) {
                    is BrowseId.Album -> MediaMetadata.MEDIA_TYPE_ALBUM
                    is BrowseId.Artist -> MediaMetadata.MEDIA_TYPE_ARTIST
                    else -> MediaMetadata.MEDIA_TYPE_PLAYLIST
                },
            )
            // Its own children: an artist mixes kinds, an album or playlist lists songs. The
            // tile itself is a grid item wherever it appears (in search results too).
            .setExtras((if (isArtist) tileStyle() else songListStyle()).asGridTile().inGroup(group))
            .build()
        return MediaItem.Builder().setMediaId(id.id).setMediaMetadata(metadata).build()
    }

    /** A shelf of the home page: a folder row in the Explore tab. */
    private fun shelfItem(id: BrowseId.HomeShelf, shelf: Shelf): MediaItem =
        shelfItem(id, shelf.title, shelf.items.firstNotNullOfOrNull { CatalogContent.thumbnailOf(it) })

    private fun shelfItem(id: BrowseId.HomeShelf, title: String, thumbnail: String?): MediaItem =
        folder(id, title, cover(thumbnail), MediaMetadata.MEDIA_TYPE_FOLDER_MIXED, tileStyle())

    /** Recently played, as the first tile of the Playlists tab; only browsable, like every tile. */
    private fun recentItem(): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(labels.recentlyPlayed)
            .setArtworkUri(icons.recent)
            .setIsBrowsable(true)
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
            .setExtras(songListStyle().asGridTile())
            .build()
        return MediaItem.Builder().setMediaId(BrowseId.Recent.id).setMediaMetadata(metadata).build()
    }

    private fun playlistItem(playlist: PlaylistSummary): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(playlist.name)
            .setSubtitle(labels.songCount(playlist.songCount))
            .setArtworkUri(cover(playlist.thumbnailUrls.firstOrNull()) ?: icons.emptyPlaylist)
            .setIsBrowsable(true)
            // Only browsable, so tapping it opens its songs; a playable tile would play instead.
            .setIsPlayable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST)
            // Its songs as a list; the playlist itself as a grid tile.
            .setExtras(songListStyle().asGridTile())
            .build()
        return MediaItem.Builder().setMediaId(BrowseId.Playlist(playlist.id).id).setMediaMetadata(metadata).build()
    }

    /** Whether the list of [folder] gets a "Shuffle" row: lists of songs only, not shelves or artists. */
    private fun offersShuffle(folder: BrowseId.SongContainer) =
        folder is BrowseId.SongFolder || folder is BrowseId.Album || folder is BrowseId.ServicePlaylist

    /** The "Shuffle" row of a list of [songCount] songs, or nothing for a shorter list. */
    private fun shuffleRow(folder: BrowseId.SongContainer, songCount: Int): List<MediaItem> {
        if (songCount < SHUFFLE_MIN_SONGS) return emptyList()
        val metadata = MediaMetadata.Builder()
            .setTitle(labels.shuffle)
            .setSubtitle(labels.songCount(songCount))
            .setArtworkUri(icons.shuffle)
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MIXED)
            .build()
        return listOf(MediaItem.Builder().setMediaId(BrowseId.Shuffle(folder).id).setMediaMetadata(metadata).build())
    }

    private fun songItem(id: BrowseId, song: Song, group: String? = null): MediaItem {
        val metadata = MediaMetadata.Builder()
            .setTitle(song.title)
            .setArtist(song.artists)
            .setSubtitle(song.artists)
            .setAlbumTitle(song.album)
            .setArtworkUri(cover(song.thumbnailUrl))
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .apply { if (group != null) setExtras(Bundle().inGroup(group)) }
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

    private fun cover(thumbnail: String?): Uri? = artworkUri(thumbnailUrl(thumbnail, ARTWORK_PX))

    companion object {
        /** Android Auto shows at most four root tabs unless the car says otherwise. */
        const val ROOT_CHILDREN = 4

        /** Side of the thumbnails asked for browse items (lists and the grids). */
        const val ARTWORK_PX = 320

        fun songListStyle() = contentStyle(
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
        )

        /** Folders as grid tiles, songs as list rows. */
        fun tileStyle() = contentStyle(
            browsable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            playable = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
        )

        fun contentStyle(browsable: Int, playable: Int) = Bundle().apply {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, browsable)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, playable)
        }

        /** The item itself is drawn as a grid tile, whatever its parent's style for its kind. */
        private fun Bundle.asGridTile() = apply {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
        }

        /** Consecutive items with the same group title are shown under it. */
        private fun Bundle.inGroup(group: String?) = apply {
            if (group != null) putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
        }
    }
}

/** The Playlists tab shows this many tiles in front of the user's playlists: recently played. */
const val PLAYLISTS_LEADING_TILES = 1

/** A list of songs gets its "Shuffle" row from this many songs on. */
const val SHUFFLE_MIN_SONGS = 2

/** The item count of a library folder with [songCount] songs: the songs and the "Shuffle" row. */
fun songFolderSize(songCount: Int) = songCount + if (songCount >= SHUFFLE_MIN_SONGS) 1 else 0

/** Items [page] * [pageSize] until the next page; empty past the end or for invalid arguments. */
fun <T> List<T>.page(page: Int, pageSize: Int): List<T> {
    if (page < 0 || pageSize <= 0) return emptyList()
    val start = page.toLong() * pageSize
    if (start >= size) return emptyList()
    val end = minOf(size.toLong(), start + pageSize).toInt()
    return subList(start.toInt(), end)
}
