package app.plak.auto

import app.plak.auto.PlayRequestResolver.Entry
import app.plak.auto.PlayRequestResolver.Reason
import app.plak.auto.PlayRequestResolver.Result
import app.plak.innertube.NetworkException
import app.plak.innertube.Song
import app.plak.playback.SavedQueue
import app.plak.sorting.SongListId
import app.plak.sorting.SongSort
import app.plak.sorting.SongSortKey
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayRequestResolverTest {
    private val library = FakeLibrary(
        recent = (1..5).map(::testSong),
        liked = listOf(testSong(10), testSong(11), testSong(12)),
        lists = mapOf(7L to ("Araba" to listOf(testSong(20), testSong(21), testSong(20), testSong(22)))),
        downloads = listOf(testSong(40), testSong(41), testSong(42)),
    )
    private var searchResults: List<Song> = listOf(testSong(30), testSong(31))
    private var searchError: Exception? = null
    private val searches = mutableListOf<String>()
    private var saved: SavedQueue? = null

    private val resolver = PlayRequestResolver(
        library,
        search = { q -> searches += q; searchError?.let { throw it }; searchResults },
        savedQueue = { saved },
        shuffle = { it.reversed() },
    )

    private fun resolve(vararg requests: PlayRequest, startIndex: Int = 0, positionMs: Long = 0L, expand: Boolean = true) =
        runBlocking { resolver.resolve(requests.toList(), startIndex, positionMs, expand) }

    private fun Result.items() = this as Result.Items

    private fun Result.Items.videoIds() = entries.map { (it as Entry.FromSong).song.videoId }

    @Test
    fun ourOwnItemsPassThroughUntouched() {
        assertEquals(Result.PassThrough, resolve(PlayRequest(vid(1)), PlayRequest(vid(2), hasUri = true), startIndex = 1))
        assertEquals(Result.PassThrough, resolve(PlayRequest("anything", hasUri = true)))
        assertTrue(PlayRequestResolver.isPassThrough(listOf(PlayRequest(vid(1)))))
        assertTrue(searches.isEmpty())
    }

    @Test
    fun songFromAFolderPlaysTheWholeFolderFromThatSong() {
        val r = resolve(PlayRequest(BrowseId.FolderSong(BrowseId.Liked, 1, vid(11)).id)).items()
        assertEquals(listOf(vid(10), vid(11), vid(12)), r.videoIds())
        assertEquals(1, r.startIndex)
        assertEquals(0L, r.startPositionMs)
    }

    @Test
    fun songFromDownloadsPlaysTheDownloadsFromThatSongWithoutSearching() {
        val r = resolve(PlayRequest(BrowseId.FolderSong(BrowseId.Downloads, 2, vid(42)).id)).items()
        assertEquals(listOf(vid(40), vid(41), vid(42)), r.videoIds())
        assertEquals(2, r.startIndex)
        assertTrue(searches.isEmpty())
    }

    @Test
    fun duplicateSongInAPlaylistStartsAtTheChosenEntry() {
        val r = resolve(PlayRequest(BrowseId.FolderSong(BrowseId.Playlist(7), 2, vid(20)).id)).items()
        assertEquals(4, r.entries.size)
        assertEquals(2, r.startIndex)
    }

    @Test
    fun movedSongIsFoundByItsVideoId() {
        // The car still shows the old order: the song was at #0, it is now at #3.
        val r = resolve(PlayRequest(BrowseId.FolderSong(BrowseId.Recent, 0, vid(4)).id)).items()
        assertEquals(3, r.startIndex)
    }

    @Test
    fun songThatLeftTheFolderStillPlaysTheFolderNearWhereItWas() {
        val r = resolve(PlayRequest(BrowseId.FolderSong(BrowseId.Recent, 9, vid(99)).id)).items()
        assertEquals(5, r.entries.size)
        assertEquals(4, r.startIndex)
    }

    @Test
    fun folderPlaysFromItsStartAndEmptyOrMissingFoldersFail() {
        val r = resolve(PlayRequest(BrowseId.Playlist(7).id)).items()
        assertEquals(0, r.startIndex)
        assertEquals(4, r.entries.size)
        library.liked = emptyList()
        assertEquals(Result.Failed(Reason.NothingHere), resolve(PlayRequest(BrowseId.Liked.id)))
        assertEquals(Result.Failed(Reason.NothingHere), resolve(PlayRequest(BrowseId.Playlist(8).id)))
        assertEquals(Result.Failed(Reason.NothingHere), resolve(PlayRequest(BrowseId.Root.id)))
        assertEquals(Result.Failed(Reason.NothingHere), resolve(PlayRequest("plak:nonsense")))
    }

    @Test
    fun addingASongFromAFolderAddsOnlyThatSong() {
        val r = resolve(PlayRequest(BrowseId.FolderSong(BrowseId.Liked, 2, vid(12)).id), expand = false).items()
        assertEquals(listOf(vid(12)), r.videoIds())
        assertEquals(
            Result.Failed(Reason.NothingHere),
            resolve(PlayRequest(BrowseId.FolderSong(BrowseId.Liked, 2, vid(99)).id), expand = false),
        )
    }

    @Test
    fun searchResultPlaysItsOwnSongWithoutTheNetwork() {
        val song = testSong(40)
        val r = resolve(PlayRequest(BrowseId.SearchSong(song).id)).items()
        assertEquals(listOf(song), r.entries.map { (it as Entry.FromSong).song })
        assertTrue(searches.isEmpty())
    }

    @Test
    fun voiceQueryPlaysTheBestResult() {
        val r = resolve(PlayRequest("", searchQuery = "  daft punk ")).items()
        assertEquals(listOf(vid(30)), r.videoIds())
        assertEquals(listOf("daft punk"), searches)
    }

    @Test
    fun voiceQueryWithoutResultsOrNetworkFails() {
        searchResults = emptyList()
        assertEquals(Result.Failed(Reason.NoResults("xyz")), resolve(PlayRequest("", searchQuery = "xyz")))
        searchError = NetworkException("offline")
        assertEquals(Result.Failed(Reason.Network), resolve(PlayRequest("", searchQuery = "xyz")))
        searchError = SearchTimeoutException()
        assertEquals(Result.Failed(Reason.Network), resolve(PlayRequest("", searchQuery = "xyz")))
        searchError = IllegalStateException("bug")
        assertTrue((resolve(PlayRequest("", searchQuery = "xyz")) as Result.Failed).reason is Reason.Unexpected)
    }

    @Test
    fun playMusicResumesTheSavedQueueFirst() {
        saved = SavedQueue.of(listOf(testSong(50), testSong(51)), currentIndex = 1, positionMs = 1234L, repeatMode = 2)
        for (request in listOf(PlayRequest("", searchQuery = ""), PlayRequest("", searchQuery = null), PlayRequest("", searchQuery = "  "))) {
            val r = resolve(request).items()
            assertEquals(listOf(vid(50), vid(51)), r.videoIds())
            assertEquals(1, r.startIndex)
            assertEquals(1234L, r.startPositionMs)
            assertEquals(2, r.repeatMode)
        }
        assertTrue(searches.isEmpty())
    }

    @Test
    fun playMusicFallsBackToLikedSongsShuffledThenRecentThenFails() {
        val liked = resolve(PlayRequest("", searchQuery = "")).items()
        assertEquals(listOf(vid(12), vid(11), vid(10)), liked.videoIds())
        assertEquals(null, liked.repeatMode)
        library.liked = emptyList()
        assertEquals((1..5).map(::vid), resolve(PlayRequest("", searchQuery = "")).items().videoIds())
        library.recent = emptyList()
        assertEquals(Result.Failed(Reason.LibraryEmpty), resolve(PlayRequest("", searchQuery = "")))
    }

    @Test
    fun severalItemsAreNotExpandedAndKeepTheirStart() {
        val r = resolve(
            PlayRequest(vid(1)),
            PlayRequest(BrowseId.Playlist(7).id),
            PlayRequest(BrowseId.FolderSong(BrowseId.Liked, 0, vid(10)).id),
            startIndex = 2,
            positionMs = 500L,
        ).items()
        assertEquals(Entry.Original(0), r.entries[0])
        assertEquals(6, r.entries.size)
        assertEquals(Entry.FromSong(testSong(10)), r.entries[5])
        assertEquals(5, r.startIndex)
        assertEquals(500L, r.startPositionMs)
    }

    @Test
    fun songFromASortedFolderQueuesTheShownOrderFromThatSong() {
        // Liked songs oldest first: the car shows 12, 11, 10; the third one is tapped.
        library.sorts = mapOf(SongListId.Liked to SongSort(SongSortKey.ADDED, descending = false))
        val r = resolve(PlayRequest(BrowseId.FolderSong(BrowseId.Liked, 2, vid(10)).id)).items()
        assertEquals(listOf(vid(12), vid(11), vid(10)), r.videoIds())
        assertEquals(2, r.startIndex)
    }

    @Test
    fun sortedPlaylistPlaysFromItsStartInTheShownOrder() {
        library.sorts = mapOf(SongListId.Playlist(7) to SongSort(SongSortKey.TITLE, descending = true))
        val r = resolve(PlayRequest(BrowseId.Playlist(7).id)).items()
        assertEquals(listOf(vid(22), vid(21), vid(20), vid(20)), r.videoIds())
        assertEquals(0, r.startIndex)
    }

    @Test
    fun requestMadeBeforeTheOrderChangedStillPlaysTheTappedSong() {
        // The car showed the default order (10, 11, 12) and the first song was tapped; the order
        // was changed on the phone before the request arrived.
        val id = BrowseId.FolderSong(BrowseId.Liked, 0, vid(10)).id
        library.sorts = mapOf(SongListId.Liked to SongSort(SongSortKey.ADDED, descending = false))
        val r = resolve(PlayRequest(id)).items()
        assertEquals(listOf(vid(12), vid(11), vid(10)), r.videoIds())
        assertEquals(vid(10), r.videoIds()[r.startIndex])
        assertEquals(listOf(vid(10)), resolve(PlayRequest(id), expand = false).items().videoIds())
    }

    @Test
    fun playMusicIgnoresTheChosenOrders() {
        library.liked = listOf(testSong(10), testSong(12), testSong(11))
        library.sorts = mapOf(
            SongListId.Liked to SongSort(SongSortKey.TITLE),
            SongListId.Recent to SongSort(SongSortKey.TITLE, descending = true),
        )
        // The stored liked order, shuffled (reversed here), not the title order.
        assertEquals(listOf(vid(11), vid(12), vid(10)), resolve(PlayRequest("", searchQuery = "")).items().videoIds())
        library.liked = emptyList()
        assertEquals((1..5).map(::vid), resolve(PlayRequest("", searchQuery = "")).items().videoIds())
    }
}
