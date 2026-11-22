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
import app.plak.innertube.AlbumPage
import app.plak.innertube.ArtistPage
import app.plak.library.AlbumDetails
import app.plak.library.FollowedArtist
import app.plak.library.LibraryRepository
import app.plak.library.SavedAlbum
import app.plak.library.SavedAlbumSummary
import app.plak.sorting.AlbumSort
import app.plak.sorting.AlbumSortKey
import app.plak.sorting.ArtistSort
import app.plak.sorting.ArtistSortKey
import app.plak.sorting.CollectionSortPrefs
import app.plak.sorting.sortedAlbums
import app.plak.sorting.sortedArtists
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Something a saved-album or followed-artist action wants the user to know, shown in the app-wide snackbar. */
sealed interface CollectionEvent {
    data class AlbumSaved(val title: String) : CollectionEvent
    data class AlbumRemoved(val title: String) : CollectionEvent
    data class ArtistFollowed(val name: String) : CollectionEvent
    data class ArtistUnfollowed(val name: String) : CollectionEvent

    /** A library write failed; [detail] is the technical reason. */
    data class Failed(val detail: String) : CollectionEvent
}

/**
 * The saved albums and followed artists as the whole UI sees them: the two library lists, which
 * albums and artists are in the library (for the toggles on the catalog pages), and every write.
 * Scoped to the activity like [LibraryViewModel], so a write started on a page that is then
 * closed still completes.
 */
class CollectionsViewModel(
    private val library: LibraryRepository,
    private val sorts: CollectionSortPrefs,
) : ViewModel() {
    private val whileShown = SharingStarted.WhileSubscribed(5_000)

    /** Null until the first read finishes. */
    private val albums: StateFlow<List<SavedAlbumSummary>?> = library.savedAlbums().stateIn(viewModelScope, whileShown, null)
    private val artists: StateFlow<List<FollowedArtist>?> = library.followedArtists().stateIn(viewModelScope, whileShown, null)

    val albumSort: StateFlow<AlbumSort> = sorts.albumSort
    val artistSort: StateFlow<ArtistSort> = sorts.artistSort

    /** The saved albums in [albumSort] order; null while loading. */
    val savedAlbums: StateFlow<List<SavedAlbumSummary>?> =
        combine(albums, sorts.albumSort) { list, sort -> list?.sortedAlbums(sort) }
            .stateIn(viewModelScope, whileShown, null)

    /** The followed artists in [artistSort] order; null while loading. */
    val followedArtists: StateFlow<List<FollowedArtist>?> =
        combine(artists, sorts.artistSort) { list, sort -> list?.sortedArtists(sort) }
            .stateIn(viewModelScope, whileShown, null)

    /** Browse ids of the saved albums; null while loading, so a toggle can wait instead of guessing. */
    val savedAlbumIds: StateFlow<Set<String>?> =
        albums.map { list -> list?.mapTo(HashSet()) { it.browseId } }.stateIn(viewModelScope, whileShown, null)

    /** Browse ids of the followed artists; null while loading. */
    val followedArtistIds: StateFlow<Set<String>?> =
        artists.map { list -> list?.mapTo(HashSet()) { it.browseId } }.stateIn(viewModelScope, whileShown, null)

    private val _events = Channel<CollectionEvent>(Channel.BUFFERED)
    val events: Flow<CollectionEvent> = _events.receiveAsFlow()

    fun selectAlbumSort(key: AlbumSortKey) = sorts.setAlbumSort(sorts.albumSort.value.select(key))

    fun selectArtistSort(key: ArtistSortKey) = sorts.setArtistSort(sorts.artistSort.value.select(key))

    /** Saves the album as its page shows it, with all its songs; saving again replaces the songs. */
    fun saveAlbum(album: AlbumPage) = write {
        library.saveAlbum(album.toDetails(), album.songs)
        AppLog.i(TAG, "Album saved with ${album.songs.size} songs")
        _events.send(CollectionEvent.AlbumSaved(album.title))
    }

    /** Removes a saved album (and its download). [title] is for the message. */
    fun removeAlbum(browseId: String, title: String) = write {
        if (library.removeAlbum(browseId)) _events.send(CollectionEvent.AlbumRemoved(title))
    }

    fun followArtist(artist: ArtistPage) = write {
        library.followArtist(artist.browseId, artist.name, artist.thumbnailUrl)
        _events.send(CollectionEvent.ArtistFollowed(artist.name))
    }

    fun unfollowArtist(browseId: String, name: String) = write {
        if (library.unfollowArtist(browseId)) _events.send(CollectionEvent.ArtistUnfollowed(name))
    }

    private fun write(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AppLog.e(TAG, "Library write failed: ${e.javaClass.simpleName}", e)
                _events.send(CollectionEvent.Failed(e.message ?: e.javaClass.simpleName))
            }
        }
    }

    companion object {
        private const val TAG = "Library"

        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                CollectionsViewModel(app.container.library, app.container.collectionSorts)
            }
        }
    }
}

/** What the library keeps of an album page. */
internal fun AlbumPage.toDetails() = AlbumDetails(
    browseId = browseId,
    title = title,
    artists = artists,
    artistId = artistId,
    year = year,
    thumbnailUrl = thumbnailUrl,
    playlistId = audioPlaylistId,
)

sealed interface SavedAlbumUiState {
    data object Loading : SavedAlbumUiState

    /** The album is not saved (any more). */
    data object Missing : SavedAlbumUiState

    data class Loaded(val album: SavedAlbum) : SavedAlbumUiState
}

/** Reads one saved album for [SavedAlbumScreen], from the library alone; scoped to that screen. */
class SavedAlbumViewModel(val browseId: String, library: LibraryRepository) : ViewModel() {
    val state: StateFlow<SavedAlbumUiState> = library.savedAlbum(browseId)
        .map { if (it == null) SavedAlbumUiState.Missing else SavedAlbumUiState.Loaded(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SavedAlbumUiState.Loading)

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                SavedAlbumViewModel(createSavedStateHandle().toRoute<SavedAlbumRoute>().browseId, app.container.library)
            }
        }
    }
}
