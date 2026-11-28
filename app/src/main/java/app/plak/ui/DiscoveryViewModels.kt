package app.plak.ui

import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.toRoute
import app.plak.PlakApp
import app.plak.innertube.CatalogApi
import app.plak.innertube.CatalogItem
import app.plak.innertube.MoodsPage
import app.plak.innertube.ShelfMore
import app.plak.innertube.ShelvesPage
import app.plak.innertube.Song
import kotlinx.coroutines.CoroutineScope

/*
 * View models of the discovery pages opened from the top of the Explore tab: the moods & genres
 * index, a mood or genre category, the charts, the new releases, and the full grid behind a
 * new-releases shelf. Each loads its page once, like the other catalog pages, through the app's
 * [DiscoveryCache], so a page opened again within minutes comes from memory; the requests read and
 * parse their answer off the main thread themselves.
 */

class MoodsViewModel(
    catalog: CatalogApi,
    scope: CoroutineScope = mainViewModelScope(),
    cache: DiscoveryCache = DiscoveryCache(SystemClock::elapsedRealtime),
) : SinglePageViewModel<MoodsPage>(scope, "Moods", { cache.get("Moods") { catalog.moodsAndGenres() } }) {
    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer { MoodsViewModel(catalog(), cache = discoveryCache()) }
        }
    }
}

/** A page of shelves: a mood or genre category, the charts or the new releases. */
class ShelvesPageViewModel(
    kind: String,
    load: suspend () -> ShelvesPage,
    scope: CoroutineScope = mainViewModelScope(),
) : SinglePageViewModel<ShelvesPage>(scope, kind, load) {
    companion object {
        fun category(
            catalog: CatalogApi,
            params: String,
            scope: CoroutineScope = mainViewModelScope(),
            cache: DiscoveryCache = DiscoveryCache(SystemClock::elapsedRealtime),
        ) = ShelvesPageViewModel("Mood category", { cache.get("Mood category", params) { catalog.moodCategory(params) } }, scope)

        fun charts(
            catalog: CatalogApi,
            scope: CoroutineScope = mainViewModelScope(),
            cache: DiscoveryCache = DiscoveryCache(SystemClock::elapsedRealtime),
        ) = ShelvesPageViewModel("Charts", { cache.get("Charts") { catalog.charts() } }, scope)

        fun newReleases(
            catalog: CatalogApi,
            scope: CoroutineScope = mainViewModelScope(),
            cache: DiscoveryCache = DiscoveryCache(SystemClock::elapsedRealtime),
        ) = ShelvesPageViewModel("New releases", { cache.get("New releases") { catalog.newReleases() } }, scope)

        val CategoryFactory: ViewModelProvider.Factory = viewModelFactory {
            initializer { category(catalog(), createSavedStateHandle().toRoute<MoodCategoryRoute>().params, cache = discoveryCache()) }
        }
        val ChartsFactory: ViewModelProvider.Factory = viewModelFactory {
            initializer { charts(catalog(), cache = discoveryCache()) }
        }
        val NewReleasesFactory: ViewModelProvider.Factory = viewModelFactory {
            initializer { newReleases(catalog(), cache = discoveryCache()) }
        }
    }
}

class CardGridViewModel(
    catalog: CatalogApi,
    more: ShelfMore.Grid,
    scope: CoroutineScope = mainViewModelScope(),
    cache: DiscoveryCache = DiscoveryCache(SystemClock::elapsedRealtime),
) : SinglePageViewModel<List<CatalogItem>>(
    scope,
    "Card grid",
    { cache.get("Card grid", "${more.browseId}|${more.params}") { catalog.cardGrid(more) } },
) {
    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val route = createSavedStateHandle().toRoute<CardGridRoute>()
                CardGridViewModel(catalog(), ShelfMore.Grid(route.browseId, route.params), cache = discoveryCache())
            }
        }
    }
}

private fun CreationExtras.catalog(): CatalogApi =
    (this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp).container.innerTube

private fun CreationExtras.discoveryCache(): DiscoveryCache =
    (this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp).container.discoveryCache

/**
 * The title of a discovery page: the page's own once it is loaded, else the one it was opened
 * with (the button or shelf title), so the bar is not blank while loading.
 */
fun discoveryTitle(openedWith: String, state: PageState<ShelvesPage>): String =
    (state as? PageState.Loaded)?.page?.title?.takeIf { it.isNotBlank() } ?: openedWith

/** What a tap on the card at [index] of a grid does: open its page, or play the grid's songs from it. */
sealed interface CardTap {
    data class Open(val route: Any) : CardTap

    data class Play(val songs: List<Song>, val index: Int) : CardTap
}

fun cardTap(items: List<CatalogItem>, index: Int): CardTap {
    val item = items[index]
    item.route()?.let { return CardTap.Open(it) }
    val songs = items.filterIsInstance<Song>()
    return CardTap.Play(songs, songs.indexOf(item).coerceAtLeast(0))
}
