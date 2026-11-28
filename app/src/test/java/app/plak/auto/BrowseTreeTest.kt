package app.plak.auto

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants
import app.plak.innertube.NetworkException
import app.plak.innertube.Shelf
import app.plak.library.PlayStats
import app.plak.sorting.PlaylistSort
import app.plak.sorting.PlaylistSortKey
import app.plak.sorting.SongListId
import app.plak.sorting.SongSort
import app.plak.sorting.SongSortKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
    private val catalog = FakeCarCatalog()
    private var now = 0L
    private val folders = CatalogFolders(catalog, unconfinedScope(), clock = { now })
    private val tree = BrowseTree(
        library,
        folders,
        BrowseTree.Labels(
            "Recently played", "Liked songs", "Playlists", "Downloads", "Explore",
            songsGroup = "Songs", albumsGroup = "Albums", artistsGroup = "Artists", playlistsGroup = "Lists",
            shuffle = "Shuffle",
        ) { "$it songs" },
        artworkUri = { url -> ArtworkUris.contentUri("app.plak.artwork", url)?.let(Uri::parse) },
        icons = BrowseTree.Icons(
            recent = Uri.parse("android.resource://app.plak/drawable/history"),
            liked = null,
            playlists = null,
            downloads = null,
            explore = Uri.parse("android.resource://app.plak/drawable/explore"),
            emptyPlaylist = Uri.parse("android.resource://app.plak/drawable/note"),
            shuffle = Uri.parse("android.resource://app.plak/drawable/shuffle"),
        ),
    )

    private fun children(parent: BrowseId, page: Int = 0, pageSize: Int = Int.MAX_VALUE) =
        runBlocking { tree.children(parent.id, page, pageSize) }

    private fun item(id: BrowseId) = runBlocking { tree.item(id.id) }

    /** The songs of [folder], without its "Shuffle" row. */
    private fun videoIds(folder: BrowseId.SongFolder) =
        children(folder)!!.mapNotNull { BrowseId.parse(it.mediaId) as? BrowseId.FolderSong }.map { it.videoId }

    /** The user's playlists in the Playlists tab, after the recently played tile. */
    private fun playlistIds() = children(BrowseId.Playlists)!!.drop(1).map { (BrowseId.parse(it.mediaId) as BrowseId.Playlist).playlistId }

    private fun MediaItem.style(key: String) = mediaMetadata.extras?.getInt(key)

    private fun MediaItem.group() = mediaMetadata.extras?.getString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE)

    private fun MediaItem.isGridTile() =
        style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM) == MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM

    private fun MediaItem.title() = mediaMetadata.title.toString()

    /** A home page: songs and tiles mixed, an artist-only shelf, and a song shelf. */
    private fun homePage() = listOf(
        Shelf("Quick picks", listOf(testSong(1), albumItem(1), testSong(2), playlistItem(1))),
        Shelf("Artists", listOf(artistItem(1), artistItem(2))),
        Shelf("New songs", listOf(testSong(3))),
    )

    @Test
    fun rootHasFourBrowsableFoldersExploreLast() {
        val root = children(BrowseId.Root)!!
        assertEquals(listOf("Liked songs", "Playlists", "Downloads", "Explore"), root.map { it.title() })
        assertEquals(listOf(BrowseId.Liked.id, BrowseId.Playlists.id, BrowseId.Downloads.id, BrowseId.Explore.id), root.map { it.mediaId })
        assertEquals(BrowseTree.ROOT_CHILDREN, root.size)
        assertTrue(root.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
        assertEquals("explore", root[3].mediaMetadata.artworkUri?.lastPathSegment)
        assertEquals(2, runBlocking { tree.children(BrowseId.Root.id, 0, 10, rootLimit = 2) }!!.size)
        assertEquals(BrowseId.Root.id, tree.root().mediaId)
        assertEquals("Explore", item(BrowseId.Explore)!!.title())
        // Listing the tabs costs no catalog request.
        assertEquals(emptyList<String>(), catalog.calls)
    }

    @Test
    fun songFoldersAreListsOfPlayableSongsWithLocalArtwork() {
        val recent = children(BrowseId.Recent)!!
        // The "Shuffle" row, then the songs.
        assertEquals(61, recent.size)
        val first = recent[1]
        assertEquals(BrowseId.FolderSong(BrowseId.Recent, 0, vid(1)).id, first.mediaId)
        assertEquals("Song 1", first.title())
        assertEquals("Artist 1", first.mediaMetadata.artist.toString())
        assertEquals(true, first.mediaMetadata.isPlayable)
        assertEquals("content", first.mediaMetadata.artworkUri?.scheme)
        val folder = children(BrowseId.Root)!!.first { it.mediaId == BrowseId.Liked.id }
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, folder.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE))
        val playlists = children(BrowseId.Root)!!.first { it.mediaId == BrowseId.Playlists.id }
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM, playlists.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE))
    }

    @Test
    fun recentlyPlayedIsTheFirstTileOfThePlaylistsTab() {
        val lists = children(BrowseId.Playlists)!!
        assertEquals(listOf(BrowseId.Recent.id, BrowseId.Playlist(7).id, BrowseId.Playlist(8).id), lists.map { it.mediaId })
        val recent = lists[0]
        assertEquals("Recently played", recent.title())
        assertEquals("history", recent.mediaMetadata.artworkUri?.lastPathSegment)
        assertEquals(true, recent.mediaMetadata.isBrowsable)
        // Only browsable: the car would play a playable tile on tap instead of opening its list.
        assertEquals(false, recent.mediaMetadata.isPlayable)
        // A grid tile like the playlists next to it; its own songs are a list.
        assertTrue(recent.isGridTile())
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, recent.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE))
        assertEquals(61, children(BrowseId.Recent)!!.size)
        assertEquals(BrowseId.Recent.id, item(BrowseId.Recent)!!.mediaId)
        // The item count the change notifications give for the Playlists folder.
        assertEquals(library.lists.size + PLAYLISTS_LEADING_TILES, lists.size)
        assertEquals(listOf(BrowseId.Recent.id), children(BrowseId.Playlists, page = 0, pageSize = 1)!!.map { it.mediaId })

        library.recent = emptyList()
        assertEquals(false, children(BrowseId.Playlists)!![0].mediaMetadata.isPlayable)
        assertEquals(false, item(BrowseId.Recent)!!.mediaMetadata.isPlayable)
        assertEquals(0, children(BrowseId.Recent)!!.size)
    }

    @Test
    fun pagingIsHonoured() {
        // The "Shuffle" row is the first item of the first page; the pages after it shift by one.
        assertEquals(BrowseId.Shuffle(BrowseId.Recent).id, children(BrowseId.Recent, page = 0, pageSize = 20)!![0].mediaId)
        assertEquals((20..39).map(::vid), children(BrowseId.Recent, page = 1, pageSize = 20)!!.map { BrowseId.parse(it.mediaId).let { id -> (id as BrowseId.FolderSong).videoId } })
        assertEquals(listOf(BrowseId.FolderSong(BrowseId.Recent, 59, vid(60)).id), children(BrowseId.Recent, page = 3, pageSize = 20)!!.map { it.mediaId })
        assertEquals(0, children(BrowseId.Recent, page = 4, pageSize = 20)!!.size)
        assertEquals(listOf(1, 2), listOf(1, 2, 3).page(0, 2))
        assertEquals(listOf(3), listOf(1, 2, 3).page(1, 2))
        assertEquals(emptyList<Int>(), listOf(1, 2, 3).page(-1, 2))
        assertEquals(emptyList<Int>(), listOf(1, 2, 3).page(Int.MAX_VALUE, Int.MAX_VALUE))
    }

    @Test
    fun playlistsAreTilesThatOpenTheirSongs() {
        val lists = children(BrowseId.Playlists)!!
        val araba = lists.first { it.mediaId == BrowseId.Playlist(7).id }
        assertEquals("Araba", araba.title())
        assertEquals("2 songs", araba.mediaMetadata.subtitle.toString())
        assertEquals(true, araba.mediaMetadata.isBrowsable)
        // Only browsable: the car would play a playable tile on tap instead of opening it.
        assertEquals(false, araba.mediaMetadata.isPlayable)
        assertEquals("content", araba.mediaMetadata.artworkUri?.scheme)
        assertTrue(araba.isGridTile())
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, araba.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE))
        val empty = lists.first { it.mediaId == BrowseId.Playlist(8).id }
        assertEquals(false, empty.mediaMetadata.isPlayable)
        assertEquals("android.resource", empty.mediaMetadata.artworkUri?.scheme)
        assertEquals(
            listOf(BrowseId.Shuffle(BrowseId.Playlist(7)).id, BrowseId.FolderSong(BrowseId.Playlist(7), 0, vid(20)).id, BrowseId.FolderSong(BrowseId.Playlist(7), 1, vid(21)).id),
            children(BrowseId.Playlist(7))!!.map { it.mediaId },
        )
        assertEquals(0, children(BrowseId.Playlist(8))!!.size)
    }

    @Test
    fun aListOfSongsStartsWithAShuffleRowFromTwoSongsOn() {
        val shuffle = children(BrowseId.Downloads)!![0]
        assertEquals(BrowseId.Shuffle(BrowseId.Downloads).id, shuffle.mediaId)
        assertEquals("Shuffle", shuffle.title())
        assertEquals("2 songs", shuffle.mediaMetadata.subtitle.toString())
        assertEquals("shuffle", shuffle.mediaMetadata.artworkUri?.lastPathSegment)
        assertEquals(true, shuffle.mediaMetadata.isPlayable)
        assertEquals(false, shuffle.mediaMetadata.isBrowsable)
        // A list row like the songs under it.
        assertNull(shuffle.mediaMetadata.extras)
        // The car can look it up again (a subscription, a restored screen).
        assertEquals("Shuffle", item(BrowseId.Shuffle(BrowseId.Downloads))!!.title())
        // A single song: nothing to shuffle.
        assertEquals(listOf(BrowseId.FolderSong(BrowseId.Liked, 0, vid(10)).id), children(BrowseId.Liked)!!.map { it.mediaId })
        assertNull(item(BrowseId.Shuffle(BrowseId.Liked)))
        // Shelves and artists mix kinds: no "Shuffle" row.
        catalog.home = ::homePage
        assertTrue(children(BrowseId.HomeShelf(0))!!.none { BrowseId.parse(it.mediaId) is BrowseId.Shuffle })
        assertNull(item(BrowseId.Shuffle(BrowseId.HomeShelf(0))))
        // The item counts the change notifications give match what the car is shown.
        assertEquals(songFolderSize(library.downloads.size), children(BrowseId.Downloads)!!.size)
        assertEquals(songFolderSize(library.liked.size), children(BrowseId.Liked)!!.size)
        assertEquals(songFolderSize(0), children(BrowseId.Playlist(8))!!.size)
    }

    @Test
    fun downloadsFolderListsDownloadedSongsAsPlayableSongs() {
        val downloads = children(BrowseId.Downloads)!!
        assertEquals(
            listOf(BrowseId.Shuffle(BrowseId.Downloads).id, BrowseId.FolderSong(BrowseId.Downloads, 0, vid(30)).id, BrowseId.FolderSong(BrowseId.Downloads, 1, vid(31)).id),
            downloads.map { it.mediaId },
        )
        assertTrue(downloads.all { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable == false })
        assertEquals(listOf(vid(31)), children(BrowseId.Downloads, page = 2, pageSize = 1)!!.map { (BrowseId.parse(it.mediaId) as BrowseId.FolderSong).videoId })
        val folder = item(BrowseId.Downloads)!!
        assertEquals("Downloads", folder.title())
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
        assertNull(runBlocking { tree.children("plak:album/bad id", 0, 10) })
    }

    @Test
    fun itemsCanBeLookedUpForSubscriptions() = runBlocking {
        assertEquals(true, tree.item(BrowseId.Liked.id)!!.mediaMetadata.isBrowsable)
        assertEquals(true, tree.item(BrowseId.Playlist(7).id)!!.mediaMetadata.isBrowsable)
        assertNull(tree.item(BrowseId.Playlist(99).id))
        assertNotNull(tree.item(BrowseId.FolderSong(BrowseId.Playlist(7), 1, vid(21)).id))
        assertEquals("Song 40", tree.item(BrowseId.SearchSong(testSong(40)).id)!!.title())
        assertNull(tree.item("plak:nonsense"))
    }

    @Test
    fun searchResultsCarryTheirSong() {
        val items = tree.searchResults(listOf(testSong(1), testSong(2)))
        assertEquals(BrowseId.SearchSong(testSong(2)), BrowseId.parse(items[1].mediaId))
        assertEquals(listOf("Songs", "Songs"), items.map { it.group() })
    }

    @Test
    fun searchResultsGroupSongsAlbumsArtistsAndPlaylistsInThatOrder() {
        val more = CatalogSearch.Results(listOf(albumItem(1), albumItem(2)), listOf(artistItem(1)), listOf(playlistItem(1)))
        val items = tree.searchResults(listOf(testSong(1)), more)
        assertEquals(
            listOf(
                BrowseId.SearchSong(testSong(1)).id,
                BrowseId.Album(albumItem(1).browseId).id,
                BrowseId.Album(albumItem(2).browseId).id,
                BrowseId.Artist(artistItem(1).browseId).id,
                BrowseId.ServicePlaylist(playlistItem(1).playlistId).id,
            ),
            items.map { it.mediaId },
        )
        assertEquals(listOf("Songs", "Albums", "Albums", "Artists", "Lists"), items.map { it.group() })
        // Songs as list rows, the rest as grid tiles with their cover.
        assertEquals(listOf(false, true, true, true, true), items.map { it.isGridTile() })
        assertTrue(items.all { it.mediaMetadata.artworkUri?.scheme == "content" })
        // Tiles only open: a playable tile would play on tap.
        assertEquals(listOf(true, false, false, false, false), items.map { it.mediaMetadata.isPlayable })
        assertTrue(items.drop(1).all { it.mediaMetadata.isBrowsable == true })
        assertEquals(MediaMetadata.MEDIA_TYPE_ALBUM, items[1].mediaMetadata.mediaType)
        assertEquals(MediaMetadata.MEDIA_TYPE_ARTIST, items[3].mediaMetadata.mediaType)
        assertEquals(MediaMetadata.MEDIA_TYPE_PLAYLIST, items[4].mediaMetadata.mediaType)
        assertEquals("Artist 1", items[1].mediaMetadata.subtitle.toString())
        // Every result id is one the tree answers again.
        catalog.albums[albumItem(1).browseId] = songsContent("Album 1", 5, 6)
        assertEquals(3, children(BrowseId.parse(items[1].mediaId)!!)!!.size)
    }

    @Test
    fun aShelfTakesTheFirstCoverTheCarCanShow() {
        val mixCover = playlistItem(1).copy(thumbnailUrl = "https://example.com/mix.jpg")
        catalog.home = {
            listOf(
                Shelf("New releases", listOf(mixCover, albumItem(2))),
                Shelf("Only mixes", listOf(mixCover)),
                Shelf("Normal", listOf(albumItem(3), albumItem(4))),
            )
        }
        val shelves = children(BrowseId.Explore)!!
        fun source(i: Int) = ArtworkUris.sourceUrl(shelves[i].mediaMetadata.artworkUri!!.pathSegments)
        assertEquals("https://i.ytimg.com/vi/a2/hq.jpg", source(0))
        // No usable cover at all: no artwork, as before.
        assertEquals(null, shelves[1].mediaMetadata.artworkUri)
        assertEquals("https://i.ytimg.com/vi/a3/hq.jpg", source(2))
        // Opening the shelf by id gives the same cover.
        assertEquals(shelves[0].mediaMetadata.artworkUri, item(BrowseId.HomeShelf(0))!!.mediaMetadata.artworkUri)
    }

    @Test
    fun exploreListsTheHomeShelvesAsFolders() {
        catalog.home = ::homePage
        val shelves = children(BrowseId.Explore)!!
        assertEquals(listOf("Quick picks", "Artists", "New songs"), shelves.map { it.title() })
        assertEquals((0..2).map { BrowseId.HomeShelf(it).id }, shelves.map { it.mediaId })
        assertTrue(shelves.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false })
        // Each shelf shows the cover of its first item.
        assertTrue(shelves.all { it.mediaMetadata.artworkUri?.scheme == "content" })
        // Inside a shelf: songs as list rows, albums, artists and playlists as grid tiles.
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM, shelves[0].style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE))
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, shelves[0].style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE))
        assertEquals("Artists", item(BrowseId.HomeShelf(1))!!.title())
        assertEquals(listOf("home"), catalog.calls)
    }

    @Test
    fun aShelfMixesPlayableSongsAndBrowsableTiles() {
        catalog.home = ::homePage
        val items = children(BrowseId.HomeShelf(0))!!
        // The index in a song's id counts the songs only.
        assertEquals(
            listOf(
                BrowseId.FolderSong(BrowseId.HomeShelf(0), 0, vid(1)).id,
                BrowseId.Album(albumItem(1).browseId).id,
                BrowseId.FolderSong(BrowseId.HomeShelf(0), 1, vid(2)).id,
                BrowseId.ServicePlaylist(playlistItem(1).playlistId).id,
            ),
            items.map { it.mediaId },
        )
        assertEquals(listOf(true, false, true, false), items.map { it.mediaMetadata.isPlayable })
        assertEquals(listOf(false, true, false, true), items.map { it.mediaMetadata.isBrowsable })
        assertEquals(listOf(false, true, false, true), items.map { it.isGridTile() })
        assertTrue(items.all { it.group() == null })
        val artists = children(BrowseId.HomeShelf(1))!!
        assertTrue(artists.all { it.mediaMetadata.isBrowsable == true && it.mediaMetadata.isPlayable == false && it.isGridTile() })
        assertEquals("Song 2", item(BrowseId.FolderSong(BrowseId.HomeShelf(0), 1, vid(2)))!!.title())
        // All of it from the one home page in memory.
        assertEquals(listOf("home"), catalog.calls)
    }

    @Test
    fun aShelfPastTheEndOfTheHomePageIsAnEmptyFolder() {
        catalog.home = ::homePage
        assertEquals(0, children(BrowseId.HomeShelf(7))!!.size)
        val shelf = item(BrowseId.HomeShelf(7))!!
        assertEquals(true, shelf.mediaMetadata.isBrowsable)
        assertEquals("Explore", shelf.title())
        assertNull(item(BrowseId.FolderSong(BrowseId.HomeShelf(7), 0, vid(1))))
    }

    @Test
    fun exploreShowsANewerHomePageOnlyOnItsFirstPageAfterTheAgeLimit() {
        catalog.home = ::homePage
        assertEquals(3, children(BrowseId.Explore)!!.size)
        catalog.home = { listOf(Shelf("Other", listOf(testSong(9)))) }
        now += CatalogFolders.HOME_MAX_AGE_MS + 1
        // A later page, a shelf, a song: still the page the car shows.
        assertEquals(listOf("Artists"), children(BrowseId.Explore, page = 1, pageSize = 1)!!.map { it.title() })
        assertEquals("Song 3", children(BrowseId.HomeShelf(2))!![0].title())
        assertEquals(listOf("home"), catalog.calls)
        // The tab opened again: the new home page.
        assertEquals(listOf("Other"), children(BrowseId.Explore)!!.map { it.title() })
        assertEquals(0, children(BrowseId.HomeShelf(2))!!.size)
        assertEquals(listOf("home", "home"), catalog.calls)
    }

    @Test
    fun albumAndPlaylistFoldersListTheirSongsAfterAShuffleRow() {
        catalog.albums["MPREb_x"] = songsContent("Big Album", 1, 2, 3)
        catalog.playlists["PLx"] = songsContent("Road Mix", 4, 5)
        val album = children(BrowseId.Album("MPREb_x"))!!
        assertEquals(
            listOf(BrowseId.Shuffle(BrowseId.Album("MPREb_x")).id) +
                (0..2).map { BrowseId.FolderSong(BrowseId.Album("MPREb_x"), it, vid(it + 1)).id },
            album.map { it.mediaId },
        )
        assertTrue(album.all { it.mediaMetadata.isPlayable == true && it.mediaMetadata.isBrowsable == false })
        assertEquals("3 songs", album[0].mediaMetadata.subtitle.toString())
        assertEquals(BrowseId.Shuffle(BrowseId.ServicePlaylist("PLx")).id, children(BrowseId.ServicePlaylist("PLx"))!![0].mediaId)
        assertEquals(3, children(BrowseId.ServicePlaylist("PLx"))!!.size)
        val albumItem = item(BrowseId.Album("MPREb_x"))!!
        assertEquals("Big Album", albumItem.title())
        // Only browsable: tapping the tile opens the album.
        assertEquals(false, albumItem.mediaMetadata.isPlayable)
        assertEquals(true, albumItem.mediaMetadata.isBrowsable)
        assertTrue(albumItem.isGridTile())
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM, albumItem.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE))
        assertEquals("Road Mix", item(BrowseId.ServicePlaylist("PLx"))!!.title())
        assertEquals("Song 3", item(BrowseId.FolderSong(BrowseId.Album("MPREb_x"), 2, vid(3)))!!.title())
        assertEquals("Shuffle", item(BrowseId.Shuffle(BrowseId.Album("MPREb_x")))!!.title())
        // Subscribing (the item), paging and looking up a song: one load per folder.
        assertEquals(listOf("album", "playlist"), catalog.calls)
    }

    @Test
    fun artistFolderListsEveryShelfUnderItsTitle() {
        catalog.artists["UCx"] = CatalogContent(
            "Singer", null, null,
            listOf(
                CatalogContent.Entry(testSong(1), "Top songs"),
                CatalogContent.Entry(testSong(2), "Top songs"),
                CatalogContent.Entry(albumItem(1), "Albums"),
                CatalogContent.Entry(testSong(3), "Videos"),
                CatalogContent.Entry(artistItem(2), "Fans might also like"),
            ),
        )
        val items = children(BrowseId.Artist("UCx"))!!
        assertEquals(listOf("Top songs", "Top songs", "Albums", "Videos", "Fans might also like"), items.map { it.group() })
        assertEquals(BrowseId.FolderSong(BrowseId.Artist("UCx"), 2, vid(3)).id, items[3].mediaId)
        assertEquals(listOf(false, false, true, false, true), items.map { it.isGridTile() })
        val artist = item(BrowseId.Artist("UCx"))!!
        assertEquals("Singer", artist.title())
        assertEquals(false, artist.mediaMetadata.isPlayable)
        // No picture: the note icon instead of a blank tile.
        assertEquals("note", artist.mediaMetadata.artworkUri?.lastPathSegment)
        // Its own children mix kinds: folders as tiles, songs as rows.
        assertEquals(MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM, artist.style(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE))
    }

    @Test
    fun aCatalogFolderThatCannotBeLoadedFailsInsteadOfBeingEmpty() {
        catalog.error = NetworkException("offline")
        for (id in listOf(BrowseId.Explore, BrowseId.HomeShelf(0), BrowseId.Album("MPREb_x"), BrowseId.Artist("UCx"), BrowseId.ServicePlaylist("PLx"))) {
            try {
                children(id)
                fail("expected a failure for $id")
            } catch (e: NetworkException) {
                // The session callback turns it into "no connection".
                assertEquals(LoadFailure.NO_CONNECTION, LoadFailure.of(e))
            }
        }
        // Failures are not kept: once the network is back the folder loads.
        catalog.error = null
        catalog.albums["MPREb_x"] = songsContent("A", 1)
        assertEquals(1, children(BrowseId.Album("MPREb_x"))!!.size)
    }

    @Test
    fun tappingASongOfALoadedFolderQueuesWhatItShowsWithoutASecondRequest() {
        catalog.albums["MPREb_x"] = songsContent("Big Album", 1, 2, 3)
        catalog.home = ::homePage
        val resolver = PlayRequestResolver(library, folders::songsOf, search = { emptyList() }, savedQueue = { null })
        // [0] is the "Shuffle" row: [2] is the album's second song.
        val albumSong = children(BrowseId.Album("MPREb_x"))!![2].mediaId
        val shelfSong = children(BrowseId.HomeShelf(0))!![2].mediaId
        val album = runBlocking { resolver.resolve(listOf(PlayRequest(albumSong)), 0, 0L, expand = true) } as PlayRequestResolver.Result.Items
        assertEquals((1..3).map(::testSong), album.entries.map { (it as PlayRequestResolver.Entry.FromSong).song })
        assertEquals(1, album.startIndex)
        val shelf = runBlocking { resolver.resolve(listOf(PlayRequest(shelfSong)), 0, 0L, expand = true) } as PlayRequestResolver.Result.Items
        assertEquals(listOf(testSong(1), testSong(2)), shelf.entries.map { (it as PlayRequestResolver.Entry.FromSong).song })
        assertEquals(1, shelf.startIndex)
        assertEquals(listOf("album", "home"), catalog.calls)
    }

    @Test
    fun defaultOrdersAreTheStoredOrders() {
        library.liked = listOf(testSong(12), testSong(10), testSong(11))
        library.downloads = listOf(testSong(31), testSong(30))
        library.lists = mapOf(
            7L to ("Araba" to listOf(testSong(22), testSong(20), testSong(21))),
            8L to ("Boş" to emptyList()),
            9L to ("Akşam" to listOf(testSong(1))),
        )
        // Arranged by hand: the positions do not follow when the songs were added.
        library.addedAt = { _, position -> 10L - position }
        // The history agrees with the recent list, as in the database: newest first.
        library.stats = (1..60).associate { vid(it) to PlayStats(plays = it % 3, lastPlayedAt = 1_000L - it) }
        assertEquals((1..60).map(::vid), videoIds(BrowseId.Recent))
        assertEquals(listOf(vid(12), vid(10), vid(11)), videoIds(BrowseId.Liked))
        assertEquals(listOf(vid(22), vid(20), vid(21)), videoIds(BrowseId.Playlist(7)))
        assertEquals(listOf(vid(31), vid(30)), videoIds(BrowseId.Downloads))
        assertEquals(listOf(7L, 8L, 9L), playlistIds())
        assertEquals(0, library.bytesReads)
    }

    @Test
    fun everyFolderFollowsTheOrderChosenOnThePhone() {
        library.recent = (1..5).map(::testSong)
        library.liked = listOf(testSong(12), testSong(10), testSong(11))
        library.downloads = listOf(testSong(30), testSong(31), testSong(32))
        library.lists = mapOf(
            7L to ("Araba" to listOf(testSong(20), testSong(21), testSong(22))),
            8L to ("Boş" to emptyList()),
            9L to ("Akşam" to listOf(testSong(1))),
        )
        library.addedAt = { _, position -> listOf(5L, 9L, 1L)[position] }
        library.stats = mapOf(
            vid(1) to PlayStats(1, 50L), vid(2) to PlayStats(4, 40L), vid(3) to PlayStats(2, 30L),
            vid(4) to PlayStats(4, 20L), vid(5) to PlayStats(1, 10L),
        )
        library.bytes = mapOf(vid(30) to 5L, vid(31) to 9L)
        library.sorts = mapOf(
            SongListId.Liked to SongSort(SongSortKey.ADDED, descending = false),
            SongListId.Recent to SongSort(SongSortKey.PLAY_COUNT),
            SongListId.Downloads to SongSort(SongSortKey.SIZE),
            SongListId.Playlist(7) to SongSort(SongSortKey.ADDED),
        )
        library.playlistOrder = PlaylistSort(PlaylistSortKey.NAME)

        // Oldest like first; the ids carry the position shown.
        assertEquals(listOf(vid(11), vid(10), vid(12)), videoIds(BrowseId.Liked))
        assertEquals(BrowseId.FolderSong(BrowseId.Liked, 0, vid(11)).id, children(BrowseId.Liked)!![1].mediaId)
        assertEquals("Song 11", runBlocking { tree.item(BrowseId.FolderSong(BrowseId.Liked, 0, vid(11)).id) }!!.title())
        // Largest first; a song whose size is unknown comes last.
        assertEquals(listOf(vid(31), vid(30), vid(32)), videoIds(BrowseId.Downloads))
        assertEquals(1, library.bytesReads)
        // Latest added first, by the date of each entry.
        assertEquals(listOf(vid(21), vid(20), vid(22)), videoIds(BrowseId.Playlist(7)))
        // Neither order needs the play history.
        assertEquals(0, library.statsReads)
        // Most played first; equal counts keep the recent order.
        assertEquals(listOf(vid(2), vid(4), vid(3), vid(1), vid(5)), videoIds(BrowseId.Recent))
        assertEquals(1, library.statsReads)
        // The recently played tile stays first, whatever order the playlists are in.
        assertEquals(BrowseId.Recent.id, children(BrowseId.Playlists)!![0].mediaId)
        assertEquals(listOf(9L, 7L, 8L), playlistIds())
        assertEquals(1, library.bytesReads)
    }
}
