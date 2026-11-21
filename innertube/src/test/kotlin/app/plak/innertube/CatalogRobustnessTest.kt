package app.plak.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hand-made and mutated responses: odd items are skipped, unknown page shapes are rejected. */
class CatalogRobustnessTest {
    private fun parse(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private fun fixture(name: String): JsonObject =
        parse(javaClass.getResourceAsStream("/$name.json")!!.bufferedReader().use { it.readText() })

    private fun browse(id: String, pageType: String) =
        """{"browseEndpoint":{"browseId":"$id","browseEndpointContextSupportedConfigs":{"browseEndpointContextMusicConfig":{"pageType":"$pageType"}}}}"""

    private fun column(runs: String) = """{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":$runs}}}"""

    private fun songRow(id: String, extra: String = "") =
        """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$id"},$extra"flexColumns":[${column("""[{"text":"T $id"}]""")}]}}"""

    private fun searchResponse(sections: String) =
        """{"contents":{"tabbedSearchResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":$sections}}}}]}}}"""

    // ------------------------------------------------------------------- items are tolerant

    @Test
    fun `unknown renderers and broken rows in a shelf are skipped`() {
        val rows = listOf(
            songRow("a"),
            """{"musicMultiRowListItemRenderer":{"title":{"runs":[{"text":"podcast"}]}}}""",
            """{"musicResponsiveListItemRenderer":{"flexColumns":[]}}""",
            """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"no-title"},"flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{}}}]}}""",
            "42",
            songRow("b"),
        ).joinToString(",")
        val page = CatalogParser.searchPage(parse(searchResponse("""[{"musicShelfRenderer":{"contents":[$rows]}}]""")))
        assertEquals(listOf("a", "b"), page.items.map { (it as Song).videoId })
        assertNull(page.continuation)
    }

    @Test
    fun `a song row without details has empty artists and null fields`() {
        val song = CatalogItemParser.songRow(parse(songRow("x")).getValue("musicResponsiveListItemRenderer").jsonObject)!!
        assertEquals(Song("x", "T x", "", null, null, null, null, null), song)
    }

    @Test
    fun `unlinked artists are the first field, a duration is not an artist`() {
        val row = parse(
            """{"playlistItemData":{"videoId":"v"},"flexColumns":[
                ${column("""[{"text":"Title"}]""")},
                ${column("""[{"text":"DJ Premier, Feid & Lil Supa"},{"text":" • "},{"text":"Album","navigationEndpoint":${browse("MPREb_1", "MUSIC_PAGE_TYPE_ALBUM")}},{"text":" • "},{"text":"3:07"}]""")}
            ]}""",
        )
        val song = CatalogItemParser.songRow(row)!!
        assertEquals("DJ Premier, Feid & Lil Supa", song.artists)
        assertNull(song.artistId)
        assertEquals("MPREb_1", song.albumId)
        assertEquals("3:07", song.durationText)

        val onlyDuration = parse(
            """{"playlistItemData":{"videoId":"v"},"flexColumns":[${column("""[{"text":"T"}]""")},${column("""[{"text":"3:07"}]""")}]}""",
        )
        assertEquals("", CatalogItemParser.songRow(onlyDuration)!!.artists)
    }

    @Test
    fun `channel links are not artist ids`() {
        val row = parse(
            """{"playlistItemData":{"videoId":"v"},"flexColumns":[${column("""[{"text":"T"}]""")},
                ${column("""[{"text":"Uploader","navigationEndpoint":${browse("UCchan", "MUSIC_PAGE_TYPE_USER_CHANNEL")}}]""")}]}""",
        )
        val song = CatalogItemParser.songRow(row)!!
        assertEquals("Uploader", song.artists)
        assertNull(song.artistId)
    }

    @Test
    fun `rows that open pages of unknown kinds are skipped`() {
        val row = parse(
            """{"navigationEndpoint":${browse("UCx", "MUSIC_PAGE_TYPE_USER_CHANNEL")},"flexColumns":[${column("""[{"text":"Someone"}]""")}]}""",
        )
        assertNull(CatalogItemParser.row(row))
    }

    @Test
    fun `cards with missing fields still parse, cards without a target are skipped`() {
        val album = parse("""{"title":{"runs":[{"text":"A"}]},"navigationEndpoint":${browse("MPREb_a", "MUSIC_PAGE_TYPE_ALBUM")}}""")
        assertEquals(AlbumItem("MPREb_a", "A", "", null, null, null), CatalogItemParser.card(album))
        val nowhere = parse("""{"title":{"runs":[{"text":"A"}]},"subtitle":{"runs":[{"text":"x"}]}}""")
        assertNull(CatalogItemParser.card(nowhere))
    }

    @Test
    fun `album subtitle with unlinked artist after the type`() {
        val card = parse(
            """{"title":{"runs":[{"text":"A"}]},"subtitle":{"runs":[{"text":"EP"},{"text":" • "},{"text":"Somebody"}]},
                "navigationEndpoint":${browse("MPREb_a", "MUSIC_PAGE_TYPE_ALBUM")}}""",
        )
        val album = CatalogItemParser.card(card) as AlbumItem
        assertEquals("EP", album.type)
        assertEquals("Somebody", album.artists)
        assertNull(album.year)
    }

    @Test
    fun `an artist page section that is broken or empty is skipped, the others stay`() {
        val root = fixture("browse_artist_tarkan").toMutableMap()
        val contents = root.getValue("contents").jsonObject
        val list = contents.getValue("singleColumnBrowseResultsRenderer").jsonObject
            .getValue("tabs").let { it as JsonArray }[0].jsonObject
            .getValue("tabRenderer").jsonObject.getValue("content").jsonObject
            .getValue("sectionListRenderer").jsonObject
        val sections = list.getValue("contents") as JsonArray
        val mutated = JsonArray(
            listOf(parse("""{"musicCarouselShelfRenderer":{"contents":[{"musicTwoRowItemRenderer":{}}]}}""")) +
                parse("""{"someNewShelfRenderer":{"contents":[]}}""") +
                sections,
        )
        val newList = JsonObject(list + ("contents" to mutated))
        val newRoot = parse(
            """{"header":${root.getValue("header")},"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":$newList}}}]}}}""",
        )
        val artist = CatalogParser.artist(newRoot, "UC")
        assertEquals(7, artist.shelves.size)
        assertEquals("Top songs", artist.shelves.first().title)
    }

    @Test
    fun `empty search result is an empty page`() {
        val page = CatalogParser.searchPage(parse(searchResponse("""[{"itemSectionRenderer":{"contents":[{"messageRenderer":{}}]}}]""")))
        assertTrue(page.items.isEmpty())
        assertNull(page.continuation)
    }

    @Test
    fun `suggestions without contents are empty`() {
        assertEquals(SearchSuggestions(emptyList(), emptyList()), CatalogParser.searchSuggestions(parse("{}")))
    }

    @Test
    fun `a playlist page that brings no rows has no continuation`() {
        val root = parse(
            """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
                {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"T"}}}}]}}]}""",
        )
        assertEquals(SongsPage(emptyList(), 0, null), CatalogParser.playlistContinuation(root))
    }

    @Test
    fun `home continuation answered with only the tab shell ends the home page`() {
        val shell = parse("""{"contents":{"singleColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{}}]}}}""")
        assertEquals(HomePage(emptyList(), null), CatalogParser.homeContinuation(shell))
    }

    // ------------------------------------------------------------- page shapes are strict

    private fun assertParseError(block: () -> Unit) {
        try {
            block()
        } catch (e: ParseException) {
            return
        }
        throw AssertionError("expected a ParseException")
    }

    @Test
    fun `unrecognised responses are parse errors`() {
        val garbage = parse("""{"hello":"world"}""")
        assertParseError { CatalogParser.searchPage(garbage) }
        assertParseError { CatalogParser.album(garbage, "MPREb_x") }
        assertParseError { CatalogParser.artist(garbage, "UC") }
        assertParseError { CatalogParser.artistAlbums(garbage) }
        assertParseError { CatalogParser.playlist(garbage, "PL") }
        assertParseError { CatalogParser.playlistContinuation(garbage) }
        assertParseError { CatalogParser.home(garbage) }
        assertParseError { CatalogParser.homeContinuation(garbage) }
        assertParseError { CatalogParser.searchSuggestions(parse("""{"contents":"nope"}""")) }
    }

    @Test
    fun `an album response is not an artist page and vice versa`() {
        assertParseError { CatalogParser.artist(fixture("browse_album_karma"), "UC") }
        assertParseError { CatalogParser.album(fixture("browse_artist_tarkan"), "MPREb_x") }
        assertParseError { CatalogParser.playlist(fixture("browse_artist_tarkan"), "PL") }
    }

    @Test
    fun `album without a track list is a parse error`() {
        val root = parse(
            """{"contents":{"twoColumnBrowseResultsRenderer":{"tabs":[{"tabRenderer":{"content":{"sectionListRenderer":{"contents":[
                {"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"A"}]}}}]}}}}],"secondaryContents":{"sectionListRenderer":{"contents":[]}}}}}""",
        )
        assertParseError { CatalogParser.album(root, "MPREb_x") }
    }
}
