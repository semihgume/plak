package app.plak.auto

import app.plak.innertube.Song
import app.plak.library.PlaylistSummary
import app.plak.sorting.PlaylistSort
import app.plak.sorting.PlaylistSortKey
import app.plak.sorting.SongListId
import app.plak.sorting.SongSort
import app.plak.sorting.SongSortKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class BrowseChangeNotifierTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val recent = MutableStateFlow(listOf(testSong(1)))
    private val liked = MutableStateFlow(emptyList<Song>())
    private val playlists = MutableStateFlow(listOf(summary(7, 1)))
    private val downloaded = MutableStateFlow(listOf(testSong(5)))
    private val songSorts = ConcurrentHashMap<SongListId, MutableStateFlow<SongSort>>()
    private val playlistOrder = MutableStateFlow(PlaylistSort.DEFAULT)
    private val notified = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
    private val notifier = BrowseChangeNotifier(
        scope, recent, liked, playlists, downloaded,
        songSort = ::sortOf,
        playlistSort = playlistOrder,
        delayMs = 100,
    ) { id, count ->
        notified += id to count
    }

    private fun sortOf(list: SongListId): MutableStateFlow<SongSort> = songSorts.computeIfAbsent(list) { MutableStateFlow(it.default) }

    private fun summary(id: Long, count: Int) = PlaylistSummary(id, "P$id", count, emptyList(), 0L, 0L)

    @After
    fun tearDown() = scope.cancel()

    private fun awaitNotified(count: Int) = runBlocking {
        withTimeout(3_000) { while (notified.size < count) delay(10) }
        delay(250)
    }

    @Test
    fun initialValuesAreNotNotified() = runBlocking {
        notifier.start()
        delay(300)
        assertEquals(emptyList<Pair<String, Int>>(), notified.toList())
    }

    @Test
    fun changesAreCoalescedPerFolder() {
        notifier.start()
        runBlocking { delay(50) }
        recent.value = listOf(testSong(1), testSong(2))
        recent.value = listOf(testSong(1), testSong(2), testSong(3))
        liked.value = listOf(testSong(4))
        awaitNotified(2)
        assertEquals(listOf(BrowseId.Recent.id to 3, BrowseId.Liked.id to 1), notified.toList())
    }

    @Test
    fun playlistChangesNotifyTheFolderAndEachPlaylistIncludingRemovedOnes() {
        notifier.start()
        runBlocking { delay(50) }
        playlists.value = listOf(summary(8, 2))
        awaitNotified(3)
        // The Playlists folder holds the recently played tile and one playlist.
        assertEquals(
            setOf(BrowseId.Playlists.id to 2, BrowseId.Playlist(7).id to 0, BrowseId.Playlist(8).id to 2),
            notified.toSet(),
        )
    }

    @Test
    fun historyBecomingEmptyOrNotReloadsThePlaylistsFolderToo() {
        notifier.start()
        runBlocking { delay(50) }
        // More history: only the recently played folder.
        recent.value = listOf(testSong(1), testSong(2))
        awaitNotified(1)
        assertEquals(listOf(BrowseId.Recent.id to 2), notified.toList())
        notified.clear()
        // The history was cleared: the tile in the Playlists folder can no longer be played.
        recent.value = emptyList()
        awaitNotified(2)
        assertEquals(setOf(BrowseId.Recent.id to 0, BrowseId.Playlists.id to 2), notified.toSet())
        notified.clear()
        recent.value = listOf(testSong(3))
        awaitNotified(2)
        assertEquals(setOf(BrowseId.Recent.id to 1, BrowseId.Playlists.id to 2), notified.toSet())
    }

    @Test
    fun finishedOrRemovedDownloadsNotifyTheDownloadsFolder() {
        notifier.start()
        runBlocking { delay(50) }
        downloaded.value = listOf(testSong(5), testSong(6))
        awaitNotified(1)
        downloaded.value = emptyList()
        awaitNotified(2)
        assertEquals(listOf(BrowseId.Downloads.id to 2, BrowseId.Downloads.id to 0), notified.toList())
    }

    @Test
    fun aNewOrderReloadsOnlyThatFolder() {
        notifier.start()
        runBlocking { delay(50) }
        sortOf(SongListId.Liked).value = SongSort(SongSortKey.TITLE)
        awaitNotified(1)
        sortOf(SongListId.Playlist(7)).value = SongSort(SongSortKey.TITLE)
        awaitNotified(2)
        playlistOrder.value = PlaylistSort(PlaylistSortKey.NAME)
        awaitNotified(3)
        sortOf(SongListId.Downloads).value = SongSort(SongSortKey.SIZE)
        awaitNotified(4)
        sortOf(SongListId.Recent).value = SongSort(SongSortKey.PLAY_COUNT)
        awaitNotified(5)
        assertEquals(
            listOf(
                BrowseId.Liked.id to 0,
                BrowseId.Playlist(7).id to 1,
                BrowseId.Playlists.id to 2,
                BrowseId.Downloads.id to 1,
                BrowseId.Recent.id to 1,
            ),
            notified.toList(),
        )
    }

    @Test
    fun theOrderOfAPlaylistCreatedLaterIsWatchedToo() {
        notifier.start()
        runBlocking { delay(50) }
        playlists.value = listOf(summary(7, 1), summary(8, 3))
        awaitNotified(3)
        notified.clear()
        sortOf(SongListId.Playlist(8)).value = SongSort(SongSortKey.ADDED, descending = false)
        awaitNotified(1)
        assertEquals(listOf(BrowseId.Playlist(8).id to 3), notified.toList())
    }
}
