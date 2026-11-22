package app.plak.library

import androidx.room.withTransaction
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** The spans the statistics screen can look at. */
enum class StatsPeriod(val days: Int?) {
    WEEK(7),
    MONTH(30),

    /** Everything the history still holds (see [LibraryRepository.HISTORY_LIMIT]). */
    ALL(null),
}

/**
 * Listening statistics computed from the play history: plays, approximate listening time and the
 * top songs, artists and albums of a [StatsPeriod]. Read-only; the history itself is written
 * through [LibraryRepository].
 */
class ListeningStats internal constructor(
    private val database: PlakDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val dao = database.statsDao()

    suspend fun get(period: StatsPeriod): PeriodStats =
        rankStats(database.withTransaction { dao.songPlays(since(period)) })

    /** The statistics of [period], emitted again after every write to the history or the song cache. */
    fun observe(period: StatsPeriod): Flow<PeriodStats> =
        database.invalidationTracker.createFlow("history", "songs")
            .map { get(period) }
            .distinctUntilChanged()

    private fun since(period: StatsPeriod): Long =
        period.days?.let { clock() - it * DAY_MILLIS } ?: 0L

    private companion object {
        const val DAY_MILLIS = 24L * 60 * 60 * 1000
    }
}
