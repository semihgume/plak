package app.plak.auto

import app.plak.innertube.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseIdsTest {
    private val all: List<BrowseId> = listOf(
        BrowseId.Root, BrowseId.Recent, BrowseId.Liked, BrowseId.Playlists, BrowseId.Playlist(42), BrowseId.Downloads,
        BrowseId.FolderSong(BrowseId.Downloads, 4, vid(5)),
        BrowseId.FolderSong(BrowseId.Recent, 0, vid(1)),
        BrowseId.FolderSong(BrowseId.Liked, 12, vid(2)),
        BrowseId.FolderSong(BrowseId.Playlist(7), 3, "dQw4w9WgXcQ"),
        BrowseId.SearchSong(testSong(3)),
        BrowseId.SearchSong(Song("a-b_c123XYZ", "Gidiyorum / “Şarkı”: 1/2", "Sezen Aksu, Ç", null, null, null)),
        BrowseId.SearchSong(testSong(4).copy(artistId = "UCartist", albumId = "MPREb_album")),
    )

    @Test
    fun everyIdSurvivesTheRoundTrip() {
        for (id in all) assertEquals(id.id, id, BrowseId.parse(id.id))
    }

    @Test
    fun idsAreReadable() {
        assertEquals("plak:root", BrowseId.Root.id)
        assertEquals("plak:playlist/42", BrowseId.Playlist(42).id)
        assertEquals("plak:downloads", BrowseId.Downloads.id)
        assertEquals("plak:downloads/4/${vid(5)}", BrowseId.FolderSong(BrowseId.Downloads, 4, vid(5)).id)
        assertEquals("plak:liked/12/${vid(2)}", BrowseId.FolderSong(BrowseId.Liked, 12, vid(2)).id)
        assertEquals("plak:playlist/7/3/dQw4w9WgXcQ", BrowseId.FolderSong(BrowseId.Playlist(7), 3, "dQw4w9WgXcQ").id)
        assertTrue(BrowseId.SearchSong(testSong(3)).id.startsWith("plak:song/${vid(3)}/"))
    }

    @Test
    fun browseIdsNeverLookLikeVideoIds() {
        for (id in all) assertFalse(BrowseId.isVideoId(id.id))
        assertTrue(BrowseId.isVideoId("dQw4w9WgXcQ"))
    }

    @Test
    fun malformedIdsAreRejected() {
        val bad = listOf(
            "", "dQw4w9WgXcQ", "plak:", "plak:root/1", "plak:other", "plak:recent/", "plak:recent/x/${vid(1)}",
            "plak:recent/-1/${vid(1)}", "plak:recent/1/short", "plak:recent/1/${vid(1)}/extra",
            "plak:playlist", "plak:playlist/0", "plak:playlist/-3", "plak:playlist/abc",
            "plak:playlists/1", "plak:liked/99999999999/${vid(1)}", "plak:song/${vid(1)}", "plak:song/${vid(1)}/!!!",
            "plak:downloads/", "plak:downloads/1", "plak:downloads/x/${vid(1)}",
            "PLAK:root",
        )
        for (text in bad) assertNull(text, BrowseId.parse(text))
    }

    @Test
    fun searchSongWhoseIdDoesNotMatchItsPayloadIsRejected() {
        val payload = BrowseId.SearchSong(testSong(1)).id.substringAfterLast('/')
        assertNull(BrowseId.parse("plak:song/${vid(2)}/$payload"))
    }
}
