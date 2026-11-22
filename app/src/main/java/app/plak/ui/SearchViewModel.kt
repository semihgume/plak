package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.innertube.AlbumItem
import app.plak.innertube.ArtistItem
import app.plak.innertube.CatalogApi
import app.plak.innertube.CatalogItem
import app.plak.innertube.NetworkException
import app.plak.innertube.PlaylistItem
import app.plak.innertube.SearchFilter
import app.plak.innertube.SearchPage
import app.plak.innertube.SearchSuggestions
import app.plak.innertube.ServiceLink
import app.plak.innertube.ServiceLinks
import app.plak.innertube.Song
import app.plak.search.SearchHistory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** The result tabs, in display order, and the search filters behind each. */
enum class SearchTab(val filters: List<SearchFilter>) {
    SONGS(listOf(SearchFilter.SONGS)),
    ALBUMS(listOf(SearchFilter.ALBUMS)),
    ARTISTS(listOf(SearchFilter.ARTISTS)),

    /** The service's own playlists first, then community playlists. */
    PLAYLISTS(listOf(SearchFilter.FEATURED_PLAYLISTS, SearchFilter.COMMUNITY_PLAYLISTS)),
}

data class SearchError(val isNetwork: Boolean, val detail: String)

/** Whether a loaded tab has more pages, and how loading the next one goes. */
enum class MoreState { NONE, AVAILABLE, LOADING, FAILED }

sealed interface TabState {
    /** Not requested yet for the current query; it loads when the tab is selected. */
    data object NotLoaded : TabState
    data object Loading : TabState
    data class Failed(val error: SearchError) : TabState

    /** [items] has no duplicates; an empty list with [more] NONE means nothing was found. */
    data class Loaded(val items: List<CatalogItem>, val correctedQuery: String?, val more: MoreState) : TabState
}

/** The results of one submitted search. [id] changes with every search, so lists start at the top. */
data class SearchResults(
    val id: Int,
    val query: String,
    val selectedTab: SearchTab,
    val tabs: Map<SearchTab, TabState>,
) {
    fun tab(tab: SearchTab): TabState = tabs[tab] ?: TabState.NotLoaded
}

/** Suggestions for [input] (the trimmed text they were asked for). */
data class SuggestionsUi(val input: String, val queries: List<String>, val items: List<CatalogItem>)

/** A key that is the same for the same catalog item on any page; used to drop repeats. */
fun catalogKey(item: CatalogItem): String = when (item) {
    is Song -> "song:${item.videoId}"
    is AlbumItem -> "album:${item.browseId}"
    is ArtistItem -> "artist:${item.browseId}"
    is PlaylistItem -> "playlist:${item.playlistId}"
}

class SearchViewModel(
    private val catalog: CatalogApi,
    private val searchHistory: SearchHistory,
) : ViewModel() {
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    /** Null until the first search is submitted. */
    private val _results = MutableStateFlow<SearchResults?>(null)
    val results: StateFlow<SearchResults?> = _results.asStateFlow()

    /** The latest suggestions; shown while the field has focus and text. Null when there are none to show. */
    private val _suggestions = MutableStateFlow<SuggestionsUi?>(null)
    val suggestions: StateFlow<SuggestionsUi?> = _suggestions.asStateFlow()

    val history: StateFlow<List<String>> = searchHistory.entries

    private var generation = 0
    private var paging: Map<SearchTab, TabPaging> = emptyMap()
    private val tabJobs = HashMap<SearchTab, Job>()
    private var suggestionJob: Job? = null

    fun onQueryChange(value: String) {
        _query.value = value
        requestSuggestions()
    }

    /** The field gained focus: offer suggestions for the text already in it. */
    fun onFieldFocused() = requestSuggestions()

    /**
     * Runs the text in the field. When the text holds a link of the service, it is not searched
     * nor remembered; the link is returned for the caller to open.
     */
    fun search(): ServiceLink? = submit(_query.value)

    /** Puts [text] in the field and runs it (a tapped suggestion or history entry); see [search]. */
    fun search(text: String): ServiceLink? {
        _query.value = text
        return submit(text)
    }

    fun selectTab(tab: SearchTab) {
        val current = _results.value ?: return
        _results.value = current.copy(selectedTab = tab)
        if (current.tab(tab) == TabState.NotLoaded) loadFirst(tab)
    }

    /** Retry after a tab failed as a whole. */
    fun retry(tab: SearchTab) {
        if (_results.value?.tab(tab) is TabState.Failed) loadFirst(tab)
    }

    /** The list of [tab] nears its end, or the user asked to retry a failed page. */
    fun loadMore(tab: SearchTab) {
        val state = _results.value?.tab(tab) as? TabState.Loaded ?: return
        if (state.more == MoreState.AVAILABLE || state.more == MoreState.FAILED) loadNext(tab)
    }

    fun removeFromHistory(entry: String) = searchHistory.remove(entry)

    fun clearHistory() = searchHistory.clear()

    private fun submit(text: String): ServiceLink? {
        val q = text.trim()
        if (q.isEmpty()) return null
        ServiceLinks.find(q)?.let { link ->
            suggestionJob?.cancel()
            _suggestions.value = null
            return link
        }
        searchHistory.add(q)
        suggestionJob?.cancel()
        tabJobs.values.forEach { it.cancel() }
        tabJobs.clear()
        generation++
        paging = SearchTab.entries.associateWith { tab -> TabPaging(tab.filters.map(::SourcePaging)) }
        val selected = _results.value?.selectedTab ?: SearchTab.SONGS
        _results.value = SearchResults(
            id = generation,
            query = q,
            selectedTab = selected,
            tabs = SearchTab.entries.associateWith { TabState.NotLoaded },
        )
        loadFirst(selected)
        return null
    }

    /** The first page of every source of [tab], requested together. */
    private fun loadFirst(tab: SearchTab) {
        val gen = generation
        val q = _results.value?.query ?: return
        val tabPaging = paging[tab] ?: return
        tabJobs[tab]?.cancel()
        setTab(tab, TabState.Loading)
        tabJobs[tab] = viewModelScope.launch {
            val pages = tabPaging.sources.map { source ->
                async { runCatchingSearch { catalog.search(q, source.filter) } }
            }.map { it.await() }
            if (gen != generation) return@launch
            tabPaging.sources.zip(pages).forEach { (source, page) -> source.first(page) }
            val firstError = pages.firstNotNullOfOrNull { it.exceptionOrNull() }
            if (firstError != null && pages.all { it.isFailure }) {
                setTab(tab, TabState.Failed(errorOf(firstError)))
                return@launch
            }
            publish(tab, tabPaging, MoreState.AVAILABLE)
            // A first page of only repeats (or none at all) is followed by the next one.
            fillUntilNew(tab, tabPaging, gen, shown = tabPaging.visibleItems().size)
        }
    }

    private fun loadNext(tab: SearchTab) {
        val gen = generation
        val tabPaging = paging[tab] ?: return
        tabJobs[tab]?.cancel()
        tabJobs[tab] = viewModelScope.launch {
            fillUntilNew(tab, tabPaging, gen, shown = tabPaging.visibleItems().size, force = true)
        }
    }

    /**
     * Loads further pages until the list grows (a page can hold only repeats) or there is nothing
     * more. Without [force], only continues when nothing is shown yet.
     */
    private suspend fun fillUntilNew(tab: SearchTab, tabPaging: TabPaging, gen: Int, shown: Int, force: Boolean = false) {
        if (!force && shown > 0) return
        repeat(MAX_PAGES_WITHOUT_NEW_ITEMS) {
            val source = tabPaging.next() ?: return publish(tab, tabPaging, MoreState.NONE)
            val continuation = source.continuation ?: return
            publish(tab, tabPaging, MoreState.LOADING)
            val page = runCatchingSearch { catalog.searchContinuation(continuation) }
            if (gen != generation) return
            val loaded = page.getOrNull()
            if (loaded == null) return publish(tab, tabPaging, MoreState.FAILED)
            source.append(loaded)
            publish(tab, tabPaging, MoreState.AVAILABLE)
            if (tabPaging.visibleItems().size > shown) return
        }
    }

    /** Shows what [tabPaging] holds; [more] applies only while a source still has pages. */
    private fun publish(tab: SearchTab, tabPaging: TabPaging, more: MoreState) {
        setTab(
            tab,
            TabState.Loaded(
                items = tabPaging.visibleItems(),
                correctedQuery = tabPaging.correctedQuery(),
                more = if (tabPaging.next() == null) MoreState.NONE else more,
            ),
        )
    }

    private fun setTab(tab: SearchTab, state: TabState) {
        val current = _results.value ?: return
        _results.value = current.copy(tabs = current.tabs + (tab to state))
    }

    private fun requestSuggestions() {
        suggestionJob?.cancel()
        val input = _query.value.trim()
        // A pasted link is opened, not searched: nothing to suggest, and it is not sent anywhere.
        if (input.isEmpty() || ServiceLinks.find(input) != null) {
            _suggestions.value = null
            return
        }
        if (_suggestions.value?.input == input) return
        suggestionJob = viewModelScope.launch {
            delay(SUGGESTION_DELAY_MS)
            val answer = try {
                catalog.searchSuggestions(input)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Suggestions are a convenience: a failure shows nothing.
                SearchSuggestions(emptyList(), emptyList())
            }
            // The text may have changed while the request ran.
            if (_query.value.trim() != input) return@launch
            _suggestions.value = SuggestionsUi(
                input = input,
                queries = answer.queries.distinctBy { it.lowercase() },
                items = answer.items.distinctBy(::catalogKey),
            )
        }
    }

    private suspend fun runCatchingSearch(block: suspend () -> SearchPage): Result<SearchPage> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private fun errorOf(e: Throwable) =
        SearchError(isNetwork = e is NetworkException, detail = e.message ?: e.javaClass.simpleName)

    /** The pages of one search filter loaded so far. */
    private class SourcePaging(val filter: SearchFilter) {
        /** The first page failed: the source is left out and the tab shows the others. */
        var failed = false
        val items = ArrayList<CatalogItem>()
        var continuation: String? = null
        var correctedQuery: String? = null

        /** Replaces whatever an earlier attempt left. */
        fun first(page: Result<SearchPage>) {
            val loaded = page.getOrNull()
            items.clear()
            continuation = null
            failed = loaded == null
            correctedQuery = loaded?.correctedQuery
            if (loaded != null) append(loaded)
        }

        fun append(page: SearchPage) {
            items += page.items
            continuation = page.continuation
        }
    }

    /**
     * The sources of one tab, shown one after the other: a source's items appear only once every
     * source before it has no more pages, so new pages always land at the end of the list.
     */
    private class TabPaging(val sources: List<SourcePaging>) {
        /** The source whose next page comes next, or null when every source is complete. */
        fun next(): SourcePaging? = sources.firstOrNull { !it.failed && it.continuation != null }

        fun visibleItems(): List<CatalogItem> {
            val shown = ArrayList<CatalogItem>()
            for (source in sources) {
                if (source.failed) continue
                shown += source.items
                if (source.continuation != null) break
            }
            return shown.distinctBy(::catalogKey)
        }

        fun correctedQuery(): String? = sources.firstNotNullOfOrNull { it.correctedQuery }
    }

    companion object {
        /** Pause in typing before suggestions are requested. */
        const val SUGGESTION_DELAY_MS = 300L

        /** Pages fetched in a row when they bring nothing new, before waiting for the user to scroll. */
        private const val MAX_PAGES_WITHOUT_NEW_ITEMS = 3

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                SearchViewModel(app.container.innerTube, app.container.searchHistory)
            }
        }
    }
}
