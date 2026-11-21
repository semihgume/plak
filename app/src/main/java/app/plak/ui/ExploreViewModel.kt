package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.diagnostics.AppLog
import app.plak.innertube.CatalogApi
import app.plak.innertube.Shelf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The home page's shelves as far as they are loaded. */
data class ExploreContent(
    val shelves: List<Shelf>,
    val continuation: String?,
    /** Counts the successful loads of the first page; the screen scrolls to the top when it changes. */
    val generation: Int,
    val loadingMore: Boolean = false,
    /** The last attempt to load more shelves failed; [ExploreViewModel.loadMore] tries again. */
    val moreFailed: Boolean = false,
    /** A refresh is running; the old shelves stay on screen until it finishes. */
    val refreshing: Boolean = false,
    /** The last refresh failed; the shelves are the ones from before it. */
    val refreshFailed: Boolean = false,
)

/**
 * The Explore tab: the service's home page, loaded when the tab is first shown and extended as
 * it is scrolled. Scoped to the tab's root entry, so switching tabs keeps the shelves.
 */
class ExploreViewModel(
    private val catalog: CatalogApi,
    scope: CoroutineScope = mainViewModelScope(),
) : ViewModel(scope) {
    private val _state = MutableStateFlow<PageState<ExploreContent>>(PageState.Loading)
    val state: StateFlow<PageState<ExploreContent>> = _state.asStateFlow()

    /** The first-page load or the next-page load, whichever runs; a refresh cancels either. */
    private var job: Job? = null
    private var generation = 0

    init {
        loadFirst()
    }

    /** Loads the first page again after it failed. */
    fun retry() {
        if (_state.value is PageState.Failed) loadFirst()
    }

    /**
     * Loads the home page anew. The current shelves stay until the new ones arrive; if that
     * fails they are kept and the screen says so.
     */
    fun refresh() {
        val content = (_state.value as? PageState.Loaded)?.page
        if (content == null) {
            if (_state.value is PageState.Failed) loadFirst()
            return
        }
        if (content.refreshing) return
        job?.cancel()
        _state.value = PageState.Loaded(
            content.copy(refreshing = true, refreshFailed = false, loadingMore = false),
        )
        job = viewModelScope.launch {
            try {
                val home = catalog.home()
                generation++
                _state.value = PageState.Loaded(ExploreContent(home.shelves, home.continuation, generation))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(CATALOG_TAG, "Home refresh failed: ${e.javaClass.simpleName}")
                val current = (_state.value as? PageState.Loaded)?.page ?: return@launch
                _state.value = PageState.Loaded(current.copy(refreshing = false, refreshFailed = true))
            }
        }
    }

    /** Loads more shelves, unless there are none or a load or refresh is running. Also retries after a failure. */
    fun loadMore() {
        val content = (_state.value as? PageState.Loaded)?.page ?: return
        val continuation = content.continuation ?: return
        if (content.loadingMore || content.refreshing) return
        _state.value = PageState.Loaded(content.copy(loadingMore = true, moreFailed = false))
        job = viewModelScope.launch {
            try {
                val next = catalog.homeContinuation(continuation)
                val current = (_state.value as? PageState.Loaded)?.page ?: return@launch
                _state.value = PageState.Loaded(
                    current.copy(
                        shelves = current.shelves + next.shelves,
                        continuation = next.continuation,
                        loadingMore = false,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(CATALOG_TAG, "Home page continuation failed: ${e.javaClass.simpleName}")
                val current = (_state.value as? PageState.Loaded)?.page ?: return@launch
                _state.value = PageState.Loaded(current.copy(loadingMore = false, moreFailed = true))
            }
        }
    }

    /** Called while the end of the list is in view: like [loadMore], but does not retry a failure by itself. */
    fun loadMoreIfIdle() {
        val content = (_state.value as? PageState.Loaded)?.page ?: return
        if (!content.moreFailed) loadMore()
    }

    private fun loadFirst() {
        job?.cancel()
        _state.value = PageState.Loading
        job = viewModelScope.launch {
            _state.value = try {
                val home = catalog.home()
                generation++
                PageState.Loaded(ExploreContent(home.shelves, home.continuation, generation))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(CATALOG_TAG, "Home page failed: ${e.javaClass.simpleName}")
                e.toFailed()
            }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                ExploreViewModel(app.container.innerTube)
            }
        }
    }
}
