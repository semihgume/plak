package app.plak.auto

import app.plak.innertube.Song
import app.plak.library.PlaylistSummary
import app.plak.sorting.PlaylistSort
import app.plak.sorting.SongListId
import app.plak.sorting.SongSort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * Tells subscribed car screens that a folder changed, so they reload it: liked songs, play
 * history, playlists and the fully downloaded songs are watched; changes within [delayMs] are
 * coalesced into one notification per folder (playing music writes history often). The first
 * value of each flow is the state the car already loaded and is skipped. A new order chosen on
 * the phone for a list reloads that folder only.
 *
 * The Playlists folder holds the recently played tile in front of the playlists
 * ([PLAYLISTS_LEADING_TILES]): its item count includes it, and it is reloaded when the history
 * becomes empty or stops being empty (the tile can be played only when it has songs). Catalog
 * folders are not watched.
 *
 * [notify] gets the folder id and its new item count; it runs in [scope] (main thread).
 */
class BrowseChangeNotifier(
    private val scope: CoroutineScope,
    private val recentlyPlayed: Flow<List<Song>>,
    private val liked: Flow<List<Song>>,
    private val playlists: Flow<List<PlaylistSummary>>,
    /** Fully downloaded songs, as the Downloads folder lists them. */
    private val downloaded: Flow<List<Song>>,
    /** The order chosen on the phone for each song list. */
    private val songSort: (SongListId) -> Flow<SongSort> = { emptyFlow() },
    /** The order chosen on the phone for the list of playlists. */
    private val playlistSort: Flow<PlaylistSort> = emptyFlow(),
    private val delayMs: Long = DELAY_MS,
    private val onError: (Exception) -> Unit = {},
    private val notify: (parentId: String, itemCount: Int) -> Unit,
) {
    private val pending = LinkedHashMap<String, Int>()
    private var flush: Job? = null
    private var collector: Job? = null

    /** The playlists as last seen by [playlistChanges]; null until the first value. */
    private val knownPlaylists = MutableStateFlow<List<PlaylistSummary>?>(null)

    fun start() {
        if (collector != null) return
        collector = scope.launch {
            try {
                merge(
                    recentChanges(),
                    liked.drop(1).map { mapOf(BrowseId.Liked.id to it.size) },
                    downloaded.drop(1).map { mapOf(BrowseId.Downloads.id to it.size) },
                    playlistChanges(),
                    orderChanges(),
                ).collect { changes -> add(changes) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The car then shows what it loaded last; browsing itself keeps working.
                onError(e)
            }
        }
    }

    fun stop() {
        collector?.cancel()
        flush?.cancel()
        pending.clear()
    }

    /** The recently played folder; the Playlists folder too when the history became empty or not. */
    private fun recentChanges(): Flow<Map<String, Int>> {
        var wasEmpty: Boolean? = null
        return recentlyPlayed.map { now ->
            val before = wasEmpty
            wasEmpty = now.isEmpty()
            when {
                // The state the car already loaded.
                before == null -> emptyMap()
                before == now.isEmpty() -> mapOf(BrowseId.Recent.id to now.size)
                else -> mapOf(BrowseId.Recent.id to now.size, BrowseId.Playlists.id to playlistsFolderSize())
            }
        }
    }

    /** The playlist folder plus every playlist that exists now or existed before the change. */
    private fun playlistChanges(): Flow<Map<String, Int>> {
        var previous: List<PlaylistSummary>? = null
        return playlists.map { now ->
            val before = previous
            previous = now
            knownPlaylists.value = now
            if (before == null) return@map null
            val changes = LinkedHashMap<String, Int>()
            changes[BrowseId.Playlists.id] = now.size + PLAYLISTS_LEADING_TILES
            before.forEach { changes[BrowseId.Playlist(it.id).id] = 0 }
            now.forEach { changes[BrowseId.Playlist(it.id).id] = it.songCount }
            changes
        }.map { it.orEmpty() }
    }

    /**
     * The folder whose order was chosen anew, with its current item count. The order of a
     * playlist is watched for the playlists that exist now.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun orderChanges(): Flow<Map<String, Int>> = merge(
        songSort(SongListId.Recent).drop(1).map { mapOf(BrowseId.Recent.id to recentlyPlayed.first().size) },
        songSort(SongListId.Liked).drop(1).map { mapOf(BrowseId.Liked.id to liked.first().size) },
        songSort(SongListId.Downloads).drop(1).map { mapOf(BrowseId.Downloads.id to downloaded.first().size) },
        playlistSort.drop(1).map { mapOf(BrowseId.Playlists.id to playlistsFolderSize()) },
        knownPlaylists.filterNotNull().flatMapLatest { now ->
            now.map { playlist ->
                songSort(SongListId.Playlist(playlist.id)).drop(1)
                    .map { mapOf(BrowseId.Playlist(playlist.id).id to playlist.songCount) }
            }.merge()
        },
    )

    /** The Playlists folder's item count: the leading tiles and the playlists. */
    private suspend fun playlistsFolderSize() =
        (knownPlaylists.value ?: playlists.first()).size + PLAYLISTS_LEADING_TILES

    private fun add(changes: Map<String, Int>) {
        if (changes.isEmpty()) return
        pending.putAll(changes)
        if (flush?.isActive == true) return
        flush = scope.launch {
            delay(delayMs)
            val due = LinkedHashMap(pending)
            pending.clear()
            due.forEach { (id, count) -> notify(id, count) }
        }
    }

    companion object {
        const val DELAY_MS = 1_000L
    }
}
