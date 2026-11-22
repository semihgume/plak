package app.plak.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioParserTest {
    private fun fixture(name: String): JsonObject {
        val text = javaClass.getResourceAsStream("/$name")!!.bufferedReader().use { it.readText() }
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun firstPage() = RadioParser.parse(fixture("next_radio_gidiyorum.json"))
    private fun nextPage() = RadioParser.parse(fixture("next_radio_gidiyorum_continuation.json"))

    private fun panel(contents: String, continuations: String = "[]") = Json.parseToJsonElement(
        """{"continuationContents":{"playlistPanelContinuation":{"contents":$contents,"continuations":$continuations}}}""",
    ).jsonObject

    private fun item(id: String) =
        """{"playlistPanelVideoRenderer":{"videoId":"$id","title":{"runs":[{"text":"T $id"}]},""" +
            """"shortBylineText":{"runs":[{"text":"A"}]},"lengthText":{"runs":[{"text":"1:00"}]}}}"""

    @Test
    fun `first page has 50 songs, the seed first, and a continuation`() {
        val page = firstPage()
        assertEquals(50, page.songs.size)
        assertEquals("5cLimFRY88U", page.songs.first().videoId)
        assertTrue(page.continuation!!.startsWith("CDISNRILYlVkMmF3XzlSNU0i"))
    }

    @Test
    fun `seed song fields`() {
        val song = firstPage().songs.first()
        assertEquals("Gidiyorum", song.title)
        assertEquals("Sezen Aksu", song.artists)
        assertEquals("Sezen Aksu Söylüyor", song.album)
        assertEquals("4:50", song.durationText)
        // From the linked runs of the long byline: "Go to artist/album" work for radio songs too.
        assertEquals("UCNaGLJRPE3ohleIDM7RFtlQ", song.artistId)
        assertEquals("MPREb_4fHYzPoio74", song.albumId)
    }

    @Test
    fun `an item without linked byline runs has no artist or album id`() {
        val song = RadioParser.parse(panel("[${item("aaaaaaaaaaa")}]")).songs.single()
        assertNull(song.artistId)
        assertNull(song.albumId)
    }

    @Test
    fun `other items of the first page`() {
        val songs = firstPage().songs
        assertEquals("Son Bakış", songs[1].title)
        assertEquals("5:53", songs[1].durationText)
        assertEquals("Cesaretin Var Mı Aşka", songs[2].title)
        assertEquals("Gülay Sezer", songs[2].artists)
        assertEquals("Cesaretin Var Mı?", songs[2].album)
        assertEquals("qqy-fVp97o4", songs[48].videoId)
        assertEquals("Nilüfer", songs[48].artists)
        assertEquals("Selam Söyle", songs[48].album)
        assertEquals("bUd2aw_9R5M", songs[49].videoId)
        assertEquals("Tutuklu", songs[49].title)
        assertEquals("Sezen Aksu", songs[49].artists)
    }

    @Test
    fun `every item has a video id, title, artists and duration`() {
        for (song in firstPage().songs + nextPage().songs) {
            assertTrue("videoId in $song", song.videoId.isNotBlank())
            assertTrue("title in $song", song.title.isNotBlank())
            assertTrue("artists in $song", song.artists.isNotBlank())
            assertTrue("duration in $song", !song.durationText.isNullOrBlank())
            assertTrue("thumbnail in $song", !song.thumbnailUrl.isNullOrBlank())
        }
    }

    @Test
    fun `continuation page has 49 songs and a further continuation`() {
        val page = nextPage()
        assertEquals(49, page.songs.size)
        assertEquals("dAzJvR1bcCM", page.songs.first().videoId)
        assertTrue(page.continuation!!.startsWith("CGMSNRILQjAyb25ybXJqeEki"))
    }

    @Test
    fun `non album items have a null album`() {
        val songs = nextPage().songs
        assertEquals("Mutlu Ol Yeter", songs[0].title)
        assertEquals("Klasikleri", songs[0].album)

        val omv = songs.first { it.videoId == "YzH9-glqEMo" }
        assertEquals("Eylem Aktaş - Söyleyemedim", omv.title)
        assertEquals("Eylem Aktaş", omv.artists)
        assertNull(omv.album)
        assertEquals("5:31", omv.durationText)

        val ugc = songs.first { it.videoId == "SaqsCb_TCaU" }
        assertEquals("namelesstar", ugc.artists)
        assertNull(ugc.album)

        assertTrue(songs.count { it.album == null } >= 3)
        assertNotNull(songs.first { it.album != null }.album)
    }

    @Test
    fun `artists are trimmed`() {
        val song = nextPage().songs.first { it.videoId == "I0Jm89AZyWQ" }
        assertEquals("Mete Keskin", song.artists)
    }

    @Test
    fun `largest thumbnail by width is chosen`() {
        assertTrue(firstPage().songs.first().thumbnailUrl!!.endsWith("=w544-h544-l90-rj"))
        val video = nextPage().songs.first { it.videoId == "YzH9-glqEMo" }
        assertTrue(video.thumbnailUrl!!.contains("/sddefault.jpg"))
    }

    @Test
    fun `empty page means no continuation even with a token`() {
        val page = RadioParser.parse(
            panel("[]", """[{"nextRadioContinuationData":{"continuation":"TOKEN"}}]"""),
        )
        assertEquals(RadioPage(emptyList(), null), page)
    }

    @Test
    fun `page without continuations has a null continuation`() {
        val page = RadioParser.parse(panel("[${item("a")}]"))
        assertEquals(listOf("a"), page.songs.map { it.videoId })
        assertNull(page.continuation)
    }

    @Test
    fun `unknown renderers and items without video id are skipped`() {
        val contents = "[${item("a")},{\"automixPreviewVideoRenderer\":{}},{\"playlistPanelVideoRenderer\":{\"title\":{\"runs\":[{\"text\":\"x\"}]}}},\"junk\",${item("b")}]"
        val page = RadioParser.parse(
            panel(contents, """[{"nextRadioContinuationData":{"continuation":"TOKEN"}}]"""),
        )
        assertEquals(listOf("a", "b"), page.songs.map { it.videoId })
        assertEquals("TOKEN", page.continuation)
    }

    @Test(expected = ParseException::class)
    fun `garbage response is a parse error`() {
        RadioParser.parse(Json.parseToJsonElement("""{"hello":"world"}""").jsonObject)
    }
}
