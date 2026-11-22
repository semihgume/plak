package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.playback.EqualizerAvailability
import app.plak.playback.EqualizerCapabilities
import app.plak.playback.EqualizerSettings
import app.plak.playback.EqualizerStore
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The equalizer's settings row and screen. Finds out what the phone's equalizer can do on first
 * use (see [EqualizerStore.probe]); changes apply to the player at once, through the store.
 */
class EqualizerViewModel(private val store: EqualizerStore) : ViewModel() {
    val availability: StateFlow<EqualizerAvailability> = store.availability
    val settings: StateFlow<EqualizerSettings> = store.settings

    init {
        viewModelScope.launch { store.probe() }
    }

    fun setEnabled(on: Boolean) = store.update { it.withEnabled(on) }

    fun selectPreset(index: Int) = withCapabilities { caps -> store.update { it.fittedTo(caps).withPreset(index, caps) } }

    fun setBandLevel(band: Int, level: Int) =
        withCapabilities { caps -> store.update { it.fittedTo(caps).withBandLevel(band, level, caps) } }

    fun reset() = store.update { it.reset() }

    private fun withCapabilities(action: (EqualizerCapabilities) -> Unit) {
        (availability.value as? EqualizerAvailability.Available)?.let { action(it.capabilities) }
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                EqualizerViewModel(app.container.equalizer)
            }
        }
    }
}
