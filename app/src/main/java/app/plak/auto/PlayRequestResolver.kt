package app.plak.auto

import app.plak.innertube.Song
import app.plak.playback.SavedQueue
import kotlinx.coroutines.CancellationException
import java.io.IOException

/**
 * One media item a controller asked to play or add, reduced to what decides its fate.
 * [searchQuery] is set for voice requests ("play X"); it may be blank ("play music").
 */
data class PlayRequest(
    val mediaId: String,
    val searchQuery: String? = null,
    /** The item already carries a playable URI (our own UI builds items like that). */
    val hasUri: Boolean = false,
)

/**
 * Turns play requests into the songs to put in the player:
 *
 * - Items that are plain video ids (or carry a URI) pass through unchanged; that is how our own
 *   UI talks to the service and its behaviour must not change.
 * - A single song from a browse folder expands to the folder's songs, in the order the car shows
 *   them (the order chosen on the phone; the service's order in a catalog folder), starting at
 *   that song.
 * - A single folder (a playlist, an album, recently played) plays its songs from the start.
 * - A folder's "Shuffle" row plays the folder's songs in random order.
 * - A search result plays that one song (autoplay continues with similar ones).
 * - A voice request with a query plays the best search result; without a query it resumes the
 *   saved queue, else plays the liked songs shuffled, else the recently played ones.
 *
 * When several items arrive at once nothing is expanded: each becomes its own song(s).
 */
class PlayRequestResolver(
    private val library: CarLibrary,
    /**
     * The songs of a catalog folder as the car shows them (from memory when the car loaded it
     * recently); should throw an [IOException] when they cannot be loaded.
     */
    private val catalogSongs: suspend (BrowseId.CatalogFolder) -> List<Song>,
    /** Song search; should throw an [IOException] on network failure and time out by itself. */
    private val search: suspend (String) -> List<Song>,
    private val savedQueue: suspend () -> SavedQueue?,
    private val shuffle: (List<Song>) -> List<Song> = { it.shuffled() },
) {
    /** One slot of the resulting playlist. */
    sealed interface Entry {
        data class FromSong(val song: Song) : Entry

        /** Keep the request at [requestIndex] as it was (only its URI may need filling in). */
        data class Original(val requestIndex: Int) : Entry
    }

    sealed interface Result {
        /** Nothing to resolve: handle the items exactly as before. */
        data object PassThrough : Result

        data class Items(
            val entries: List<Entry>,
            /** As given by the caller ([androidx.media3.common.C.INDEX_UNSET] allowed) or chosen here. */
            val startIndex: Int,
            val startPositionMs: Long,
            /** A `Player.REPEAT_MODE_*` to apply, when resuming a saved queue. */
            val repeatMode: Int? = null,
            /** What was played, for the event log (no titles or queries). */
            val description: String,
        ) : Result

        data class Failed(val reason: Reason) : Result
    }

    sealed interface Reason {
        data object Network : Reason
        data class NoResults(val query: String) : Reason
        data object LibraryEmpty : Reason
        data object NothingHere : Reason
        data class Unexpected(val error: Throwable) : Reason
    }

    /**
     * Resolves [requests]. [expand] is true for "set" requests (replace the queue and play) and
     * false for "add" requests, which never expand a song into its folder.
     */
    suspend fun resolve(
        requests: List<PlayRequest>,
        startIndex: Int,
        startPositionMs: Long,
        expand: Boolean,
    ): Result {
        if (isPassThrough(requests)) return Result.PassThrough
        return try {
            if (requests.size == 1) resolveSingle(requests[0], expand)
            else resolveSeveral(requests, startIndex, startPositionMs)
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            Result.Failed(Reason.Network)
        } catch (e: Exception) {
            Result.Failed(Reason.Unexpected(e))
        }
    }

    private suspend fun resolveSingle(request: PlayRequest, expand: Boolean): Result {
        if (request.isVoice()) return resolveVoice(request.searchQuery.orEmpty().trim())
        return when (val id = BrowseId.parse(request.mediaId)) {
            is BrowseId.FolderSong -> if (expand) playFolderAt(id) else {
                val song = findInFolder(id)?.let { (songs, index) -> songs[index] }
                    ?: return Result.Failed(Reason.NothingHere)
                songs(listOf(song), 0, "song from ${folderName(id.folder)}")
            }
            is BrowseId.SongContainer -> {
                val songs = songsOf(id)
                if (songs.isEmpty()) Result.Failed(Reason.NothingHere)
                else songs(songs, 0, "${folderName(id)} (${songs.size} songs)")
            }
            is BrowseId.Shuffle -> {
                val songs = songsOf(id.folder)
                if (songs.isEmpty()) Result.Failed(Reason.NothingHere)
                else songs(shuffle(songs), 0, "${folderName(id.folder)} shuffled (${songs.size} songs)")
            }
            is BrowseId.SearchSong -> songs(listOf(id.song), 0, "search result")
            BrowseId.Root, BrowseId.Playlists, BrowseId.Explore, null -> Result.Failed(Reason.NothingHere)
        }
    }

    private suspend fun resolveSeveral(requests: List<PlayRequest>, startIndex: Int, startPositionMs: Long): Result {
        val entries = ArrayList<Entry>()
        var mappedStart = startIndex
        requests.forEachIndexed { i, request ->
            if (i == startIndex) mappedStart = entries.size
            entries += entriesFor(i, request)
        }
        if (entries.isEmpty()) return Result.Failed(Reason.NothingHere)
        if (startIndex >= 0) mappedStart = mappedStart.coerceAtMost(entries.lastIndex)
        return Result.Items(entries, mappedStart, startPositionMs, description = "${entries.size} items")
    }

    private suspend fun entriesFor(index: Int, request: PlayRequest): List<Entry> {
        if (request.isPassThrough()) return listOf(Entry.Original(index))
        if (request.isVoice()) {
            val query = request.searchQuery.orEmpty().trim()
            if (query.isEmpty()) return emptyList()
            return search(query).take(1).map { Entry.FromSong(it) }
        }
        return when (val id = BrowseId.parse(request.mediaId)) {
            is BrowseId.FolderSong -> listOfNotNull(findInFolder(id)?.let { (songs, i) -> Entry.FromSong(songs[i]) })
            is BrowseId.SongContainer -> songsOf(id).map { Entry.FromSong(it) }
            is BrowseId.Shuffle -> shuffle(songsOf(id.folder)).map { Entry.FromSong(it) }
            is BrowseId.SearchSong -> listOf(Entry.FromSong(id.song))
            else -> emptyList()
        }
    }

    private suspend fun resolveVoice(query: String): Result {
        if (query.isNotEmpty()) {
            val best = search(query).firstOrNull() ?: return Result.Failed(Reason.NoResults(query))
            return songs(listOf(best), 0, "voice search (${query.length}-character query)")
        }
        savedQueue()?.let { saved ->
            return Result.Items(
                saved.toSongs().map { Entry.FromSong(it) }, saved.currentIndex, saved.positionMs,
                repeatMode = saved.repeatMode, description = "saved queue (${saved.songs.size} songs)",
            )
        }
        library.liked().takeIf { it.isNotEmpty() }?.let { return songs(shuffle(it), 0, "liked songs shuffled (${it.size})") }
        library.recentlyPlayed().takeIf { it.isNotEmpty() }?.let { return songs(it, 0, "recently played (${it.size})") }
        return Result.Failed(Reason.LibraryEmpty)
    }

    private suspend fun playFolderAt(id: BrowseId.FolderSong): Result {
        val songs = songsOf(id.folder)
        if (songs.isEmpty()) return Result.Failed(Reason.NothingHere)
        val index = indexIn(songs, id) ?: id.index.coerceIn(0, songs.lastIndex)
        return songs(songs, index, "${folderName(id.folder)} from #$index (${songs.size} songs)")
    }

    private suspend fun findInFolder(id: BrowseId.FolderSong): Pair<List<Song>, Int>? {
        val songs = songsOf(id.folder)
        val index = indexIn(songs, id) ?: return null
        return songs to index
    }

    private suspend fun songsOf(folder: BrowseId.SongContainer): List<Song> = when (folder) {
        is BrowseId.SongFolder -> library.songsOf(folder)
        is BrowseId.CatalogFolder -> catalogSongs(folder)
    }

    private fun songs(songs: List<Song>, startIndex: Int, description: String) =
        Result.Items(songs.map { Entry.FromSong(it) }, startIndex, 0L, description = description)

    companion object {
        /** True if [requests] need no resolving: they are handled exactly as before Android Auto support. */
        fun isPassThrough(requests: List<PlayRequest>) = requests.isEmpty() || requests.all { it.isPassThrough() }

        /** Where the song [id] points to is in [songs]: its own index if it still matches, else its first occurrence. */
        fun indexIn(songs: List<Song>, id: BrowseId.FolderSong): Int? {
            if (songs.getOrNull(id.index)?.videoId == id.videoId) return id.index
            return songs.indexOfFirst { it.videoId == id.videoId }.takeIf { it >= 0 }
        }

        private fun PlayRequest.isPassThrough() = searchQuery == null && (hasUri || BrowseId.isVideoId(mediaId))

        /** A voice or "play something" request: a query, or nothing at all to identify an item. */
        private fun PlayRequest.isVoice() = searchQuery != null || (mediaId.isEmpty() && !hasUri)

        /** For the event log: a catalog folder is named by its kind only. */
        private fun folderName(folder: BrowseId.SongContainer) = when (folder) {
            is BrowseId.Playlist -> "playlist ${folder.playlistId}"
            else -> folder.kind
        }
    }
}
