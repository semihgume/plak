package app.plak.auto

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaConstants
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class BrowseTreeTest {
    private val library = FakeLibrary(
        recent = (1..60).map(::testSong),
        liked = listOf(testSong(10)),
        lists = mapOf(7L to ("Araba" to listOf(testSong(20), testSong(21))), 8L to ("Boş" to emptyList())),
        downloads = listOf(testSong(30), testSong(31)),
    )
    private val tree = BrowseTree(
        library,
        BrowseTree.Labels("Recently played", "Liked songs", "Playlists", "Downloads") { "$it songs" },
        artworkUri = { url -> ArtworkUris.contentUri("app.plak.artwork", url)?.let(Uri::parse) },
        icons = BrowseTree.Icons(null, null, null, null, Uri.parse("android.resource://app.plak/drawable/note")),
    )

    private fun children(parent: BrowseId, page: Int = 0, pageSize: Int = Int.MAX_VALUE) =
        runBlocking { tree.children(parent.id, page, pageSize) }

    private fun MediaItem.style(key: String) = mediaMetadata.extras?.getInt(key)

    @Test
    fun rootHasFourBrowsableFolders() {
        val root = children(BrowseId.Root)!!
        assertEquals(listOf("Recently played", "Liked songs", "Playlists", "Downloads"), root.map { it.mediaMetadata.title.toString() })
        assertEquals(listOf(BrowseId.Recent.id, BrowseId.Liked.id, BrowseId.Playlists.id, BrowseId.Downloads.id), root.map { it.mediaId })
        assertEquals(BrowseTree.ROOT_CHILDREN, root.size)
        assertTrue(root.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
        assertEquals(2, runBlocking { tree.children(BrowseId.Root.id, 0, 10, rootLimit = 2) }!!.size)
        assertEquals(BrowseId.Root.id, tree.root().mediaId)
    }

    @Test
    fun songFoldersAreListsOfPlayableSongsWithLocalArtwork() {
        val recent = children(BrowseId.Recent)!!
        assertEquals(60, recent.size)
        val first = recent[0]
        assertEquals(BrowseId.FolderSong(BrowseId.Recent, 0, vid(1)).id, first.mediaId)
        assertEquals("Song 1", first.mediaMetadata.title.toString())
        assertEquals("Artist 1", first.mediaMetadata.artist.toString())
        assertEquals(true, first.mediaMetadata.isPlayable)
        assertEquals("content", first.mediaMetadata.artworkUri?.scheme)
        val folder = children(BrowseId.Root)!!.first { it.mediaId == BrowseId.Recent.id }
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, folder.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE))
        val playlists = children(BrowseId.Root)!!.first { it.mediaId == BrowseId.Playlists.id }
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM, playlists.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE))
    }

    @Test
    fun pagingIsHonoured() {
        assertEquals((21..40).map(::vid), children(BrowseId.Recent, page = 1, pageSize = 20)!!.map { BrowseId.parse(it.mediaId).let { id -> (id as BrowseId.FolderSong).videoId } })
        assertEquals(0, children(BrowseId.Recent, page = 3, pageSize = 20)!!.size)
        assertEquals(listOf(1, 2), listOf(1, 2, 3).page(0, 2))
        assertEquals(listOf(3), listOf(1, 2, 3).page(1, 2))
        assertEquals(emptyList<Int>(), listOf(1, 2, 3).page(-1, 2))
        assertEquals(emptyList<Int>(), listOf(1, 2, 3).page(Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun playlistsAreBrowsableAndPlayableWhenNotEmpty() {
        val lists = children(BrowseId.Playlists)!!
        val araba = lists.first { it.mediaId == BrowseId.Playlist(7).id }
        assertEquals("Araba", araba.mediaMetadata.title.toString())
        assertEquals("2 songs", araba.mediaMetadata.subtitle.toString())
        assertEquals(true, araba.mediaMetadata.isBrowsable)
        assertEquals(true, araba.mediaMetadata.isPlayable)
        assertEquals("content", araba.mediaMetadata.artworkUri?.scheme)
        // Browsable and playable: without its own hint Android Auto draws it as a list row.
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM, araba.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM))
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, araba.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE))
        val empty = lists.first { it.mediaId == BrowseId.Playlist(8).id }
        assertEquals(false, empty.mediaMetadata.isPlayable)
        assertEquals("android.resource", empty.mediaMetadata.artworkUri?.scheme)
        assertEquals(2, children(BrowseId.Playlist(7))!!.size)
    }

    @Test
    fun downloadsFolderListsDownloadedSongsAsPlayableSongs() {
        val downloads = children(BrowseId.Downloads)!!
        assertEquals(listOf(BrowseId.FolderSong(BrowseId.Downloads, 0, vid(30)).id, BrowseId.FolderSong(BrowseId.Downloads, 1, vid(31)).id), downloads.map { it.mediaId })
        assertTrue(downloads.all { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable == false })
        assertEquals(listOf(vid(31)), children(BrowseId.Downloads, page = 1, pageSize = 1)!!.map { (BrowseId.parse(it.mediaId) as BrowseId.FolderSong).videoId })
        val folder = runBlocking { tree.item(BrowseId.Downloads.id) }!!
        assertEquals("Downloads", folder.mediaMetadata.title.toString())
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, folder.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE))
        library.downloads = emptyList()
        assertEquals(0, children(BrowseId.Downloads)!!.size)
    }

    @Test
    fun emptyAndVanishedFoldersAreEmptyNotErrors() {
        library.liked = emptyList()
        assertEquals(0, children(BrowseId.Liked)!!.size)
        assertEquals(0, children(BrowseId.Playlist(99))!!.size)
        assertNull(runBlocking { tree.children("plak:nonsense", 0, 10) })
        assertNull(runBlocking { tree.children(vid(1), 0, 10) })
    }

    @Test
    fun itemsCanBeLookedUpForSubscriptions() = runBlocking {
        assertEquals(true, tree.item(BrowseId.Liked.id)!!.mediaMetadata.isBrowsable)
        assertEquals(true, tree.item(BrowseId.Playlist(7).id)!!.mediaMetadata.isBrowsable)
        assertNull(tree.item(BrowseId.Playlist(99).id))
        assertNotNull(tree.item(BrowseId.FolderSong(BrowseId.Playlist(7), 1, vid(21)).id))
        assertEquals("Song 40", tree.item(BrowseId.SearchSong(testSong(40)).id)!!.mediaMetadata.title.toString())
        assertNull(tree.item("plak:nonsense"))
    }

    @Test
    fun searchResultsCarryTheirSong() {
        val items = tree.searchResults(listOf(testSong(1), testSong(2)))
        assertEquals(BrowseId.SearchSong(testSong(2)), BrowseId.parse(items[1].mediaId))
    }
}
