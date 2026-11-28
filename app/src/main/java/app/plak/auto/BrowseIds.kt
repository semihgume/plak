package app.plak.auto

import app.plak.innertube.Song
import app.plak.library.catalogIdOrNull
import app.plak.playback.SavedQueue
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * Media ids of the car's browse tree. They never look like a video id (they contain ':'), so
 * the player's own items, whose media id is the bare video id, are never mistaken for them.
 *
 * - `plak:root`, `plak:recent`, `plak:liked`, `plak:playlists`, `plak:playlist/<id>`,
 *   `plak:downloads`: folders of the library.
 * - `plak:explore`: the Explore tab; `plak:explore/<index>`: the shelf at that index of the home
 *   page as last loaded (the home page changes between requests, so this id is only as good as
 *   the page in memory).
 * - `plak:album/<browseId>`, `plak:artist/<browseId>`, `plak:service-playlist/<playlistId>`:
 *   catalog folders. They carry the catalog id, so they load again after the process died.
 * - `<folder>/<index>/<videoId>`: the song at [FolderSong.index] among the songs of a folder,
 *   for example `plak:liked/2/dQw4w9WgXcQ`, `plak:playlist/7/0/dQw4w9WgXcQ` or
 *   `plak:album/MPREb_x/3/dQw4w9WgXcQ`. Playing it plays the folder's songs from there; the video
 *   id finds the song again if the folder or its order changed in the meantime. In a folder that
 *   mixes kinds (a shelf, an artist) the index counts the songs only.
 * - `<folder>/shuffle`: the "Shuffle" row at the top of a song list, for example
 *   `plak:playlist/7/shuffle`. Playing it plays the folder's songs in random order.
 * - `plak:song/<videoId>/<payload>`: a search result. The payload carries the song's metadata
 *   (URL-safe Base64 of JSON), so it plays with title and artwork even after the process died.
 */
sealed interface BrowseId {
    val id: String

    /** A folder whose songs play as one queue: tapping a song plays the folder from there. */
    sealed interface SongContainer : BrowseId

    /** A folder of the library whose children are all songs. */
    sealed interface SongFolder : SongContainer

    /** A folder of the catalog, loaded from the network; its children can mix songs, albums, artists and playlists. */
    sealed interface CatalogFolder : SongContainer

    data object Root : BrowseId {
        override val id = "${PREFIX}root"
    }

    /** Recently played songs: the first tile of the Playlists tab. */
    data object Recent : SongFolder {
        override val id = "${PREFIX}recent"
    }

    data object Liked : SongFolder {
        override val id = "${PREFIX}liked"
    }

    /** Fully downloaded songs, most recently added first. */
    data object Downloads : SongFolder {
        override val id = "${PREFIX}downloads"
    }

    data object Playlists : BrowseId {
        override val id = "${PREFIX}playlists"
    }

    data class Playlist(val playlistId: Long) : SongFolder {
        override val id = "${PREFIX}playlist/$playlistId"
    }

    /** The Explore tab: the shelves of the home page. */
    data object Explore : BrowseId {
        override val id = "${PREFIX}explore"
    }

    /** The shelf at [index] of the home page as last loaded. */
    data class HomeShelf(val index: Int) : CatalogFolder {
        override val id = "${Explore.id}/$index"
    }

    data class Album(val browseId: String) : CatalogFolder {
        override val id = "${PREFIX}album/$browseId"
    }

    data class Artist(val browseId: String) : CatalogFolder {
        override val id = "${PREFIX}artist/$browseId"
    }

    /** A playlist of the service (not one of the user's own, which are [Playlist]s). */
    data class ServicePlaylist(val playlistId: String) : CatalogFolder {
        override val id = "${PREFIX}service-playlist/$playlistId"
    }

    data class FolderSong(val folder: SongContainer, val index: Int, val videoId: String) : BrowseId {
        override val id = "${folder.id}/$index/$videoId"
    }

    /** The "Shuffle" row of [folder]: plays its songs in random order. */
    data class Shuffle(val folder: SongContainer) : BrowseId {
        override val id = "${folder.id}/$SHUFFLE"
    }

    data class SearchSong(val song: Song) : BrowseId {
        override val id: String
            get() = "${PREFIX}song/${song.videoId}/${encodeSong(song)}"
    }

    companion object {
        const val PREFIX = "plak:"
        private const val SHUFFLE = "shuffle"

        private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        fun isVideoId(text: String) = VIDEO_ID.matches(text)

        /** True if [text] can be the catalog id of an album, artist or service playlist folder. */
        fun isCatalogId(text: String) = catalogIdOrNull(text) != null

        /** The id [text] stands for, or null if it is not a well-formed browse id. */
        fun parse(text: String): BrowseId? {
            if (!text.startsWith(PREFIX)) return null
            val parts = text.removePrefix(PREFIX).split('/')
            return when (parts[0]) {
                "root" -> Root.takeIf { parts.size == 1 }
                "playlists" -> Playlists.takeIf { parts.size == 1 }
                "recent" -> folderOrSong(Recent, parts.drop(1))
                "liked" -> folderOrSong(Liked, parts.drop(1))
                "downloads" -> folderOrSong(Downloads, parts.drop(1))
                "playlist" -> {
                    val id = parts.getOrNull(1)?.toPositiveLong() ?: return null
                    folderOrSong(Playlist(id), parts.drop(2))
                }
                "explore" -> {
                    if (parts.size == 1) return Explore
                    val index = parts[1].toNonNegativeInt() ?: return null
                    folderOrSong(HomeShelf(index), parts.drop(2))
                }
                "album" -> catalogFolderOrSong(parts, ::Album)
                "artist" -> catalogFolderOrSong(parts, ::Artist)
                "service-playlist" -> catalogFolderOrSong(parts, ::ServicePlaylist)
                "song" -> {
                    if (parts.size != 3 || !isVideoId(parts[1])) return null
                    val song = decodeSong(parts[2]) ?: return null
                    if (song.videoId != parts[1]) return null
                    SearchSong(song)
                }
                else -> null
            }
        }

        private fun catalogFolderOrSong(parts: List<String>, folder: (String) -> CatalogFolder): BrowseId? {
            val catalogId = catalogIdOrNull(parts.getOrNull(1)) ?: return null
            return folderOrSong(folder(catalogId), parts.drop(2))
        }

        private fun folderOrSong(folder: SongContainer, rest: List<String>): BrowseId? = when (rest.size) {
            0 -> folder
            1 -> Shuffle(folder).takeIf { rest[0] == SHUFFLE }
            2 -> {
                val index = rest[0].toNonNegativeInt()
                if (index == null || !isVideoId(rest[1])) null else FolderSong(folder, index, rest[1])
            }
            else -> null
        }

        private fun String.toNonNegativeInt(): Int? =
            takeIf { it.isNotEmpty() && it.length <= 9 && it.all(Char::isDigit) }?.toInt()

        private fun String.toPositiveLong(): Long? =
            takeIf { it.isNotEmpty() && it.length <= 18 && it.all(Char::isDigit) }?.toLong()?.takeIf { it > 0 }

        private fun encodeSong(song: Song): String {
            val saved = SavedQueue.SavedSong.of(song)
            val text = json.encodeToString(SavedQueue.SavedSong.serializer(), saved)
            return Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.UTF_8))
        }

        private fun decodeSong(payload: String): Song? = try {
            val text = String(Base64.getUrlDecoder().decode(payload), Charsets.UTF_8)
            json.decodeFromString(SavedQueue.SavedSong.serializer(), text).toSong()
        } catch (_: Exception) {
            null
        }
    }
}

/** True for what is loaded from the network: the Explore tab, catalog folders and their songs. */
val BrowseId.isCatalog: Boolean
    get() = when (this) {
        BrowseId.Explore, is BrowseId.CatalogFolder -> true
        is BrowseId.FolderSong -> folder is BrowseId.CatalogFolder
        is BrowseId.Shuffle -> folder is BrowseId.CatalogFolder
        else -> false
    }

/** What kind of item this is, for the event log: never an id, an index or a title. */
val BrowseId.kind: String
    get() = when (this) {
        BrowseId.Root -> "root"
        BrowseId.Recent -> "recently played"
        BrowseId.Liked -> "liked songs"
        BrowseId.Downloads -> "downloads"
        BrowseId.Playlists -> "playlists"
        is BrowseId.Playlist -> "playlist"
        BrowseId.Explore -> "explore"
        is BrowseId.HomeShelf -> "home shelf"
        is BrowseId.Album -> "album"
        is BrowseId.Artist -> "artist"
        is BrowseId.ServicePlaylist -> "service playlist"
        is BrowseId.FolderSong -> "song in ${folder.kind}"
        is BrowseId.Shuffle -> "shuffle of ${folder.kind}"
        is BrowseId.SearchSong -> "search result"
    }
