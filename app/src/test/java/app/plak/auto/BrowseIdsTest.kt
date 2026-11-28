package app.plak.auto

import app.plak.innertube.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseIdsTest {
    private val catalogFolders: List<BrowseId.CatalogFolder> = listOf(
        BrowseId.HomeShelf(0), BrowseId.HomeShelf(12),
        BrowseId.Album("MPREb_abc-DEF_123"), BrowseId.Artist("UCabc-DEF_123"),
        BrowseId.ServicePlaylist("RDCLAK5uy_abc"), BrowseId.ServicePlaylist("PLx"), BrowseId.ServicePlaylist("OLAK5uy_k-x"),
    )

    private val all: List<BrowseId> = listOf(
        BrowseId.Root, BrowseId.Recent, BrowseId.Liked, BrowseId.Playlists, BrowseId.Playlist(42), BrowseId.Downloads,
        BrowseId.Explore,
        BrowseId.FolderSong(BrowseId.Downloads, 4, vid(5)),
        BrowseId.FolderSong(BrowseId.Recent, 0, vid(1)),
        BrowseId.FolderSong(BrowseId.Liked, 12, vid(2)),
        BrowseId.FolderSong(BrowseId.Playlist(7), 3, "dQw4w9WgXcQ"),
        BrowseId.SearchSong(testSong(3)),
        BrowseId.SearchSong(Song("a-b_c123XYZ", "Gidiyorum / “Şarkı”: 1/2", "Sezen Aksu, Ç", null, null, null)),
        BrowseId.SearchSong(testSong(4).copy(artistId = "UCartist", albumId = "MPREb_album")),
        BrowseId.Shuffle(BrowseId.Liked), BrowseId.Shuffle(BrowseId.Recent), BrowseId.Shuffle(BrowseId.Downloads),
        BrowseId.Shuffle(BrowseId.Playlist(42)),
    ) + catalogFolders + catalogFolders.map { BrowseId.FolderSong(it, 7, vid(8)) } + catalogFolders.map { BrowseId.Shuffle(it) }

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
        assertEquals("plak:explore", BrowseId.Explore.id)
        assertEquals("plak:explore/2", BrowseId.HomeShelf(2).id)
        assertEquals("plak:explore/2/0/dQw4w9WgXcQ", BrowseId.FolderSong(BrowseId.HomeShelf(2), 0, "dQw4w9WgXcQ").id)
        assertEquals("plak:album/MPREb_x", BrowseId.Album("MPREb_x").id)
        assertEquals("plak:album/MPREb_x/3/dQw4w9WgXcQ", BrowseId.FolderSong(BrowseId.Album("MPREb_x"), 3, "dQw4w9WgXcQ").id)
        assertEquals("plak:artist/UCx", BrowseId.Artist("UCx").id)
        assertEquals("plak:service-playlist/RDCLAK5uy_x", BrowseId.ServicePlaylist("RDCLAK5uy_x").id)
        assertEquals("plak:playlist/7/shuffle", BrowseId.Shuffle(BrowseId.Playlist(7)).id)
        assertEquals("plak:liked/shuffle", BrowseId.Shuffle(BrowseId.Liked).id)
        assertEquals("plak:album/MPREb_x/shuffle", BrowseId.Shuffle(BrowseId.Album("MPREb_x")).id)
        // "shuffle" has the shape of a catalog id: an album of that name, whose own row is one level down.
        assertEquals(BrowseId.Album("shuffle"), BrowseId.parse("plak:album/shuffle"))
        assertEquals(BrowseId.Shuffle(BrowseId.Album("shuffle")), BrowseId.parse("plak:album/shuffle/shuffle"))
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
            // The Explore tab and its shelves.
            "plak:explore/", "plak:explore/-1", "plak:explore/x", "plak:explore/1/2", "plak:explore/1/x/${vid(1)}",
            "plak:explore/9999999999", "plak:explore/0/0/short", "plak:explore/0/0/${vid(1)}/extra",
            // Catalog folders: the id must have the shape of a catalog id.
            "plak:album", "plak:album/", "plak:album/MPREb x", "plak:album/MPREb.x", "plak:album/MPREb%2Fx",
            "plak:album/" + "a".repeat(129), "plak:album/MPREb_x/1", "plak:album/MPREb_x/-1/${vid(1)}",
            "plak:album/MPREb_x/1/${vid(1)}/extra", "plak:artist", "plak:artist/", "plak:artist/UC:x",
            "plak:service-playlist", "plak:service-playlist/", "plak:service-playlist/PL x",
            "plak:servicePlaylist/PLx", "plak:service-playlist/PLx/0/short",
            // The "Shuffle" row of a folder.
            "plak:liked/Shuffle", "plak:liked/shuffle/1", "plak:liked/shuffle/1/${vid(1)}", "plak:shuffle",
            "plak:playlists/shuffle", "plak:root/shuffle", "plak:explore/shuffle",
        )
        for (text in bad) assertNull(text, BrowseId.parse(text))
    }

    @Test
    fun searchSongWhoseIdDoesNotMatchItsPayloadIsRejected() {
        val payload = BrowseId.SearchSong(testSong(1)).id.substringAfterLast('/')
        assertNull(BrowseId.parse("plak:song/${vid(2)}/$payload"))
    }

    @Test
    fun catalogIdsAreTheOnesLoadedFromTheNetwork() {
        assertTrue(BrowseId.Explore.isCatalog)
        assertTrue(catalogFolders.all { it.isCatalog })
        assertTrue(BrowseId.FolderSong(BrowseId.Album("MPREb_x"), 0, vid(1)).isCatalog)
        assertFalse(BrowseId.FolderSong(BrowseId.Liked, 0, vid(1)).isCatalog)
        assertFalse(BrowseId.Playlists.isCatalog)
        assertFalse(BrowseId.SearchSong(testSong(1)).isCatalog)
        assertTrue(BrowseId.Shuffle(BrowseId.ServicePlaylist("PLx")).isCatalog)
        assertFalse(BrowseId.Shuffle(BrowseId.Playlist(7)).isCatalog)
    }

    @Test
    fun logNamesCarryNoIds() {
        assertEquals("album", BrowseId.Album("MPREb_secret").kind)
        assertEquals("song in home shelf", BrowseId.FolderSong(BrowseId.HomeShelf(3), 1, vid(1)).kind)
        assertEquals("shuffle of playlist", BrowseId.Shuffle(BrowseId.Playlist(7)).kind)
        for (id in all) {
            assertFalse(id.kind, id.kind.any(Char::isDigit))
            assertFalse(id.kind, id.kind.contains("MPREb") || id.kind.contains("UC") || id.kind.contains("PL"))
        }
    }
}
