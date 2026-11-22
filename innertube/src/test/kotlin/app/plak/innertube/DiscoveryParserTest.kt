package app.plak.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The moods & genres, charts and new releases parsers against the responses recorded on
 * 2026-11-22 (all from a machine in Turkey: the service picks the region by IP), and against
 * hand-made broken ones.
 */
class DiscoveryParserTest {
    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun fixture(name: String): JsonObject =
        parse(javaClass.getResourceAsStream("/$name.json")!!.bufferedReader().use { it.readText() })

    private inline fun <reified T> List<CatalogItem>.only(): List<T> {
        assertTrue("expected only ${T::class.simpleName}: $this", all { it is T })
        return map { it as T }
    }

    private fun page(sections: String, header: String = """{"musicHeaderRenderer":{"title":{"runs":[{"text":"Page"}]}}}""") =
        parse(
            """{"header":$header,"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":
                {"sectionListRenderer":{"contents":$sections}}}}]}}}""",
        )

    private fun button(text: String?, params: String?, color: String? = "4288988671", browseId: String = "FEmusic_moods_and_genres_category") =
        """{"musicNavigationButtonRenderer":{
            ${text?.let { """"buttonText":{"runs":[{"text":"$it"}]},""" }.orEmpty()}
            ${color?.let { """"solid":{"leftStripeColor":$it},""" }.orEmpty()}
            "clickCommand":{"browseEndpoint":{"browseId":"$browseId"${params?.let { ""","params":"$it"""" }.orEmpty()}}}}}"""

    private fun playlistCard(id: String) =
        """{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"P $id"}]},"navigationEndpoint":{"browseEndpoint":{"browseId":"VL$id"}}}}"""

    // ------------------------------------------------------------------- moods & genres index

    @Test
    fun `moods index has two sections of category buttons with colour and params`() {
        val page = CatalogParser.moodsAndGenres(fixture("browse_moods_and_genres"))
        assertEquals("Moods & genres", page.title)
        assertEquals(listOf("Moods & moments", "Genres"), page.sections.map { it.title })
        assertEquals(listOf(12, 26), page.sections.map { it.categories.size })
        with(page.sections[0].categories.first()) {
            assertEquals("Chill", title)
            assertEquals("ggMPOg1uX1JOQWZFeDByc2Jm", params)
            // 4288988671 = 0xFFA4C5FF
            assertEquals(0xFFA4C5FF.toInt(), stripeColor)
        }
        with(page.sections[1].categories.last()) {
            assertEquals("Turkish rock", title)
            assertEquals("ggMPOg1uX0J0d1lnbk80WGND", params)
            assertEquals(0xFFCC0000.toInt(), stripeColor)
        }
        val hanukkah = page.sections[0].categories.single { it.params == "ggMPOg1uX1hOSERQSk00VWpo" }
        assertEquals("Hanukkah", hanukkah.title)
    }

    @Test
    fun `moods index in Turkish has the same params under translated labels`() {
        val en = CatalogParser.moodsAndGenres(fixture("browse_moods_and_genres"))
        val tr = CatalogParser.moodsAndGenres(fixture("browse_moods_and_genres_tr"))
        assertEquals("Ruh halleri ve türler", tr.title)
        assertEquals(listOf("Ruh halleri ve anlar", "Türler"), tr.sections.map { it.title })
        val enByParams = en.sections.flatMap { it.categories }.associateBy { it.params }
        val trCategories = tr.sections.flatMap { it.categories }
        assertEquals(enByParams.keys, trCategories.map { it.params }.toSet())
        val rock = trCategories.single { it.params == "ggMPOg1uX2lxNHRWbG5Ea2sw" }
        assertEquals("Rock ve Metal", rock.title)
        assertEquals(enByParams.getValue(rock.params).stripeColor, rock.stripeColor)
    }

    @Test
    fun `odd moods buttons are skipped, a section without buttons is dropped`() {
        val grid = """{"gridRenderer":{"header":{"gridHeaderRenderer":{"title":{"runs":[{"text":"Moods"}]}}},"items":[
            ${button("Chill", "p1")},
            ${button(null, "p2")},
            ${button("No params", null)},
            ${button("Elsewhere", "p3", browseId = "FEmusic_charts")},
            ${button("No colour", "p4", color = null)},
            ${button("Bad colour", "p5", color = "\"red\"")},
            ${button("Too big", "p6", color = "99999999999")},
            {"musicTwoRowItemRenderer":{}},
            7
        ]}}"""
        val empty = """{"gridRenderer":{"items":[${button(null, null)}]}}"""
        val page = CatalogParser.moodsAndGenres(page("[$grid,$empty,{\"musicCarouselShelfRenderer\":{}}]", header = "{}"))
        assertEquals("", page.title)
        val section = page.sections.single()
        assertEquals("Moods", section.title)
        assertEquals(listOf("p1", "p4", "p5", "p6"), section.categories.map { it.params })
        assertEquals(listOf(0xFFA4C5FF.toInt(), null, null, null), section.categories.map { it.stripeColor })
    }

    // ------------------------------------------------------------------------ category pages

    @Test
    fun `mood category has playlist carousels whose more leads to sub-categories`() {
        val page = CatalogParser.shelvesPage(fixture("browse_moods_category_sad"))
        assertEquals("Sad", page.title)
        assertEquals(listOf("Breakups & heartbreak", "Feeling sad", "Bollywood sad"), page.shelves.map { it.title })
        assertEquals(listOf(14, 22, 6), page.shelves.map { it.items.size })
        assertEquals(
            listOf("ggMPOg1uX2hUb3FGNHpMYWxY", "ggMPOg1uX3RBVW9nRW9zdUo0", "ggMPOg1uX2VobkVoTmN6cXZr").map { ShelfMore.Category(it) },
            page.shelves.map { it.more },
        )
        with(page.shelves[0].items.only<PlaylistItem>().first()) {
            assertEquals("RDCLAK5uy_nRFKmL13urbE-A89oJfnt1-u1hfiCLriA", playlistId)
            assertEquals("Burn the Photos", title)
            // "Playlist • YouTube Music" without the service's name.
            assertEquals("Playlist", subtitle)
        }
    }

    @Test
    fun `genre category has songs, playlists, videos and albums`() {
        val page = CatalogParser.shelvesPage(fixture("browse_moods_category_turkish_pop"))
        assertEquals("Turkish pop", page.title)
        assertEquals(
            listOf("Songs", "Featured playlists", "Community playlists", "Music videos", "Albums"),
            page.shelves.map { it.title },
        )
        // Five of the 50 music videos are non-music audio pages, which are left out.
        assertEquals(listOf(50, 22, 50, 45, 50), page.shelves.map { it.items.size })
        assertTrue(page.shelves.all { it.more == null })
        with(page.shelves[0].items.only<Song>().first()) {
            assertEquals("xMPft1wqHSE", videoId)
            assertEquals("Umrumdışı", title)
            assertEquals("Mabel Matiz", artists)
            assertEquals("UCeHch28L__s_rBqZAqKa0zA", artistId)
            assertEquals("MPREb_1Nb4Fzml0nN", albumId)
            // These rows carry no duration.
            assertNull(durationText)
        }
        assertEquals(
            "Playlist • Mert Yusufoğlu • 490 views",
            page.shelves[2].items.only<PlaylistItem>().first().subtitle,
        )
        assertEquals("Qwfl2M67xCI", page.shelves[3].items.only<Song>().first().videoId)
        with(page.shelves[4].items.only<AlbumItem>().first()) {
            assertEquals("MPREb_lOiejtQyp29", browseId)
            assertEquals("Serdar Ortaç", artists)
        }
    }

    @Test
    fun `a grid-only category is not an empty page`() {
        val page = CatalogParser.shelvesPage(fixture("browse_moods_category_hanukkah"))
        assertEquals("Hanukkah", page.title)
        assertEquals(listOf("Spotlight", "Featured playlists"), page.shelves.map { it.title })
        assertEquals(listOf(2, 4), page.shelves.map { it.items.only<PlaylistItem>().size })
        assertEquals("RDCLAK5uy_nntrUaimxFaqQVOoEiJV5QrFkHTJfS0LY", (page.shelves[0].items[0] as PlaylistItem).playlistId)
    }

    @Test
    fun `sub-category keeps its spotlight grid before the carousels`() {
        val page = CatalogParser.shelvesPage(fixture("browse_moods_subcategory_coffee_shop"))
        assertEquals("Coffee shop blends", page.title)
        assertEquals(listOf("Spotlight", "Featured playlists", "Community playlists"), page.shelves.map { it.title })
        assertEquals(listOf(2, 12, 60), page.shelves.map { it.items.only<PlaylistItem>().size })
        assertEquals("Coffee Shop Blend", page.shelves[0].items[0].let { (it as PlaylistItem).title })
    }

    // -------------------------------------------------------------------------------- charts

    @Test
    fun `charts have video chart playlists and top artists, the country menu is left out`() {
        val page = CatalogParser.shelvesPage(fixture("browse_charts"))
        assertEquals("Charts", page.title)
        assertEquals(listOf("Video charts", "Top artists"), page.shelves.map { it.title })
        val charts = page.shelves[0].items.only<PlaylistItem>()
        assertEquals(
            listOf("OLAK5uy_mFBgHnPi7PIkt7vlG84rCduzVjFtuHnpM", "PL4fGSI1pDJn6K25Wo9fqy6bQLluWfvC61", "PL4fGSI1pDJn6rnJKpaAkK1XK8QUfa9KqP"),
            charts.map { it.playlistId },
        )
        // "Chart • YouTube Charts" without the service's name.
        assertTrue(charts.all { it.subtitle == "Chart" })
        val artists = page.shelves[1].items.only<ArtistItem>()
        assertEquals(40, artists.size)
        with(artists.first()) {
            assertEquals("UCZpmeLoLLb3vmxgscRyLPgw", browseId)
            assertEquals("BLOK3", name)
            assertEquals("2.23M subscribers", subtitle)
        }
    }

    @Test
    fun `charts of another country add genre charts, podcasts are left out`() {
        val page = CatalogParser.shelvesPage(fixture("browse_charts_us"))
        assertEquals(listOf("Video charts", "Genres", "Top artists"), page.shelves.map { it.title })
        assertEquals(listOf(4, 8, 40), page.shelves.map { it.items.size })
        assertEquals("PL4fGSI1pDJn69On1f-8NAvX_CYlx7QyZc", (page.shelves[0].items.last() as PlaylistItem).playlistId)
    }

    @Test
    fun `chart owner name counts as the service's own name`() {
        assertTrue(CatalogItemParser.isServiceName(" YouTube Charts "))
        assertTrue(CatalogItemParser.isServiceName("YouTube Listeleri"))
        assertTrue(CatalogItemParser.isServiceName("YouTube Music"))
        assertTrue(!CatalogItemParser.isServiceName("Top 100 YouTube Charts picks"))
        assertTrue(!CatalogItemParser.isServiceName(null))
    }

    // -------------------------------------------------------------------------- new releases

    @Test
    fun `new releases have the mix grid and two carousels that open full grids`() {
        val page = CatalogParser.shelvesPage(fixture("browse_new_releases"))
        assertEquals("New releases", page.title)
        assertEquals(listOf("", "Albums & singles", "Music videos"), page.shelves.map { it.title })
        with(page.shelves[0].items.only<PlaylistItem>().single()) {
            assertEquals("RDTMAK5uy_lr0LWzGrq6FU9GIxWvFHTRPQD2LHMqlFA", playlistId)
            assertEquals("New Release Mix", title)
            assertEquals("Mix", subtitle)
        }
        assertNull(page.shelves[0].more)
        assertEquals(24, page.shelves[1].items.only<AlbumItem>().size)
        assertEquals(ShelfMore.Grid("FEmusic_new_releases_albums", null), page.shelves[1].more)
        // Two of the 24 cards are non-music audio pages.
        assertEquals(22, page.shelves[2].items.only<Song>().size)
        assertEquals(ShelfMore.Grid("FEmusic_new_releases_videos", null), page.shelves[2].more)
        with(page.shelves[1].items[0] as AlbumItem) {
            assertEquals("MPREb_yCOALjLkXYz", browseId)
            assertEquals("Single", type)
            assertEquals("Orhan Kemal", artists)
        }
    }

    @Test
    fun `new albums grid lists every album`() {
        val items = CatalogParser.cardGrid(fixture("browse_new_releases_albums")).only<AlbumItem>()
        assertEquals(114, items.size)
        assertEquals("MPREb_DAyOPw7J61a", items.first().browseId)
        assertEquals("MPREb_Hl7J7iMWidK", items.last().browseId)
        // The artist discography parser reads the same grid the same way.
        assertEquals(items, CatalogParser.artistAlbums(fixture("browse_new_releases_albums")))
    }

    @Test
    fun `new music videos grid keeps the videos as songs`() {
        val songs = CatalogParser.cardGrid(fixture("browse_new_releases_videos")).only<Song>()
        assertEquals(95, songs.size)
        with(songs.first()) {
            assertEquals("1a0NQTl_8ro", videoId)
            assertEquals("UCQM6TMGRhOxZZSp-Lo2vC5g", artistId)
        }
        assertEquals("fPmllLdiZCQ", songs.last().videoId)
    }

    // ---------------------------------------------------------------------------- robustness

    @Test
    fun `grids of odd cards are skipped, other sections stay`() {
        val sections = """[
            {"gridRenderer":{"items":[{"musicTwoRowItemRenderer":{"title":{"runs":[{"text":"no target"}]}}},{"musicNavigationButtonRenderer":{}}]}},
            {"gridRenderer":{"header":{"gridHeaderRenderer":{}},"items":[${playlistCard("PL1")},"x",{"unknownRenderer":{}}]}},
            {"somethingNewRenderer":{"contents":[${playlistCard("PL9")}]}},
            {"musicShelfRenderer":{"subheaders":[]}},
            {"musicCarouselShelfRenderer":{"contents":[${playlistCard("PL2")}]}}
        ]"""
        val page = CatalogParser.shelvesPage(page(sections))
        assertEquals("Page", page.title)
        assertEquals(listOf("PL1", "PL2"), page.shelves.map { (it.items.single() as PlaylistItem).playlistId })
        assertEquals(listOf("", ""), page.shelves.map { it.title })
        assertEquals(listOf("PL1"), CatalogParser.cardGrid(page(sections)).map { (it as PlaylistItem).playlistId })
    }

    @Test
    fun `a page without any shelf we understand is empty, not an error`() {
        assertEquals(ShelvesPage("", emptyList()), CatalogParser.shelvesPage(page("[]", header = "{}")))
        assertEquals(MoodsPage("Page", emptyList()), CatalogParser.moodsAndGenres(page("[]")))
        assertEquals(emptyList<CatalogItem>(), CatalogParser.cardGrid(page("[]")))
    }

    @Test
    fun `a more link to a category without params or to an unknown page is dropped`() {
        fun more(browse: String) = CatalogItemParser.shelfMore(parse("""{"browseEndpoint":$browse}"""))
        assertNull(more("""{"browseId":"FEmusic_moods_and_genres_category"}"""))
        assertEquals(ShelfMore.Category("p"), more("""{"browseId":"FEmusic_moods_and_genres_category","params":"p"}"""))
        assertEquals(ShelfMore.Grid("FEmusic_new_releases_videos", null), more("""{"browseId":"FEmusic_new_releases_videos"}"""))
        assertNull(more("""{"browseId":"FEmusic_charts"}"""))
    }

    @Test
    fun `unrecognised discovery responses are parse errors`() {
        val other = parse("""{"contents":{"twoColumnBrowseResultsRenderer":{}}}""")
        assertThrows(ParseException::class.java) { CatalogParser.moodsAndGenres(other) }
        assertThrows(ParseException::class.java) { CatalogParser.shelvesPage(other) }
        assertThrows(ParseException::class.java) { CatalogParser.cardGrid(parse("{}")) }
    }
}
