package app.plak.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchParserTest {
    private fun fixture(): JsonObject {
        val text = javaClass.getResourceAsStream("/search_songs_daft_punk.json")!!
            .bufferedReader().use { it.readText() }
        return Json.parseToJsonElement(text).jsonObject
    }

    @Test
    fun `parses every song of the real response`() {
        val songs = SearchParser.parse(fixture())
        assertEquals(listOf("4D7u5KF7SP8", "4-D_Xos8frA", "CoMwzNkNGcs", "7FKmxYQf_zE"), songs.map { it.videoId })
    }

    @Test
    fun `multi artist song with album and duration`() {
        val song = SearchParser.parse(fixture()).first()
        assertEquals("Get Lucky (feat. Pharrell Williams and Nile Rodgers)", song.title)
        assertEquals("Daft Punk, Pharrell Williams, Nile Rodgers", song.artists)
        assertEquals("Random Access Memories", song.album)
        assertEquals("6:10", song.durationText)
        assertTrue(song.thumbnailUrl!!.contains("w120-h120"))
        assertEquals("UCRr1xG_2WIDs18a6cIiCxeA", song.artistId)
        assertTrue(song.albumId!!.startsWith("MPREb_"))
    }

    @Test
    fun `single artist and ampersand separated artists`() {
        val songs = SearchParser.parse(fixture())
        assertEquals("YdBB", songs[1].artists)
        assertEquals("GET LUCKY!", songs[1].album)
        assertEquals("3:41", songs[1].durationText)
        assertEquals("Daft Punk, Pharrell Williams", songs[3].artists)
        assertEquals("2:09", songs[3].durationText)
    }

    @Test
    fun `falls back to first run without artist links, reads fixed columns, skips items without videoId`() {
        val root = Json.parseToJsonElement(
            """
            {"contents":[
              {"musicResponsiveListItemRenderer":{
                "playlistItemData":{"videoId":"abc123def45"},
                "flexColumns":[
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Some Title"}]}}},
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"Unlinked Artist"},{"text":" • "},{"text":"12K plays"}]}}}
                ],
                "fixedColumns":[
                  {"musicResponsiveListItemFixedColumnRenderer":{"text":{"runs":[{"text":"1:02:03"}]}}}
                ]
              }},
              {"musicResponsiveListItemRenderer":{
                "flexColumns":[
                  {"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"No id"}]}}}
                ]
              }}
            ]}
            """.trimIndent(),
        ).jsonObject
        val songs = SearchParser.parse(root)
        assertEquals(1, songs.size)
        with(songs.single()) {
            assertEquals("abc123def45", videoId)
            assertEquals("Some Title", title)
            assertEquals("Unlinked Artist", artists)
            assertNull(album)
            assertEquals("1:02:03", durationText)
            assertNull(thumbnailUrl)
        }
    }

    @Test
    fun `response without list items yields no songs`() {
        assertTrue(SearchParser.parse(Json.parseToJsonElement("""{"contents":{}}""").jsonObject).isEmpty())
    }

    @Test
    fun `visitor token is extracted from sw js data`() {
        val text = """)]}'
[["1",null,[null,null,null,"CgtBQkNEZUZHaElqayiAgYCABjIKCgJVUxIEGgAgOQ%3D%3D",null]]]"""
        assertEquals("CgtBQkNEZUZHaElqayiAgYCABjIKCgJVUxIEGgAgOQ%3D%3D", VisitorData.extract(text))
        assertNull(VisitorData.extract("nothing here"))
    }
}
