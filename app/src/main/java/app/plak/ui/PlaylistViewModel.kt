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
import app.plak.library.PlaylistWithSongs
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
class PlaylistViewModel(val playlistId: Long, library: LibraryRepository) : ViewModel() {
    val state: StateFlow<PlaylistUiState> = library.playlist(playlistId)
        .map { if (it == null) PlaylistUiState.Missing else PlaylistUiState.Loaded(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PlaylistUiState.Loading)

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                PlaylistViewModel(createSavedStateHandle().toRoute<PlaylistRoute>().id, app.container.library)
            }
        }
    }
}
