package app.plak.auto

import app.plak.innertube.CatalogItem
import app.plak.innertube.NetworkException
import app.plak.innertube.SearchFilter
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CatalogSearchTest {
    private var now = 0L
    private val requests = mutableListOf<Pair<String, SearchFilter>>()
    private val failures = mutableListOf<Pair<String, String?>>()

    /** Per kind: how long the answer takes and what it is (or throws). */
    private var answer: suspend (SearchFilter) -> List<CatalogItem> = { filter ->
        when (filter) {
            SearchFilter.ALBUMS -> (1..10).map(::albumItem)
            SearchFilter.ARTISTS -> listOf(artistItem(1), artistItem(1), artistItem(2))
            SearchFilter.FEATURED_PLAYLISTS -> listOf(playlistItem(1))
            else -> error("not asked for: $filter")
        }
    }

    private fun TestScope.search() = CatalogSearch(
        backgroundScope,
        clock = { now },
        search = { query, filter ->
            requests += query to filter
            answer(filter)
        },
        onFailure = { kind, error -> failures += kind to error?.javaClass?.simpleName },
    )

    @Test
    fun albumsArtistsAndPlaylistsAreCappedToAFewDistinctItemsEach() = runTest {
        val results = search().start("daft punk").await()
        assertEquals((1..CatalogSearch.PER_KIND).map(::albumItem), results.albums)
        assertEquals(listOf(artistItem(1), artistItem(2)), results.artists)
        assertEquals(listOf(playlistItem(1)), results.playlists)
        assertTrue(results.complete)
        assertEquals(CatalogSearch.PER_KIND + 3, results.size)
        // The service's own playlists; community playlists are not asked for.
        assertEquals(
            setOf("daft punk" to SearchFilter.ALBUMS, "daft punk" to SearchFilter.ARTISTS, "daft punk" to SearchFilter.FEATURED_PLAYLISTS),
            requests.toSet(),
        )
    }

    @Test
    fun theKindsAreRequestedInParallel() = runTest {
        answer = { delay(1_000); emptyList() }
        search().start("x").await()
        assertEquals(1_000L, testScheduler.currentTime)
    }

    @Test
    fun aFailingKindIsLeftOutWithoutFailingTheOthers() = runTest {
        val normal = answer
        answer = { filter -> if (filter == SearchFilter.ARTISTS) throw NetworkException("offline") else normal(filter) }
        val results = search().start("x").await()
        assertEquals(emptyList<Any>(), results.artists)
        assertEquals(CatalogSearch.PER_KIND, results.albums.size)
        assertEquals(1, results.playlists.size)
        assertFalse(results.complete)
        assertEquals(listOf("artists" to "NetworkException"), failures)
    }

    @Test
    fun aSlowKindIsLeftOutAfterTheTimeout() = runTest {
        val normal = answer
        answer = { filter ->
            if (filter == SearchFilter.ALBUMS) delay(60_000)
            normal(filter)
        }
        val results = search().start("x").await()
        assertEquals(CatalogSearch.TIMEOUT_MS, testScheduler.currentTime)
        assertEquals(emptyList<Any>(), results.albums)
        assertEquals(2, results.artists.size)
        assertFalse(results.complete)
        assertEquals(listOf("albums" to null), failures)
    }

    @Test
    fun resultsAreSharedPerQueryAndExpire() = runTest {
        val search = search()
        val a = search.start("abc")
        assertSame(a, search.start(" abc "))
        a.await()
        assertEquals(3, requests.size)
        now += CatalogSearch.MAX_AGE_MS
        search.start("abc").await()
        assertEquals(3, requests.size)
        now += 1
        search.start("abc").await()
        assertEquals(6, requests.size)
    }

    @Test
    fun resultsMissingAKindAreKeptOnlyBriefly() = runTest {
        val normal = answer
        var offline = true
        answer = { filter -> if (offline) throw NetworkException("offline") else normal(filter) }
        val search = search()
        assertEquals(0, search.start("abc").await().size)
        // The car's next page of the same search: the same (empty) answer.
        now += CatalogSearch.PARTIAL_MAX_AGE_MS
        assertEquals(0, search.start("abc").await().size)
        assertEquals(3, requests.size)
        offline = false
        now += 1
        assertEquals(CatalogSearch.PER_KIND + 3, search.start("abc").await().size)
        assertEquals(6, requests.size)
    }

    @Test
    fun aBlankQueryAsksNothing() = runTest {
        assertEquals(CatalogSearch.Results.EMPTY, search().start("  ").await())
        assertTrue(requests.isEmpty())
    }
}
