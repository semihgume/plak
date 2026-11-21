package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.downloads.DownloadStatus
import app.plak.downloads.DownloadedSong
import app.plak.innertube.Song
import app.plak.library.PlayStats
import app.plak.sorting.ListSortPrefs
import app.plak.sorting.SongListId
import app.plak.sorting.SongSort
import app.plak.sorting.SongSortKey
import app.plak.sorting.filterSongs
import app.plak.sorting.newestFirst
import app.plak.sorting.sortedSongs
import app.plak.sorting.textOrder
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/**
 * One moment of a sortable song list: the whole list as it arrived ([all], for counts and
 * totals) and what the screen shows ([shown]: [all] filtered by [query], then in [sort] order).
 */
data class SongListView<T>(
    val all: List<T>,
    val shown: List<T>,
    val sort: SongSort,
    /** The search text; null when the list is not being searched. */
    val query: String?,
) {
    /** Rows can be dragged only when they are shown in the list's own order, all of them. */
    val canReorder: Boolean get() = canReorder(sort, query)

    /** Searching found nothing, although the list has songs. */
    val noMatches: Boolean get() = shown.isEmpty() && all.isNotEmpty()
}

fun canReorder(sort: SongSort, query: String?): Boolean = sort.key == SongSortKey.CUSTOM && query.isNullOrBlank()

/** Whether [SongSortKey] orders by the play history, so the list needs the play statistics. */
val SongSortKey.usesPlayStats: Boolean
    get() = this == SongSortKey.PLAY_COUNT || this == SongSortKey.LAST_PLAYED

/** Filter first, then sort; see [filterSongs] and [sortedSongs]. */
fun <T> shownSongs(
    all: List<T>,
    query: String?,
    sort: SongSort,
    song: (T) -> Song,
    /** When the item was added; null for a list that arrives newest first. */
    addedAt: ((T) -> Long)?,
    stats: Map<String, PlayStats>,
    bytes: (T) -> Long?,
    collator: Comparator<String>,
): List<T> {
    val filtered = all.filterSongs(query.orEmpty(), song)
    // Filtering keeps the order, so the newest-first numbering of the filtered list keeps the
    // relative order of the whole list.
    val added: (Int, T) -> Long = addedAt?.let { f -> { _, item -> f(item) } } ?: newestFirst(filtered.size)
    return filtered.sortedSongs(sort, song, added, stats, bytes, collator)
}

/** What a tap asks the player for: [songs] as the queue, starting at [index]. */
data class PlayRequest(val songs: List<Song>, val index: Int)

/** "Play" and tapping the row at [index]: the shown list in the shown order, from that row. */
fun <T> playShown(shown: List<T>, index: Int, song: (T) -> Song): PlayRequest = PlayRequest(shown.map(song), index)

/**
 * Tapping a row on the Downloads screen: the fully downloaded songs among those shown, in the
 * shown order, from the tapped one. A song still on its way plays from the network on its own.
 */
fun playShownDownload(shown: List<DownloadedSong>, index: Int): PlayRequest {
    val tapped = shown[index]
    if (tapped.state.status != DownloadStatus.DOWNLOADED) return PlayRequest(listOf(tapped.song), 0)
    val before = shown.subList(0, index).count { it.state.status == DownloadStatus.DOWNLOADED }
    return PlayRequest(playableDownloads(shown), before)
}

/**
 * A library list as a screen shows it: the order chosen for it (remembered by [prefs]), the
 * search text, and the shown list worked out off the main thread from both. The play
 * statistics are only read while the order needs them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SortedSongList<T>(
    scope: CoroutineScope,
    val list: SongListId,
    source: Flow<List<T>?>,
    private val prefs: ListSortPrefs,
    playStats: Flow<Map<String, PlayStats>>,
    private val song: (T) -> Song,
    private val addedAt: ((T) -> Long)? = null,
    private val bytes: (T) -> Long? = { null },
    private val sorting: CoroutineDispatcher = Dispatchers.Default,
    private val collator: Comparator<String> = textOrder(),
) {
    private val _query = MutableStateFlow<String?>(null)

    /** The search text; null when not searching. Kept only while the screen is (not across visits). */
    val query: StateFlow<String?> = _query.asStateFlow()

    val sort: StateFlow<SongSort> = prefs.songSort(list).stateIn(scope, SharingStarted.Eagerly, prefs.currentSongSort(list))

    /** Null while the list is loading. */
    val view: StateFlow<SongListView<T>?> = combine(
        source,
        _query,
        // The statistics come with the order that needs them, so a newly picked order is never
        // applied with stale (or no) statistics.
        sort.flatMapLatest { sort ->
            if (sort.key.usesPlayStats) playStats.map { sort to it } else flowOf(sort to emptyMap())
        },
    ) { all, query, (sort, stats) -> Input(all, query, sort, stats) }
        .distinctUntilChanged()
        .mapLatest { input ->
            val all = input.all ?: return@mapLatest null
            val shown = withContext(sorting) {
                shownSongs(all, input.query, input.sort, song, addedAt, input.stats, bytes, collator)
            }
            SongListView(all, shown, input.sort, input.query)
        }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), null)

    /** Picks [key]; picking the current key again flips its direction. */
    fun select(key: SongSortKey) {
        if (key !in list.keys) return
        prefs.setSongSort(list, prefs.currentSongSort(list).select(key))
    }

    /** Opens search with [text], changes the text, or (null) leaves search. */
    fun setQuery(text: String?) {
        _query.value = text
    }

    private data class Input<T>(val all: List<T>?, val query: String?, val sort: SongSort, val stats: Map<String, PlayStats>)
}

/**
 * Liked songs, Recently played or Downloads as their screen shows them. Scoped to the screen's
 * back stack entry, so the search text lasts as long as the visit (and a rotation), no longer.
 */
class SongListViewModel<T>(factory: (CoroutineScope) -> SortedSongList<T>) : ViewModel() {
    val list: SortedSongList<T> = factory(viewModelScope)

    companion object {
        /** A list of plain songs that arrives newest first (liked songs, recently played). */
        fun songs(list: SongListId, source: Flow<List<Song>?>): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                SongListViewModel { scope ->
                    SortedSongList(scope, list, source, app.container.listSorts, app.container.library.playStats(), song = { it })
                }
            }
        }

        fun downloads(source: Flow<List<DownloadedSong>?>): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                SongListViewModel { scope ->
                    SortedSongList(
                        scope,
                        SongListId.Downloads,
                        source,
                        app.container.listSorts,
                        app.container.library.playStats(),
                        song = { it.song },
                        bytes = { it.bytes },
                    )
                }
            }
        }
    }
}
