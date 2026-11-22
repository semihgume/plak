package app.plak.artwork

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkPlannerTest {
    private val album = "https://lh3.googleusercontent.com/cover=w120-h120-l90-rj"
    private val albumOtherSize = "https://lh3.googleusercontent.com/cover=w544-h544-l90-rj"
    private val other = "https://lh3.googleusercontent.com/other=w60-h60-l90-rj"
    private val video = "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg?sqp=-oaymwE&rs=AOn4"

    @Test
    fun theKeptImageIsTheFullPlayerSizeOfTheSameImage() {
        assertEquals("https://lh3.googleusercontent.com/cover=w1080-h1080-l90-rj", ArtworkPlanner.sourceUrl(album))
        assertEquals("https://yt3.ggpht.com/a=s1080", ArtworkPlanner.sourceUrl("https://yt3.ggpht.com/a=s88"))
        // Video thumbnails have no size option and are kept as served.
        assertEquals(video, ArtworkPlanner.sourceUrl(video))
    }

    @Test
    fun everySizeOfOneImageHasOneFileName() {
        val name = ArtworkPlanner.fileName(album)
        assertNotNull(name)
        assertEquals(name, ArtworkPlanner.fileName(albumOtherSize))
        assertEquals(name, ArtworkPlanner.fileName(ArtworkPlanner.sourceUrl(album)))
        assertFalse(name == ArtworkPlanner.fileName(other))
        assertTrue(ArtworkPlanner.isFileName(name!!))
        assertFalse(ArtworkPlanner.isFileName("$name.tmp"))
        assertFalse(ArtworkPlanner.isFileName("x"))
    }

    @Test
    fun onlyTheServiceImageHostsOverHttpsAreKept() {
        assertNull(ArtworkPlanner.sourceUrl(null))
        assertNull(ArtworkPlanner.sourceUrl("https://example.com/cover=w120-h120"))
        assertNull(ArtworkPlanner.sourceUrl("http://lh3.googleusercontent.com/cover=w120-h120"))
        assertNull(ArtworkPlanner.sourceUrl("https://evil.example#.ytimg.com/x.jpg"))
        assertNull(ArtworkPlanner.fileName("file:///data/data/app.plak/files/artwork/abc"))
    }

    @Test
    fun songsSharingAnImageWantOneFile() {
        val wanted = ArtworkPlanner.wanted(listOf(album, albumOtherSize, null, other, video, "https://example.com/x", album))
        assertEquals(3, wanted.size)
        assertEquals(
            setOf(ArtworkPlanner.sourceUrl(album), ArtworkPlanner.sourceUrl(other), video),
            wanted.values.toSet(),
        )
        assertEquals(wanted.keys, wanted.values.map { ArtworkPlanner.fileName(it) }.toSet())
    }

    @Test
    fun missingImagesAreFetchedAndUnusedOnesDeleted() {
        val wanted = ArtworkPlanner.wanted(listOf(album, other))
        val a = ArtworkPlanner.fileName(album)!!
        val o = ArtworkPlanner.fileName(other)!!
        val stale = ArtworkPlanner.fileName(video)!!
        val plan = ArtworkPlanner.plan(wanted, present = setOf(a, stale), retryNotBefore = emptyMap(), now = 0, mayFetch = true)
        assertEquals(listOf(o to ArtworkPlanner.sourceUrl(other)!!), plan.fetch)
        assertEquals(listOf(stale), plan.delete)
        assertNull(plan.nextRetryAt)

        // Carried out, the plan is empty.
        val after = ArtworkPlanner.plan(wanted, present = setOf(a, o), retryNotBefore = emptyMap(), now = 0, mayFetch = true)
        assertTrue(after.fetch.isEmpty() && after.delete.isEmpty())
    }

    @Test
    fun withoutAllowedNetworkNothingIsFetchedButUnusedImagesAreStillDeleted() {
        val stale = ArtworkPlanner.fileName(video)!!
        val plan = ArtworkPlanner.plan(ArtworkPlanner.wanted(listOf(album)), setOf(stale), emptyMap(), now = 0, mayFetch = false)
        assertTrue(plan.fetch.isEmpty())
        assertEquals(listOf(stale), plan.delete)
    }

    @Test
    fun nothingWantedDeletesEverything() {
        val present = setOf(ArtworkPlanner.fileName(album)!!, ArtworkPlanner.fileName(other)!!)
        val plan = ArtworkPlanner.plan(emptyMap(), present, emptyMap(), now = 0, mayFetch = true)
        assertEquals(present.sorted(), plan.delete)
    }

    @Test
    fun aFailedImageWaitsForItsRetryTime() {
        val wanted = ArtworkPlanner.wanted(listOf(album, other))
        val a = ArtworkPlanner.fileName(album)!!
        val waiting = mapOf(a to 1_000L)
        val early = ArtworkPlanner.plan(wanted, emptySet(), waiting, now = 500, mayFetch = true)
        assertEquals(listOf(ArtworkPlanner.fileName(other)), early.fetch.map { it.first })
        assertEquals(1_000L, early.nextRetryAt)

        val due = ArtworkPlanner.plan(wanted, emptySet(), waiting, now = 1_000, mayFetch = true)
        assertEquals(2, due.fetch.size)
        assertNull(due.nextRetryAt)
    }

    @Test
    fun retriesBackOffUpToTheLastDelay() {
        val delays = ArtworkPlanner.RETRY_DELAYS_MS
        assertEquals(delays[0], ArtworkPlanner.retryDelayMs(1))
        assertEquals(delays[1], ArtworkPlanner.retryDelayMs(2))
        assertEquals(delays.last(), ArtworkPlanner.retryDelayMs(50))
        assertEquals(delays[0], ArtworkPlanner.retryDelayMs(0))
    }
}
