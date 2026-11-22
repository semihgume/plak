package app.plak.library

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ListeningStatsTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 100 * day
    private lateinit var db: PlakDatabase
    private lateinit var repo: LibraryRepository
    private lateinit var stats: ListeningStats

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        repo = LibraryRepository(db, TestClock())
        stats = ListeningStats(db) { now }
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `periods cut the history by play time`() = runBlocking<Unit> {
        repo.recordPlay(song("a"), playedAt = now - 2 * day)
        repo.recordPlay(song("a"), playedAt = now - 20 * day)
        repo.recordPlay(song("b"), playedAt = now - 60 * day)

        assertEquals(1, stats.get(StatsPeriod.WEEK).plays)
        assertEquals(2, stats.get(StatsPeriod.MONTH).plays)
        val all = stats.get(StatsPeriod.ALL)
        assertEquals(3, all.plays)
        assertEquals(listOf("a", "b"), all.topSongs.map { it.song.videoId })
        assertEquals(listOf(2, 1), all.topSongs.map { it.plays })
    }

    @Test
    fun `an empty history gives empty stats`() = runBlocking<Unit> {
        assertEquals(PeriodStats.EMPTY, stats.get(StatsPeriod.ALL))
    }

    @Test
    fun `listening time uses the song durations`() = runBlocking<Unit> {
        // song("a") has duration 3:01
        repo.recordPlay(song("a"), playedAt = now - day)
        repo.recordPlay(song("a"), playedAt = now - day + 1)
        assertEquals(2 * 181L, stats.get(StatsPeriod.WEEK).listeningSeconds)
    }

    @Test
    fun `observe emits again after a play is recorded`() = runBlocking<Unit> {
        val recorder = FlowRecorder(kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO), stats.observe(StatsPeriod.ALL))
        try {
            assertEquals(0, recorder.next().plays)
            repo.recordPlay(song("a"), playedAt = now - day)
            assertEquals(1, recorder.next().plays)
        } finally {
            recorder.cancel()
        }
    }
}
