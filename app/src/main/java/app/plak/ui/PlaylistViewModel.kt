package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.toRoute
import app.plak.PlakApp
import app.plak.library.LibraryRepository
import app.plak.library.PlaylistEntry
import app.plak.library.PlaylistWithSongs
import app.plak.sorting.ListSortPrefs
import app.plak.sorting.SongListId
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

sealed interface PlaylistUiState {
    data object Loading : PlaylistUiState
    /** The playlist does not exist (any more). */
    data object Missing : PlaylistUiState
    data class Loaded(val playlist: PlaylistWithSongs) : PlaylistUiState
}

/**
 * Reads one playlist for [PlaylistScreen]; scoped to that screen's back stack entry. Writes go
 * through the activity's [LibraryViewModel] so they finish even if the screen closes.
 */
class PlaylistViewModel(val playlistId: Long, library: LibraryRepository, sorts: ListSortPrefs) : ViewModel() {
    val state: StateFlow<PlaylistUiState> = library.playlist(playlistId)
        .map { if (it == null) PlaylistUiState.Missing else PlaylistUiState.Loaded(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlaylistUiState.Loading)

    /** The entries in the order chosen for this playlist, and the search inside it. */
    val entries: SortedSongList<PlaylistEntry> = SortedSongList(
        viewModelScope,
        SongListId.Playlist(playlistId),
        state.map { (it as? PlaylistUiState.Loaded)?.playlist?.entries },
        sorts,
        library.playStats(),
        song = { it.song },
        addedAt = { it.addedAt },
    )

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                PlaylistViewModel(
                    createSavedStateHandle().toRoute<PlaylistRoute>().id,
                    app.container.library,
                    app.container.listSorts,
                )
            }
        }
    }
}
