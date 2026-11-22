package app.plak.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [releases] against the artist pages recorded on 2026-11-21 and a few made-up pages. */
class ArtistReleasesTest {
    private fun artist(name: String, id: String): ArtistPage {
        val text = javaClass.getResourceAsStream("/$name.json")!!.bufferedReader().use { it.readText() }
        return CatalogParser.artist(Json.parseToJsonElement(text).jsonObject, id)
    }

    private fun page(vararg shelves: Shelf) = ArtistPage("UC1", "A", null, null, null, shelves.toList())

    private fun album(id: String, artists: String = "", year: String? = "2026", type: String? = null) =
        AlbumItem(id, "Title $id", artists, year, type, null)

    @Test
    fun `an artist page gives its albums then its singles, ten each, with years`() {
        val releases = artist("browse_artist_tarkan", "UCQm-Fc8TAF3c1hJffBPjxgw").releases()
        assertEquals(20, releases.size)
        with(releases.first()) {
            assertEquals("MPREb_a3divRAbgY8", browseId)
            assertEquals("Kuantum 51", title)
            assertEquals("2024", year)
            // The albums shelf leaves the type out; the shelf says what they are.
            assertNull(type)
            assertEquals("", artists)
            assertTrue(thumbnailUrl!!.startsWith("https://"))
        }
        with(releases[10]) {
            assertEquals("MPREb_nWmOXlZBVTL", browseId)
            assertEquals("Wake Up", title)
            assertEquals("Single", type)
            assertEquals("2026", year)
        }
        assertTrue(releases.all { it.browseId.startsWith("MPREb_") && it.year != null })
    }

    @Test
    fun `videos, playlists and similar artists are left out`() {
        val page = artist("browse_artist_daft_punk", "UCRr1xG_2WIDs18a6cIiCxeA")
        val releases = page.releases()
        assertEquals(20, releases.size)
        assertEquals("Random Access Memories (Drumless Edition)", releases.first().title)
        assertEquals("GLBTM (Studio Outtakes)", releases[10].title)
        // The albums shelf is not in year order: a 1997 album comes before a 2007 live album.
        assertEquals(listOf("2023", "2013", "2010", "2005", "2001", "1997", "2007"), releases.take(7).map { it.year })
    }

    @Test
    fun `a short shelf without a full list counts when its albums name no artist`() {
        val own = Shelf("Singles", listOf(album("MPREb_1", type = "Single")))
        val others = Shelf("Appears on", listOf(album("MPREb_2", artists = "Various Artists")))
        val grid = Shelf("Albums", listOf(album("MPREb_3", artists = "A & B")), ShelfMore.Albums("MPADUC1", "p"))
        assertEquals(listOf("MPREb_3", "MPREb_1"), page(grid, own, others).releases().map { it.browseId })
    }

    @Test
    fun `a release on two shelves is listed once, and a page without discography gives nothing`() {
        val first = Shelf("Albums", listOf(album("MPREb_1"), album("MPREb_2")), ShelfMore.Albums("MPADUC1", "a"))
        val second = Shelf("Singles", listOf(album("MPREb_2"), album("MPREb_3")), ShelfMore.Albums("MPADUC1", "s"))
        assertEquals(listOf("MPREb_1", "MPREb_2", "MPREb_3"), page(first, second).releases().map { it.browseId })

        val songs = Shelf("Top songs", listOf(Song("v1", "S", "A", null, null, null)))
        assertEquals(emptyList<AlbumItem>(), page(songs).releases())
    }
}
