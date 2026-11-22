package app.plak.playback

import app.plak.innertube.Song
import app.plak.library.catalogIdOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * The play queue as saved between process lives: the songs with the metadata needed to show
 * them without a network request, the current song, its position and the repeat mode.
 */
@Serializable
data class SavedQueue(
    val version: Int = VERSION,
    val songs: List<SavedSong>,
    val currentIndex: Int,
    val positionMs: Long,
    /** A `Player.REPEAT_MODE_*` value. */
    val repeatMode: Int = 0,
) {
    @Serializable
    data class SavedSong(
        val videoId: String,
        val title: String,
        val artists: String,
        val album: String? = null,
        val durationText: String? = null,
        val thumbnailUrl: String? = null,
        /** Absent in queues saved before the ids were kept. */
        val artistId: String? = null,
        val albumId: String? = null,
    ) {
        fun toSong() = Song(
            videoId, title, artists, album, durationText, thumbnailUrl,
            catalogIdOrNull(artistId), catalogIdOrNull(albumId),
        )

        companion object {
            fun of(song: Song) = SavedSong(
                song.videoId, song.title, song.artists, song.album, song.durationText, song.thumbnailUrl,
                song.artistId, song.albumId,
            )
        }
    }

    fun toSongs(): List<Song> = songs.map { it.toSong() }

    fun encode(): String = json.encodeToString(serializer(), this)

    companion object {
        const val VERSION = 1

        /** At most this many songs are saved, chosen around the current one. */
        const val MAX_SONGS = 500

        /** Of the saved songs, at most this many come before the current one. */
        const val MAX_SONGS_BEFORE_CURRENT = 100

        private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
        private val json = Json {
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        /**
         * The queue to save, or null if [songs] is empty. Long queues are cut to [maxSongs]
         * around [currentIndex], keeping up to [maxBefore] songs before it and filling the rest
         * with the songs after it (and more of the earlier ones if there are not enough).
         */
        fun of(
            songs: List<Song>,
            currentIndex: Int,
            positionMs: Long,
            repeatMode: Int,
            maxSongs: Int = MAX_SONGS,
            maxBefore: Int = MAX_SONGS_BEFORE_CURRENT,
        ): SavedQueue? {
            if (songs.isEmpty()) return null
            val current = currentIndex.coerceIn(0, songs.lastIndex)
            val start = if (songs.size <= maxSongs) 0 else {
                val after = songs.size - current
                val before = maxOf(minOf(current, maxBefore), maxSongs - after)
                current - before.coerceAtMost(current)
            }
            val end = minOf(songs.size, start + maxSongs)
            return SavedQueue(
                songs = songs.subList(start, end).map { SavedSong.of(it) },
                currentIndex = current - start,
                positionMs = if (current == currentIndex) positionMs.coerceAtLeast(0L) else 0L,
                repeatMode = repeatMode,
            )
        }

        /**
         * Parses a saved queue. Songs with an invalid video id are dropped; the current index
         * follows the songs that remain. A malformed artist or album id becomes null. Throws if
         * the text is not a usable queue.
         */
        fun decode(text: String): SavedQueue {
            val raw = json.decodeFromString(serializer(), text)
            require(raw.version == VERSION) { "unknown version ${raw.version}" }
            val valid = raw.songs.withIndex().filter { VIDEO_ID.matches(it.value.videoId) }
            require(valid.isNotEmpty()) { "no songs" }
            val currentValid = raw.currentIndex in raw.songs.indices && VIDEO_ID.matches(raw.songs[raw.currentIndex].videoId)
            val index = if (raw.currentIndex in raw.songs.indices) {
                valid.count { it.index < raw.currentIndex }.coerceAtMost(valid.lastIndex)
            } else {
                0
            }
            return SavedQueue(
                songs = valid.map {
                    it.value.copy(artistId = catalogIdOrNull(it.value.artistId), albumId = catalogIdOrNull(it.value.albumId))
                },
                currentIndex = index,
                positionMs = if (currentValid) raw.positionMs.coerceAtLeast(0L) else 0L,
                repeatMode = raw.repeatMode.takeIf { it in 0..2 } ?: 0,
            )
        }
    }
}

/**
 * Keeps one [SavedQueue] in [file]. Writes are atomic (a temporary file renamed over the old
 * one), so a crash mid-write leaves the previous queue intact. A file that cannot be read or
 * parsed is reported to [onCorrupt], deleted and treated as absent. Blocking: call it off the
 * main thread. Safe to use from several threads.
 */
class QueueStore(
    private val file: File,
    private val onCorrupt: (String, Throwable) -> Unit = { _, _ -> },
) {
    private val temp = File(file.parentFile, file.name + ".tmp")

    @Synchronized
    fun read(): SavedQueue? {
        if (!file.exists()) return null
        return try {
            SavedQueue.decode(file.readText())
        } catch (e: Exception) {
            onCorrupt("saved queue unreadable (${file.length()} bytes), deleting it", e)
            file.delete()
            null
        }
    }

    /** Saves [queue], or deletes the saved queue if it is null. */
    @Synchronized
    fun write(queue: SavedQueue?) {
        if (queue == null) {
            file.delete()
            return
        }
        file.parentFile?.mkdirs()
        FileOutputStream(temp).use { out ->
            out.write(queue.encode().toByteArray())
            out.fd.sync()
        }
        if (!temp.renameTo(file)) {
            temp.delete()
            throw IOException("could not replace ${file.name}")
        }
    }

    companion object {
        /** The playback service's queue file; the home-screen widget only reads it. */
        fun fileIn(filesDir: File): File = File(filesDir, "queue/queue.json")
    }
}
