package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.diagnostics.AppLog
import app.plak.innertube.NetworkException
import app.plak.library.FollowedArtist
import app.plak.releases.ArtistReleaseCache
import app.plak.releases.ArtistResult
import app.plak.releases.ReleaseFeed
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The "new from your artists" page: the recent releases of every followed artist, loaded when
 * the page opens (one artist page each, through [cache], which limits how many run at once and
 * remembers them for a while). Results show as they arrive. An artist followed while the page is
 * open is loaded then; one unfollowed drops out. An artist that fails leaves the others standing;
 * [retryFailed] tries the failed ones again and [refresh] asks for every artist anew.
 */
class FollowedReleasesViewModel(
    followed: Flow<List<FollowedArtist>>,
    private val cache: ArtistReleaseCache,
    private val currentYear: () -> Int = { LocalDate.now().year },
    scope: CoroutineScope = mainViewModelScope(),
) : ViewModel(scope) {
    /** Null until the followed list is read. */
    private val artists = MutableStateFlow<List<FollowedArtist>?>(null)
    private val results = MutableStateFlow<Map<String, ArtistResult>>(emptyMap())
    private val loading = MutableStateFlow<Set<String>>(emptySet())

    /** Null while the followed list is being read. */
    val state: StateFlow<ReleaseFeed?> =
        combine(artists, results, loading) { list, done, running ->
            list?.let { ReleaseFeed.of(it, done, running, currentYear()) }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    init {
        viewModelScope.launch {
            followed.collect { list ->
                artists.value = list
                list.filter { it.browseId !in results.value && it.browseId !in loading.value }
                    .forEach { load(it.browseId, refresh = false) }
            }
        }
    }

    /** Loads the artists whose last load failed again. */
    fun retryFailed() {
        val failed = artists.value.orEmpty().map { it.browseId }
            .filter { results.value[it] is ArtistResult.Failed && it !in loading.value }
        failed.forEach { load(it, refresh = true) }
    }

    /** Asks for every followed artist anew; what is shown stays until each answer arrives, and if one fails. */
    fun refresh() {
        artists.value.orEmpty().map { it.browseId }
            .filter { it !in loading.value }
            .forEach { load(it, refresh = true) }
    }

    private fun load(artistId: String, refresh: Boolean) {
        loading.update { it + artistId }
        viewModelScope.launch {
            val result = try {
                ArtistResult.Loaded(cache.releases(artistId, refresh))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.w(CATALOG_TAG, "Artist releases failed: ${e.javaClass.simpleName}")
                val earlier = when (val before = results.value[artistId]) {
                    is ArtistResult.Loaded -> before.releases
                    is ArtistResult.Failed -> before.earlier
                    null -> null
                }
                ArtistResult.Failed(e is NetworkException, e.message ?: e.javaClass.simpleName, earlier)
            }
            results.update { it + (artistId to result) }
            loading.update { it - artistId }
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                FollowedReleasesViewModel(app.container.library.followedArtists(), app.container.artistReleases)
            }
        }
    }
}
