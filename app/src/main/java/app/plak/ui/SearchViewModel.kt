package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.innertube.InnerTube
import app.plak.innertube.NetworkException
import app.plak.innertube.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface SearchUiState {
    data object Idle : SearchUiState
    data object Loading : SearchUiState
    data class Error(val isNetwork: Boolean, val detail: String) : SearchUiState
    data class Empty(val query: String) : SearchUiState
    data class Results(val songs: List<Song>) : SearchUiState
}

class SearchViewModel(private val innerTube: InnerTube) : ViewModel() {
    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val _state = MutableStateFlow<SearchUiState>(SearchUiState.Idle)
    val state: StateFlow<SearchUiState> = _state.asStateFlow()

    private var lastQuery: String? = null
    private var job: Job? = null

    fun onQueryChange(value: String) {
        _query.value = value
    }

    fun search() {
        val q = _query.value.trim()
        if (q.isEmpty()) return
        lastQuery = q
        job?.cancel()
        job = viewModelScope.launch {
            _state.value = SearchUiState.Loading
            _state.value = try {
                val songs = innerTube.searchSongs(q)
                if (songs.isEmpty()) SearchUiState.Empty(q) else SearchUiState.Results(songs)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SearchUiState.Error(isNetwork = e is NetworkException, detail = e.message ?: e.javaClass.simpleName)
            }
        }
    }

    fun retry() {
        lastQuery?.let {
            _query.value = it
            search()
        }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                SearchViewModel(app.container.innerTube)
            }
        }
    }
}
