package app.plak.auto

import app.plak.innertube.Song
import app.plak.playback.SavedQueue
import kotlinx.serialization.json.Json
import java.util.Base64

/**
 * Media ids of the car's browse tree. They never look like a video id (they contain ':'), so
 * the player's own items, whose media id is the bare video id, are never mistaken for them.
 *
 * - `plak:root`, `plak:recent`, `plak:liked`, `plak:playlists`, `plak:playlist/<id>`,
 *   `plak:downloads`: folders.
 * - `<folder>/<index>/<videoId>`: the song at [FolderSong.index] of a song folder, for example
 *   `plak:liked/2/dQw4w9WgXcQ` or `plak:playlist/7/0/dQw4w9WgXcQ`. Playing it plays the folder
 *   from there; the video id finds the song again if the folder changed in the meantime.
 * - `plak:song/<videoId>/<payload>`: a search result. The payload carries the song's metadata
 *   (URL-safe Base64 of JSON), so it plays with title and artwork even after the process died.
 */
sealed interface BrowseId {
    val id: String

    /** A folder whose children are songs. */
    sealed interface SongFolder : BrowseId

    data object Root : BrowseId {
        override val id = "${PREFIX}root"
    }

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

    data class FolderSong(val folder: SongFolder, val index: Int, val videoId: String) : BrowseId {
        override val id = "${folder.id}/$index/$videoId"
    }

    data class SearchSong(val song: Song) : BrowseId {
        override val id: String
            get() = "${PREFIX}song/${song.videoId}/${encodeSong(song)}"
    }

    companion object {
        const val PREFIX = "plak:"

        private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        fun isVideoId(text: String) = VIDEO_ID.matches(text)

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
                "song" -> {
                    if (parts.size != 3 || !isVideoId(parts[1])) return null
                    val song = decodeSong(parts[2]) ?: return null
                    if (song.videoId != parts[1]) return null
                    SearchSong(song)
                }
                else -> null
            }
        }

        private fun folderOrSong(folder: SongFolder, rest: List<String>): BrowseId? = when (rest.size) {
            0 -> folder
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
            val saved = SavedQueue.SavedSong(
                song.videoId, song.title, song.artists, song.album, song.durationText, song.thumbnailUrl,
            )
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
