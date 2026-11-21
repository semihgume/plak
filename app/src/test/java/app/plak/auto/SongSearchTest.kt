package app.plak.auto

import app.plak.innertube.NetworkException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SongSearchTest {
    private var now = 0L
    private var calls = 0
    private var fail = false

    @Test
    fun sameQueryIsSearchedOnceFailuresAreRetriedOldResultsExpire() = runBlocking {
        // Like the service's scope: a failed search must not cancel anything else.
        val supervised = CoroutineScope(coroutineContext.minusKey(Job) + SupervisorJob())
        val search = LibrarySessionCallback.SongSearch(supervised, { now }) { query ->
            calls++
            delay(10)
            if (fail) throw NetworkException("offline")
            listOf(testSong(query.length))
        }
        val a = search.start("abc")
        val b = search.start(" abc ")
        assertSame(a, b)
        assertEquals(listOf(testSong(3)), a.await())
        assertEquals(1, calls)

        fail = true
        val failed = search.start("de")
        assertTrue(runCatching { failed.await() }.exceptionOrNull() is NetworkException)
        fail = false
        assertEquals(listOf(testSong(2)), search.search("de"))
        assertEquals(3, calls)

        now += 6 * 60_000L
        search.search("abc")
        assertEquals(4, calls)
    }
}
