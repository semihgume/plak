package app.plak.ui

import app.plak.innertube.AlbumItem
import app.plak.innertube.AlbumPage
import app.plak.innertube.ArtistItem
import app.plak.innertube.PlaylistItem
import app.plak.innertube.ShelfMore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

class CatalogUiHelpersTest {
    private val album = AlbumItem("MPREb_1", "Album", "", "2020", "Album", null)
    private val artist = ArtistItem("UC1", "Artist", null, null)
    private val playlist = PlaylistItem("PL1", "Mix", null, null)

    @Test
    fun `a shelf of songs only is a song list, any other is a row of cards`() {
        assertEquals(ShelfLayout.SONG_LIST, shelfLayout(shelf("Top songs", catalogSong(1), catalogSong(2))))
        assertEquals(ShelfLayout.CARDS, shelfLayout(shelf("Albums", album)))
        assertEquals(ShelfLayout.CARDS, shelfLayout(shelf("Mixed", catalogSong(1), playlist)))
        assertEquals(ShelfLayout.CARDS, shelfLayout(shelf("Artists", artist)))
    }

    @Test
    fun `a song shelf shows a few songs until expanded`() {
        val shelf = shelf("Top songs", *songs(1..10).toTypedArray())
        assertEquals(songs(1..SHORT_SONG_SHELF), visibleShelfSongs(shelf, expanded = false))
        assertEquals(songs(1..10), visibleShelfSongs(shelf, expanded = true))
        assertEquals(songs(1..2), visibleShelfSongs(shelf("Two", *songs(1..2).toTypedArray()), expanded = false))
    }

    @Test
    fun `items and show-all links open the matching pages`() {
        assertEquals(AlbumRoute("MPREb_1"), album.route())
        assertEquals(ArtistRoute("UC1"), artist.route())
        assertEquals(CatalogPlaylistRoute("PL1"), playlist.route())
        assertNull(catalogSong(1).route())

        assertEquals(CatalogPlaylistRoute("PL2", "p"), ShelfMore.Playlist("PL2", "p").route("Songs"))
        assertEquals(ArtistAlbumsRoute("UC1", "q", "Singles"), ShelfMore.Albums("UC1", "q").route("Singles"))
    }

    @Test
    fun `the banner keeps its proportion when resized`() {
        val url = "https://lh3.googleusercontent.com/abc=w1440-h600-p-l90-rj"
        assertEquals("https://lh3.googleusercontent.com/abc=w1080-h450-p-l90-rj", bannerUrl(url, 1080))
        // Other hosts and null pass through.
        val other = "https://i.ytimg.com/vi/x/hqdefault.jpg?sqp=abc"
        assertEquals(other, bannerUrl(other, 1080))
        assertNull(bannerUrl(null, 1080))
        // A single size option has no height to fix.
        assertEquals("https://lh3.googleusercontent.com/abc=s1080", bannerUrl("https://lh3.googleusercontent.com/abc=s120", 1080))
    }
}

@RunWith(RobolectricTestRunner::class)
class AlbumViewModelTest {
    @Test
    fun `an album loads once and can be retried after a failure`() {
        val catalog = FakeCatalog()
        var fail = true
        val page = AlbumPage("MPREb_1", "Album", "Artist", "UC1", "Album", "2020", null, null, null, songs(1..2))
        catalog.albumHandler = { if (fail) throw app.plak.innertube.NetworkException("offline") else page }
        val vm = AlbumViewModel(catalog, "MPREb_1", testScope())
        assertEquals(true, (vm.state.value as PageState.Failed).isNetwork)

        fail = false
        vm.retry()
        assertEquals(PageState.Loaded(page), vm.state.value)
        vm.retry()
        assertEquals(listOf("album:MPREb_1", "album:MPREb_1"), catalog.calls)
    }
}
