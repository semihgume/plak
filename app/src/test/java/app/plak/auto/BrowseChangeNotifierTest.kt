package app.plak.auto

import app.plak.innertube.Song
import app.plak.library.PlaylistSummary
import app.plak.sorting.PlaylistSort
import app.plak.sorting.PlaylistSortKey
import app.plak.sorting.SongListId
import app.plak.sorting.SongSort
import app.plak.sorting.SongSortKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Runs on the test scheduler: one thread and virtual time, so every flow has subscribed before a
 * test changes anything (a value set before that would be taken as the state the car already
 * loaded and skipped), and the coalescing delay passes exactly when a test lets it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BrowseChangeNotifierTest {
    private val recent = MutableStateFlow(listOf(testSong(1)))
    private val liked = MutableStateFlow(emptyList<Song>())
    private val playlists = MutableStateFlow(listOf(summary(7, 1)))
    private val downloaded = MutableStateFlow(listOf(testSong(5)))
    private val songSorts = HashMap<SongListId, MutableStateFlow<SongSort>>()
    private val playlistOrder = MutableStateFlow(PlaylistSort.DEFAULT)
    private val notified = mutableListOf<Pair<String, Int>>()

    private fun sortOf(list: SongListId): MutableStateFlow<SongSort> = songSorts.getOrPut(list) { MutableStateFlow(list.default) }

    private fun summary(id: Long, count: Int) = PlaylistSummary(id, "P$id", count, emptyList(), 0L, 0L)

    /** Starts a notifier in the test's background scope and lets every flow subscribe. */
    private fun notifierTest(body: suspend TestScope.() -> Unit) = runTest {
        BrowseChangeNotifier(
            backgroundScope, recent, liked, playlists, downloaded,
            songSort = ::sortOf,
            playlistSort = playlistOrder,
            delayMs = DELAY_MS,
        ) { id, count ->
            notified += id to count
        }.start()
        runCurrent()
        body()
    }

    /**
     * Lets the changes made so far go out: the coalescing delay passes and everything due runs.
     * (`advanceUntilIdle` would not do: it stops once only background work is left.)
     */
    private fun TestScope.settle() {
        advanceTimeBy(DELAY_MS)
        runCurrent()
    }

    @Test
    fun initialValuesAreNotNotified() = notifierTest {
        settle()
        assertEquals(emptyList<Pair<String, Int>>(), notified)
    }

    @Test
    fun changesAreCoalescedPerFolder() = notifierTest {
        recent.value = listOf(testSong(1), testSong(2))
        runCurrent()
        recent.value = listOf(testSong(1), testSong(2), testSong(3))
        runCurrent()
        liked.value = listOf(testSong(4))
        runCurrent()
        // Each change has been seen, and nothing goes out before the delay has passed.
        advanceTimeBy(DELAY_MS - 1)
        assertEquals(emptyList<Pair<String, Int>>(), notified)
        advanceTimeBy(1)
        runCurrent()
        // Three songs and the "Shuffle" row; a single song gets no "Shuffle" row.
        assertEquals(listOf(BrowseId.Recent.id to 4, BrowseId.Liked.id to 1), notified)
    }

    @Test
    fun playlistChangesNotifyTheFolderAndEachPlaylistIncludingRemovedOnes() = notifierTest {
        playlists.value = listOf(summary(8, 2))
        settle()
        // The Playlists folder holds the recently played tile and one playlist; the playlist holds
        // its "Shuffle" row and two songs.
        assertEquals(
            listOf(BrowseId.Playlists.id to 2, BrowseId.Playlist(7).id to 0, BrowseId.Playlist(8).id to 3),
            notified,
        )
    }

    @Test
    fun historyChangesNotifyOnlyTheRecentlyPlayedFolder() = notifierTest {
        recent.value = listOf(testSong(1), testSong(2))
        settle()
        recent.value = emptyList()
        settle()
        assertEquals(listOf(BrowseId.Recent.id to 3, BrowseId.Recent.id to 0), notified)
    }

    @Test
    fun finishedOrRemovedDownloadsNotifyTheDownloadsFolder() = notifierTest {
        downloaded.value = listOf(testSong(5), testSong(6))
        settle()
        downloaded.value = emptyList()
        settle()
        assertEquals(listOf(BrowseId.Downloads.id to 3, BrowseId.Downloads.id to 0), notified)
    }

    @Test
    fun aNewOrderReloadsOnlyThatFolder() = notifierTest {
        sortOf(SongListId.Liked).value = SongSort(SongSortKey.TITLE)
        settle()
        sortOf(SongListId.Playlist(7)).value = SongSort(SongSortKey.TITLE)
        settle()
        playlistOrder.value = PlaylistSort(PlaylistSortKey.NAME)
        settle()
        sortOf(SongListId.Downloads).value = SongSort(SongSortKey.SIZE)
        settle()
        sortOf(SongListId.Recent).value = SongSort(SongSortKey.PLAY_COUNT)
        settle()
        assertEquals(
            listOf(
                BrowseId.Liked.id to 0,
                BrowseId.Playlist(7).id to 1,
                BrowseId.Playlists.id to 2,
                BrowseId.Downloads.id to 1,
                BrowseId.Recent.id to 1,
            ),
            notified,
        )
    }

    @Test
    fun theOrderOfAPlaylistCreatedLaterIsWatchedToo() = notifierTest {
        playlists.value = listOf(summary(7, 1), summary(8, 3))
        settle()
        assertEquals(3, notified.size)
        notified.clear()
        sortOf(SongListId.Playlist(8)).value = SongSort(SongSortKey.ADDED, descending = false)
        settle()
        assertEquals(listOf(BrowseId.Playlist(8).id to 4), notified)
    }

    private companion object {
        const val DELAY_MS = 100L
    }
}
