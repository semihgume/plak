package app.plak.releases

import app.plak.innertube.AlbumItem
import app.plak.library.FollowedArtist
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseFeedTest {
    private fun album(id: String, year: String?, type: String? = null) = AlbumItem(id, "T-$id", "", year, type, "https://img/$id")

    private fun artist(id: String, name: String = "Artist $id") = FollowedArtist(id, name, null, 0L)

    @Test
    fun `only this year and last year count, newest year first, page order within an artist`() {
        val releases = ReleaseFeed.select(
            listOf(
                "A" to listOf(
                    album("a1", "2025"),
                    album("a2", "2026"),
                    album("a3", "2024"),
                    album("a4", null),
                    album("a5", "2026", "Single"),
                ),
            ),
            currentYear = 2026,
        )
        assertEquals(listOf("a2", "a5", "a1"), releases.map { it.browseId })
        with(releases[1]) {
            assertEquals("T-a5", title)
            assertEquals("Single", type)
            assertEquals(2026, year)
            assertEquals("https://img/a5", thumbnailUrl)
            assertEquals(listOf("A"), artists)
        }
    }

    @Test
    fun `in January last year still counts`() {
        val releases = ReleaseFeed.select(listOf("A" to listOf(album("a1", "2026"), album("a2", "2025"))), currentYear = 2027)
        assertEquals(listOf("a1"), releases.map { it.browseId })
        assertEquals(2026, ReleaseFeed.fromYear(2027))
    }

    @Test
    fun `artists are interleaved within a year so one artist does not bury the others`() {
        val releases = ReleaseFeed.select(
            listOf(
                "A" to listOf(album("a1", "2026"), album("a2", "2026"), album("a3", "2026"), album("a4", "2025")),
                "B" to listOf(album("b1", "2026"), album("b2", "2025")),
            ),
            currentYear = 2026,
        )
        assertEquals(listOf("a1", "b1", "a2", "a3", "a4", "b2"), releases.map { it.browseId })
    }

    @Test
    fun `a release of two followed artists is listed once, naming both in followed order`() {
        val releases = ReleaseFeed.select(
            listOf(
                "A" to listOf(album("x", "2025"), album("a1", "2026")),
                "B" to listOf(album("b1", "2026"), album("x", "2025")),
                "C" to listOf(album("x", "2025")),
            ),
            currentYear = 2026,
        )
        assertEquals(listOf("a1", "b1", "x"), releases.map { it.browseId })
        assertEquals(listOf("A", "B", "C"), releases.last().artists)
    }

    @Test
    fun `a year that is not a plain number is left out rather than guessed`() {
        val releases = ReleaseFeed.select(listOf("A" to listOf(album("a1", "2026 "), album("a2", "26"), album("a3", "Nov 2026"))), 2026)
        assertEquals(listOf("a1"), releases.map { it.browseId })
    }

    @Test
    fun `the feed counts loading and failed artists and ignores artists no longer followed`() {
        val artists = listOf(artist("A"), artist("B"), artist("C"), artist("D"))
        val results = mapOf(
            "A" to ArtistResult.Loaded(listOf(album("a1", "2026"))),
            "B" to ArtistResult.Failed(isNetwork = true, detail = "offline"),
            "C" to ArtistResult.Failed(isNetwork = false, detail = "x", earlier = listOf(album("c1", "2025"))),
            "Z" to ArtistResult.Loaded(listOf(album("z1", "2026"))),
        )
        val feed = ReleaseFeed.of(artists, results, loading = setOf("D", "B"), currentYear = 2026)
        assertEquals(listOf("a1", "c1"), feed.releases.map { it.browseId })
        assertEquals(listOf("Artist A"), feed.releases.first().artists)
        assertEquals(4, feed.artistCount)
        assertEquals(2, feed.loadingCount)
        assertEquals(2, feed.doneCount)
        // B is being loaded again, so only C counts as failed.
        assertEquals(listOf("x"), feed.failures.map { it.detail })
        assertEquals(2025, feed.fromYear)
    }

    @Test
    fun `no followed artists is an empty feed`() {
        val feed = ReleaseFeed.of(emptyList(), emptyMap(), emptySet(), 2026)
        assertEquals(ReleaseFeed(emptyList(), 0, 0, emptyList(), 2025), feed)
    }
}
