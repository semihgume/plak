package app.plak.ui

import app.plak.downloads.DownloadState
import app.plak.downloads.DownloadStatus
import app.plak.downloads.DownloadedSong
import app.plak.innertube.Song
import app.plak.library.PlayStats
import app.plak.library.PlaylistEntry
import app.plak.sorting.ListSortPrefs
import app.plak.sorting.PlaylistSort
import app.plak.sorting.PlaylistSortKey
import app.plak.sorting.SongListId
import app.plak.sorting.SongSort
import app.plak.sorting.SongSortKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SortedSongListTest {
    private class FakePrefs : ListSortPrefs {
        val sorts = MutableStateFlow<Map<SongListId, SongSort>>(emptyMap())
        override val playlistSort = MutableStateFlow(PlaylistSort.DEFAULT)

        override fun songSort(list: SongListId): Flow<SongSort> = sorts.map { it[list] ?: list.default }
        override fun currentSongSort(list: SongListId): SongSort = sorts.value[list] ?: list.default
        override fun setSongSort(list: SongListId, sort: SongSort) {
            require(sort.key in list.keys)
            sorts.value = sorts.value + (list to sort)
        }
        override fun setPlaylistSort(sort: PlaylistSort) {
            playlistSort.value = sort
        }
        override fun forgetPlaylist(id: Long) {
            sorts.value = sorts.value - SongListId.Playlist(id)
        }
    }

    private val prefs = FakePrefs()
    private var statsCollections = 0
    private var stats = emptyMap<String, PlayStats>()
    private val playStats: Flow<Map<String, PlayStats>> = flow {
        statsCollections++
        emit(stats)
    }

    private fun song(id: String, title: String, artists: String = "Artist", album: String? = null, duration: String? = "3:00") =
        Song(id, title, artists, album, duration, null)

    private fun <T> SortedSongList<T>.current(): SongListView<T> = runBlocking { view.first { it != null }!! }

    private fun <T> SortedSongList<T>.shownNow(): List<T> = current().shown

    private fun songs(list: SongListId, source: Flow<List<Song>?>) = SortedSongList(
        testScope(), list, source, prefs, playStats, song = { it }, sorting = Dispatchers.Unconfined,
        collator = naturalOrder(),
    )

    // Liked songs arrive newest first.
    private val liked = listOf(song("c", "Cherry"), song("a", "Apple"), song("b", "Banana"))

    @Test
    fun `a list nothing was chosen for shows its default order`() {
        val list = songs(SongListId.Liked, MutableStateFlow(liked))
        assertEquals(liked, list.shownNow())
        assertEquals(SongSort(SongSortKey.ADDED, true), list.sort.value)
    }

    @Test
    fun `picking a key sorts, picking it again flips, and the choice is remembered`() {
        val list = songs(SongListId.Liked, MutableStateFlow(liked))
        list.select(SongSortKey.TITLE)
        assertEquals(listOf("Apple", "Banana", "Cherry"), list.shownNow().map { it.title })
        list.select(SongSortKey.TITLE)
        assertEquals(listOf("Cherry", "Banana", "Apple"), list.shownNow().map { it.title })
        assertEquals(SongSort(SongSortKey.TITLE, true), prefs.currentSongSort(SongListId.Liked))
        assertEquals(SongSort(SongSortKey.TITLE, true), list.sort.value)
    }

    @Test
    fun `a key the list does not offer is ignored`() {
        val list = songs(SongListId.Liked, MutableStateFlow(liked))
        list.select(SongSortKey.SIZE)
        list.select(SongSortKey.CUSTOM)
        assertEquals(SongListId.Liked.default, prefs.currentSongSort(SongListId.Liked))
    }

    @Test
    fun `searching filters first, then the filtered songs are sorted, and the whole list stays known`() {
        val source = listOf(
            song("1", "Şımarık", "Tarkan"),
            song("2", "Kuzu Kuzu", "Tarkan"),
            song("3", "Gülpembe", "Barış Manço"),
        )
        val list = songs(SongListId.Liked, MutableStateFlow(source))
        // Oldest first: newest-first numbering must survive the filter.
        list.select(SongSortKey.ADDED)
        list.setQuery("tarkan")
        val view = list.current()
        assertEquals(listOf("2", "1"), view.shown.map { it.videoId })
        assertEquals(source, view.all)
        assertFalse(view.noMatches)

        list.setQuery("simarik")
        assertEquals(listOf("1"), list.shownNow().map { it.videoId })

        list.setQuery("nothing like this")
        assertTrue(list.current().noMatches)
        assertEquals(3, list.current().all.size)

        list.setQuery(null)
        assertEquals(listOf("3", "2", "1"), list.shownNow().map { it.videoId })
    }

    @Test
    fun `the list follows its source`() {
        val source = MutableStateFlow<List<Song>?>(null)
        val list = songs(SongListId.Liked, source)
        assertNull(list.view.value)
        source.value = liked
        list.select(SongSortKey.TITLE)
        assertEquals(listOf("a", "b", "c"), list.shownNow().map { it.videoId })
        source.value = liked + song("d", "Apricot")
        assertEquals(listOf("a", "d", "b", "c"), list.shownNow().map { it.videoId })
    }

    @Test
    fun `play statistics are read only for the orders that need them`() {
        stats = mapOf("b" to PlayStats(plays = 5, lastPlayedAt = 10), "a" to PlayStats(plays = 2, lastPlayedAt = 20))
        val list = songs(SongListId.Liked, MutableStateFlow(liked))
        list.select(SongSortKey.TITLE)
        list.shownNow()
        assertEquals(0, statsCollections)

        list.select(SongSortKey.PLAY_COUNT)
        assertEquals(listOf("b", "a", "c"), list.shownNow().map { it.videoId })
        assertEquals(1, statsCollections)

        list.select(SongSortKey.LAST_PLAYED)
        // Never played goes last.
        assertEquals(listOf("a", "b", "c"), list.shownNow().map { it.videoId })
    }

    private fun entry(id: Long, title: String, addedAt: Long) = PlaylistEntry(id, (id - 1).toInt(), song("v$id", title), addedAt)

    private fun playlist(entries: List<PlaylistEntry>) = SortedSongList(
        testScope(), SongListId.Playlist(7), MutableStateFlow(entries), prefs, playStats,
        song = { it.song }, addedAt = { it.addedAt }, sorting = Dispatchers.Unconfined, collator = naturalOrder(),
    )

    @Test
    fun `a playlist starts in its own order and sorts by when entries were added`() {
        val entries = listOf(entry(1, "B", addedAt = 300), entry(2, "A", addedAt = 100), entry(3, "C", addedAt = 200))
        val list = playlist(entries)
        assertEquals(entries, list.shownNow())
        assertTrue(list.current().canReorder)

        list.select(SongSortKey.ADDED)
        assertEquals(listOf(1L, 3L, 2L), list.shownNow().map { it.entryId })
        assertFalse(list.current().canReorder)

        list.select(SongSortKey.CUSTOM)
        assertEquals(entries, list.shownNow())
        assertTrue(list.current().canReorder)
    }

    @Test
    fun `rows can be dragged only in the custom order without search text`() {
        val custom = SongSort(SongSortKey.CUSTOM)
        assertTrue(canReorder(custom, null))
        assertTrue(canReorder(custom, ""))
        assertTrue(canReorder(custom, "  "))
        assertFalse(canReorder(custom, "a"))
        assertFalse(canReorder(SongSort(SongSortKey.TITLE), null))
    }

    @Test
    fun `play starts from the tapped row of the shown list`() {
        val shown = listOf(song("x", "X"), song("y", "Y"), song("z", "Z"))
        assertEquals(PlayRequest(shown, 1), playShown(shown, 1) { it })
        val entries = listOf(entry(5, "E", 0), entry(2, "B", 0))
        assertEquals(PlayRequest(entries.map { it.song }, 0), playShown(entries, 0) { it.song })
    }

    private fun download(id: String, status: DownloadStatus) =
        DownloadedSong(song(id, id), DownloadState(status), bytes = 1)

    @Test
    fun `a downloaded row plays the shown downloaded songs from it, another row plays alone`() {
        val shown = listOf(
            download("a", DownloadStatus.DOWNLOADED),
            download("b", DownloadStatus.DOWNLOADING),
            download("c", DownloadStatus.DOWNLOADED),
            download("d", DownloadStatus.FAILED),
        )
        val playable = listOf(shown[0].song, shown[2].song)
        assertEquals(PlayRequest(playable, 0), playShownDownload(shown, 0))
        assertEquals(PlayRequest(playable, 1), playShownDownload(shown, 2))
        assertEquals(PlayRequest(listOf(shown[1].song), 0), playShownDownload(shown, 1))
        assertEquals(PlayRequest(listOf(shown[3].song), 0), playShownDownload(shown, 3))
    }

    @Test
    fun `downloads sort by size and keep songs that are not finished`() {
        val items = listOf(
            DownloadedSong(song("a", "A"), DownloadState(DownloadStatus.DOWNLOADED), bytes = 10),
            DownloadedSong(song("b", "B"), DownloadState(DownloadStatus.QUEUED), bytes = 0),
            DownloadedSong(song("c", "C"), DownloadState(DownloadStatus.DOWNLOADED), bytes = 30),
        )
        val list = SortedSongList(
            testScope(), SongListId.Downloads, MutableStateFlow(items), prefs, playStats,
            song = { it.song }, bytes = { it.bytes }, sorting = Dispatchers.Unconfined, collator = naturalOrder(),
        )
        list.select(SongSortKey.SIZE)
        assertEquals(listOf("c", "a", "b"), list.shownNow().map { it.song.videoId })
    }

    @Test
    fun `every key and direction a list offers has a label`() {
        val lists = listOf(SongListId.Liked, SongListId.Downloads, SongListId.Recent, SongListId.Playlist(1))
        for (key in lists.flatMap { it.keys }.distinct()) {
            key.labelRes()
            val ascending = SongSort(key, descending = false).directionRes()
            val descending = SongSort(key, descending = true).directionRes()
            if (key == SongSortKey.CUSTOM) {
                assertNull(ascending)
            } else {
                assertNotNull(ascending)
                assertNotEquals(ascending, descending)
            }
        }
        for (key in PlaylistSortKey.entries) {
            key.labelRes()
            assertNotEquals(PlaylistSort(key, false).directionRes(), PlaylistSort(key, true).directionRes())
        }
    }
}
