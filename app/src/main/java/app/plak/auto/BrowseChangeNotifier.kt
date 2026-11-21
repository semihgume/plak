package app.plak.auto

import app.plak.innertube.Song
import app.plak.library.PlaylistSummary
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/**
 * Tells subscribed car screens that a folder changed, so they reload it: liked songs, play
 * history, playlists and the fully downloaded songs are watched; changes within [delayMs] are
 * coalesced into one notification per folder (playing music writes history often). The first
 * value of each flow is the state the car already loaded and is skipped.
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
    private val delayMs: Long = DELAY_MS,
    private val onError: (Exception) -> Unit = {},
    private val notify: (parentId: String, itemCount: Int) -> Unit,
) {
    private val pending = LinkedHashMap<String, Int>()
    private var flush: Job? = null
    private var collector: Job? = null

    fun start() {
        if (collector != null) return
        collector = scope.launch {
            try {
                merge(
                    recentlyPlayed.drop(1).map { mapOf(BrowseId.Recent.id to it.size) },
                    liked.drop(1).map { mapOf(BrowseId.Liked.id to it.size) },
                    downloaded.drop(1).map { mapOf(BrowseId.Downloads.id to it.size) },
                    playlistChanges(),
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

    /** The playlist folder plus every playlist that exists now or existed before the change. */
    private fun playlistChanges(): Flow<Map<String, Int>> {
        var previous: List<PlaylistSummary>? = null
        return playlists.map { now ->
            val before = previous
            previous = now
            if (before == null) return@map null
            val changes = LinkedHashMap<String, Int>()
            changes[BrowseId.Playlists.id] = now.size
            before.forEach { changes[BrowseId.Playlist(it.id).id] = 0 }
            now.forEach { changes[BrowseId.Playlist(it.id).id] = it.songCount }
            changes
        }.map { it.orEmpty() }
    }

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
