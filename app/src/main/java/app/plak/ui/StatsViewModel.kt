package app.plak.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.plak.PlakApp
import app.plak.library.ListeningStats
import app.plak.library.PeriodStats
import app.plak.library.StatsPeriod
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * What the statistics screen shows: the chosen [period] and its figures, null while they load.
 * [stats] is the figures of [period] only: a period change shows the loading state, never the
 * previous period's numbers under the new chip.
 */
data class StatsUiState(val period: StatsPeriod, val stats: PeriodStats?)

class StatsViewModel(private val listening: ListeningStats) : ViewModel() {
    private val period = MutableStateFlow(StatsPeriod.MONTH)

    @OptIn(ExperimentalCoroutinesApi::class)
    val state: StateFlow<StatsUiState> = period.flatMapLatest { chosen ->
        flow {
            emit(StatsUiState(chosen, null))
            emitAll(listening.observe(chosen).map { StatsUiState(chosen, it) })
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StatsUiState(period.value, null))

    fun select(chosen: StatsPeriod) {
        period.value = chosen
    }

    companion object {
        val Factory: ViewModelProvider.Factory = viewModelFactory {
            initializer {
                val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as PlakApp
                StatsViewModel(app.container.listeningStats)
            }
        }
    }
}

/** [seconds] rounded to whole minutes, as hours and the minutes left over. */
fun listeningHoursMinutes(seconds: Long): Pair<Long, Long> {
    val minutes = (seconds + 30) / 60
    return minutes / 60 to minutes % 60
}
