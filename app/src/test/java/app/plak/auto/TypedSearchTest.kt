package app.plak.auto

import app.plak.innertube.CatalogItem
import app.plak.innertube.NetworkException
import app.plak.innertube.SearchFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs on the test scheduler (virtual time) with the real song and catalog searches in front of
 * a fake network, so the requests counted are the ones the car's typing would cause.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TypedSearchTest {
    private val songRequests = mutableListOf<String>()
    private val catalogRequests = mutableListOf<String>()
    private val announced = mutableListOf<Triple<String, String, Int>>()
    private val notes = mutableListOf<String>()
    private var offline = false

    private class Searches(val songs: LibrarySessionCallback.SongSearch, val typed: TypedSearch<String>)

    private fun TestScope.searches(): Searches {
        // Like the service's scope: a failed search must not cancel anything else (or fail the test).
        val scope = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext[Job]))
        val clock = { testScheduler.currentTime }
        val songs = LibrarySessionCallback.SongSearch(scope, clock) { query ->
            songRequests += query
            delay(NETWORK_MS)
            if (offline) throw NetworkException("offline")
            listOf(testSong(1), testSong(2))
        }
        val catalog = CatalogSearch(scope, clock, search = { query, filter ->
            catalogRequests += query
            delay(NETWORK_MS)
            catalogAnswer(filter)
        })
        return Searches(songs, TypedSearch(scope, songs::start, catalog::start) { note -> notes += note })
    }

    private fun catalogAnswer(filter: SearchFilter): List<CatalogItem> = when (filter) {
        SearchFilter.ALBUMS -> listOf(albumItem(1))
        SearchFilter.ARTISTS -> listOf(artistItem(1))
        SearchFilter.FEATURED_PLAYLISTS -> listOf(playlistItem(1))
        else -> error("not asked for: $filter")
    }

    private fun Searches.type(controller: String, query: String) =
        typed.submit(controller, query) { count -> announced += Triple(controller, query, count) }

    /** Lets [ms] pass and runs everything due by then. */
    private fun TestScope.wait(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun rapidTypingSearchesOnlyTheLastQuery() = runTest {
        val searches = searches()
        for (query in listOf("t", "ta", "tar", "tark", "tarka", "tarkan")) {
            searches.type(CAR, query)
            wait(KEYSTROKE_MS)
        }
        wait(TypedSearch.PAUSE_MS - KEYSTROKE_MS - 1)
        assertEquals(emptyList<String>(), songRequests + catalogRequests)
        wait(1)
        // One song request and one per catalog kind, all for the words the typing stopped at.
        assertEquals(listOf("tarkan"), songRequests)
        assertEquals(List(3) { "tarkan" }, catalogRequests)
        assertEquals(listOf("car search for a 6-character query; 5 typed before it not searched"), notes)
    }

    @Test
    fun theLastQueryIsAnnouncedWithAllItsResults() = runTest {
        val searches = searches()
        searches.type(CAR, "tark")
        wait(KEYSTROKE_MS)
        searches.type(CAR, "tarkan")
        wait(TypedSearch.PAUSE_MS + NETWORK_MS - 1)
        assertEquals(emptyList<Any>(), announced)
        wait(1)
        // Two songs, an album, an artist and a playlist; the replaced query is not announced.
        assertEquals(listOf(Triple(CAR, "tarkan", 5)), announced)
    }

    @Test
    fun aPauseLongEnoughSearchesWhatWasTypedAndMoreTypingDoesNotDropIt() = runTest {
        val searches = searches()
        searches.type(CAR, "tar")
        wait(TypedSearch.PAUSE_MS)
        assertEquals(listOf("tar"), songRequests)
        // Typing on while the requests for "tar" are under way.
        searches.type(CAR, "tark")
        wait(NETWORK_MS)
        assertEquals(listOf(Triple(CAR, "tar", 5)), announced)
        wait(TypedSearch.PAUSE_MS - NETWORK_MS)
        assertEquals(listOf("tar", "tark"), songRequests)
        wait(NETWORK_MS)
        assertEquals(listOf(Triple(CAR, "tar", 5), Triple(CAR, "tark", 5)), announced)
        assertEquals(emptyList<String>(), notes)
    }

    @Test
    fun aFailedSearchIsStillAnnounced() = runTest {
        offline = true
        val searches = searches()
        searches.type(CAR, "tarkan")
        wait(TypedSearch.PAUSE_MS + NETWORK_MS)
        assertEquals(listOf(Triple(CAR, "tarkan", 0)), announced)
    }

    @Test
    fun voiceSearchIsNotDelayedAndSharesItsResultWithTheTypedSearch() = runTest {
        val searches = searches()
        searches.type(CAR, "tarkan")
        val voice = async { searches.songs.search("tarkan") }
        wait(NETWORK_MS)
        assertTrue(voice.isCompleted)
        assertEquals(2, voice.await().size)
        assertEquals(listOf("tarkan"), songRequests)
        wait(TypedSearch.PAUSE_MS)
        // The car's search found the songs already there; only the catalog kinds were asked.
        assertEquals(listOf("tarkan"), songRequests)
        assertEquals(3, catalogRequests.size)
        assertEquals(listOf(Triple(CAR, "tarkan", 5)), announced)
    }

    @Test
    fun oneControllersTypingDoesNotReplaceAnothersQuery() = runTest {
        val searches = searches()
        searches.type(CAR, "abc")
        wait(KEYSTROKE_MS)
        searches.type(OTHER, "xyz")
        wait(TypedSearch.PAUSE_MS + NETWORK_MS)
        assertEquals(listOf("abc", "xyz"), songRequests)
        assertEquals(setOf(Triple(CAR, "abc", 5), Triple(OTHER, "xyz", 5)), announced.toSet())
    }

    @Test
    fun aBlankQueryReplacesTheWaitingOneAndIsNotSearched() = runTest {
        val searches = searches()
        searches.type(CAR, "abc")
        wait(KEYSTROKE_MS)
        searches.type(CAR, "  ")
        wait(2 * TypedSearch.PAUSE_MS + NETWORK_MS)
        assertEquals(emptyList<String>(), songRequests + catalogRequests)
        assertFalse(announced.any())
    }

    private companion object {
        const val CAR = "car"
        const val OTHER = "other"
        const val KEYSTROKE_MS = 250L
        const val NETWORK_MS = 300L
    }
}
