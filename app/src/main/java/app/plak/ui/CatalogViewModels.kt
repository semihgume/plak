package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.toRoute
import app.plak.PlakApp
import app.plak.diagnostics.AppLog
import app.plak.innertube.AlbumItem
import app.plak.innertube.AlbumPage
import app.plak.innertube.ArtistPage
import app.plak.innertube.CatalogApi
import app.plak.innertube.NetworkException
import app.plak.innertube.PlaylistPage
import app.plak.innertube.ShelfMore
import app.plak.innertube.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/*
 * View models of the catalog pages (album, artist, an artist's albums, a service playlist). Each
 * is scoped to its page's back stack entry and loads once; a tab switch or rotation keeps it.
 * They take their coroutine scope as a parameter so that tests can run them without a main
 * thread.
 */

/** What a page that is loaded in one request shows. */
sealed interface PageState<out T> {
    data object Loading : PageState<Nothing>

    /** [isNetwork]: the service could not be reached; [detail] is the technical reason. */
    data class Failed(val isNetwork: Boolean, val detail: String) : PageState<Nothing>

    data class Loaded<T>(val page: T) : PageState<T>
}

/** The scope a view model gets when it is not given one: the same as the default `viewModelScope`. */
internal fun mainViewModelScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

internal fun Exception.toFailed(): PageState.Failed =
    PageState.Failed(isNetwork = this is NetworkException, detail = message ?: javaClass.simpleName)

/**
 * Loads one page with [load] as soon as it is created; [retry] loads it again after a failure.
 * [kind] names the page in the event log (never its id or title).
 */
open class SinglePageViewModel<T>(
    scope: CoroutineScope,
    private val kind: String,
    private val load: suspend () -> T,
) : ViewModel(scope) {
    private val _state = MutableStateFlow<PageState<T>>(PageState.Loading)
    val state: StateFlow<PageState<T>> = _state.asStateFlow()
    private var job: Job? = null

    init {
        start()
    }

    fun retry() {
        if (_state.value is PageState.Failed) start()
    }

    private fun start() {
        job?.cancel()
        _state.value = PageState.Loading
        job = viewModelScope.launch {
            _state.value = try {
                PageState.Loaded(load())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(CATALOG_TAG, "$kind page failed: ${e.javaClass.simpleName}")
                e.toFailed()
            }
        }
    }
}

class AlbumViewModel(catalog: CatalogApi, browseId: String, scope: CoroutineScope = mainViewModelScope()) :
    SinglePageViewModel<AlbumPage>(scope, "Album", { catalog.album(browseId) }) {
    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                AlbumViewModel(app.container.innerTube, createSavedStateHandle().toRoute<AlbumRoute>().browseId)
            }
        }
    }
}

class ArtistViewModel(catalog: CatalogApi, browseId: String, scope: CoroutineScope = mainViewModelScope()) :
    SinglePageViewModel<ArtistPage>(scope, "Artist", { catalog.artist(browseId) }) {
    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                ArtistViewModel(app.container.innerTube, createSavedStateHandle().toRoute<ArtistRoute>().browseId)
            }
        }
    }
}

class ArtistAlbumsViewModel(catalog: CatalogApi, more: ShelfMore.Albums, scope: CoroutineScope = mainViewModelScope()) :
    SinglePageViewModel<List<AlbumItem>>(scope, "Artist albums", { catalog.artistAlbums(more) }) {
    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                val route = createSavedStateHandle().toRoute<ArtistAlbumsRoute>()
                ArtistAlbumsViewModel(app.container.innerTube, ShelfMore.Albums(route.browseId, route.params))
            }
        }
    }
}

/**
 * A service playlist as far as it is loaded. [header] is the first page (title, owner, summary);
 * [songs] and [unavailableCount] cover every page loaded so far.
 */
data class PlaylistContent(
    val header: PlaylistPage,
    val songs: List<Song>,
    val unavailableCount: Int,
    /** For the next page; null when [songs] is the whole playlist. */
    val continuation: String?,
    val loadingMore: Boolean = false,
    /** The last attempt to load the next page failed; [CatalogPlaylistViewModel.loadMore] tries again. */
    val moreFailed: Boolean = false,
    /** "Shuffle" is loading the whole playlist ([CatalogPlaylistViewModel.shuffle]). */
    val shuffling: Boolean = false,
)

/** A service playlist, loaded page by page as the list is scrolled. */
class CatalogPlaylistViewModel(
    private val catalog: CatalogApi,
    private val playlistId: String,
    private val params: String?,
    scope: CoroutineScope = mainViewModelScope(),
) : ViewModel(scope) {
    private val _state = MutableStateFlow<PageState<PlaylistContent>>(PageState.Loading)
    val state: StateFlow<PageState<PlaylistContent>> = _state.asStateFlow()
    private var job: Job? = null

    init {
        start()
    }

    fun retry() {
        if (_state.value is PageState.Failed) start()
    }

    /**
     * Loads the next page, unless there is none or one is already loading. After a failure it
     * tries again; the screen calls it from a "retry" row in that case, and while the end of the
     * list is in view otherwise.
     */
    fun loadMore() {
        val content = (_state.value as? PageState.Loaded)?.page ?: return
        val continuation = content.continuation ?: return
        if (content.loadingMore) return
        _state.value = PageState.Loaded(content.copy(loadingMore = true, moreFailed = false))
        job = viewModelScope.launch {
            try {
                val next = catalog.playlistContinuation(continuation)
                updateContent {
                    it.copy(
                        songs = it.songs + next.songs,
                        unavailableCount = it.unavailableCount + next.unavailableCount,
                        continuation = next.continuation,
                        loadingMore = false,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(CATALOG_TAG, "Playlist page failed: ${e.javaClass.simpleName}")
                updateContent { it.copy(loadingMore = false, moreFailed = true) }
            }
        }
    }

    /** Called after a page was loaded, when the list still shows its end; does nothing after a failure. */
    fun loadMoreIfIdle() {
        val content = (_state.value as? PageState.Loaded)?.page ?: return
        if (!content.moreFailed) loadMore()
    }

    /**
     * "Shuffle": runs [shuffle] with the playlist as loaded now, unless it is running already.
     * [PlaylistContent.shuffling] is set meanwhile. It runs in this page's scope, so closing the
     * page cancels it and no music starts afterwards; leaving the page open in the back stack
     * (another page on top, another tab) does not.
     */
    fun shuffle(shuffle: suspend (PlaylistContent) -> Unit) {
        val content = (_state.value as? PageState.Loaded)?.page ?: return
        if (content.shuffling) return
        updateContent { it.copy(shuffling = true) }
        viewModelScope.launch {
            try {
                shuffle(content)
            } finally {
                updateContent { it.copy(shuffling = false) }
            }
        }
    }

    private fun updateContent(change: (PlaylistContent) -> PlaylistContent) {
        _state.update { state -> if (state is PageState.Loaded) PageState.Loaded(change(state.page)) else state }
    }

    private fun start() {
        job?.cancel()
        _state.value = PageState.Loading
        job = viewModelScope.launch {
            _state.value = try {
                val page = catalog.playlist(playlistId, params)
                PageState.Loaded(PlaylistContent(page, page.songs, page.unavailableCount, page.continuation))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(CATALOG_TAG, "Playlist failed: ${e.javaClass.simpleName}")
                e.toFailed()
            }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                val route = createSavedStateHandle().toRoute<CatalogPlaylistRoute>()
                CatalogPlaylistViewModel(app.container.innerTube, route.playlistId, route.params)
            }
        }
    }
}

internal const val CATALOG_TAG = "Catalog"
