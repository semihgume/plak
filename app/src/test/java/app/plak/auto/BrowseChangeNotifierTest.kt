package app.plak.auto

import app.plak.innertube.Song
import app.plak.library.PlaylistSummary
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

class BrowseChangeNotifierTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default.limitedParallelism(1))
    private val recent = MutableStateFlow(listOf(testSong(1)))
    private val liked = MutableStateFlow(emptyList<Song>())
    private val playlists = MutableStateFlow(listOf(summary(7, 1)))
    private val downloaded = MutableStateFlow(listOf(testSong(5)))
    private val notified = Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
    private val notifier = BrowseChangeNotifier(scope, recent, liked, playlists, downloaded, delayMs = 100) { id, count ->
        notified += id to count
    }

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
        assertEquals(
            setOf(BrowseId.Playlists.id to 1, BrowseId.Playlist(7).id to 0, BrowseId.Playlist(8).id to 2),
            notified.toSet(),
        )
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
}
