package app.plak.sorting

import app.plak.innertube.Song
import app.plak.library.PlayStats
import app.plak.library.PlaylistSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Locale

class ListSortingTest {
    private val turkish = textOrder(Locale.forLanguageTag("tr"))

    private fun song(id: String, title: String, artists: String = "x", album: String? = null, duration: String? = null) =
        Song(id, title, artists, album, duration, null)

    private fun List<Song>.sorted(
        sort: SongSort,
        stats: Map<String, PlayStats> = emptyMap(),
        bytes: (Song) -> Long? = { null },
    ) = sortedSongs(sort, { it }, newestFirst(size), stats, bytes, turkish).map { it.videoId }

    @Test
    fun customOrderIsTheListItself() {
        val songs = listOf(song("b", "B"), song("a", "A"))
        assertSame(songs, songs.sortedSongs(SongSort(SongSortKey.CUSTOM), { it }, newestFirst(2)))
        assertSame(songs, songs.sortedSongs(SongSort(SongSortKey.CUSTOM, descending = true), { it }, newestFirst(2)))
    }

    @Test
    fun titlesFollowTheTurkishAlphabetIgnoringCase() {
        val songs = listOf(
            song("1", "zil"), song("2", "çay"), song("3", "Cam"), song("4", "iz"), song("5", "ışık"),
            song("6", "İnci"), song("7", "şal"), song("8", "sal"), song("9", "öz"), song("10", "oz"),
        )
        assertEquals(
            listOf("3", "2", "5", "6", "4", "10", "9", "8", "7", "1"),
            songs.sorted(SongSort(SongSortKey.TITLE)),
        )
        assertEquals(
            listOf("1", "7", "8", "9", "10", "4", "6", "5", "2", "3"),
            songs.sorted(SongSort(SongSortKey.TITLE, descending = true)),
        )
    }

    @Test
    fun tiesKeepTheListOrderInBothDirections() {
        val songs = listOf(song("1", "Same"), song("2", "same"), song("3", "Other"), song("4", "SAME"))
        assertEquals(listOf("3", "1", "2", "4"), songs.sorted(SongSort(SongSortKey.TITLE)))
        assertEquals(listOf("1", "2", "4", "3"), songs.sorted(SongSort(SongSortKey.TITLE, descending = true)))
    }

    @Test
    fun addedUsesTheGivenRank() {
        // The list comes newest first.
        val songs = listOf(song("new", "N"), song("mid", "M"), song("old", "O"))
        assertEquals(listOf("new", "mid", "old"), songs.sorted(SongSort(SongSortKey.ADDED)))
        assertEquals(listOf("old", "mid", "new"), songs.sorted(SongSort(SongSortKey.ADDED, descending = false)))
        // A playlist knows the date of every entry.
        val dates = mapOf("new" to 30L, "mid" to 10L, "old" to 20L)
        val byDate = songs.sortedSongs(SongSort(SongSortKey.ADDED), { it }, { _, s -> dates.getValue(s.videoId) })
        assertEquals(listOf("new", "old", "mid"), byDate.map { it.videoId })
    }

    @Test
    fun artistsThenTitles() {
        val songs = listOf(
            song("1", "Zebra", "Beta"), song("2", "Apple", "Beta"), song("3", "Mid", "alpha"), song("4", "None", " "),
        )
        assertEquals(listOf("3", "2", "1", "4"), songs.sorted(SongSort(SongSortKey.ARTIST)))
        assertEquals(listOf("1", "2", "3", "4"), songs.sorted(SongSort(SongSortKey.ARTIST, descending = true)))
    }

    @Test
    fun missingValuesGoLastInBothDirections() {
        val songs = listOf(
            song("none", "A", album = null), song("b", "B", album = "Beta"), song("blank", "C", album = ""),
            song("a", "D", album = "Alfa"),
        )
        assertEquals(listOf("a", "b", "none", "blank"), songs.sorted(SongSort(SongSortKey.ALBUM)))
        assertEquals(listOf("b", "a", "none", "blank"), songs.sorted(SongSort(SongSortKey.ALBUM, descending = true)))
    }

    @Test
    fun durationsCompareAsTime() {
        val songs = listOf(
            song("long", "A", duration = "1:02:03"), song("short", "B", duration = "2:59"),
            song("mid", "C", duration = "10:00"), song("bad", "D", duration = "live"), song("none", "E"),
        )
        assertEquals(listOf("short", "mid", "long", "bad", "none"), songs.sorted(SongSort(SongSortKey.DURATION)))
        assertEquals(
            listOf("long", "mid", "short", "bad", "none"),
            songs.sorted(SongSort(SongSortKey.DURATION, descending = true)),
        )
    }

    @Test
    fun playCountTreatsNeverPlayedAsZeroAndLastPlayedTreatsItAsMissing() {
        val songs = listOf(song("never", "A"), song("often", "B"), song("once", "C"))
        val stats = mapOf("often" to PlayStats(9, 100L), "once" to PlayStats(1, 500L))
        assertEquals(listOf("often", "once", "never"), songs.sorted(SongSort(SongSortKey.PLAY_COUNT), stats))
        assertEquals(
            listOf("never", "once", "often"),
            songs.sorted(SongSort(SongSortKey.PLAY_COUNT, descending = false), stats),
        )
        assertEquals(listOf("once", "often", "never"), songs.sorted(SongSort(SongSortKey.LAST_PLAYED), stats))
        assertEquals(
            listOf("often", "once", "never"),
            songs.sorted(SongSort(SongSortKey.LAST_PLAYED, descending = false), stats),
        )
    }

    @Test
    fun sizeUsesBytes() {
        val songs = listOf(song("s", "A"), song("l", "B"), song("unknown", "C"))
        val bytes = mapOf("s" to 10L, "l" to 99L)
        assertEquals(listOf("l", "s", "unknown"), songs.sorted(SongSort(SongSortKey.SIZE)) { bytes[it.videoId] })
    }

    @Test
    fun selectingAKeyAgainFlipsItsDirection() {
        val added = SongSort(SongSortKey.ADDED)
        assertEquals(true, added.descending)
        assertEquals(SongSort(SongSortKey.ADDED, descending = false), added.select(SongSortKey.ADDED))
        assertEquals(SongSort(SongSortKey.TITLE, descending = false), added.select(SongSortKey.TITLE))
        assertEquals(SongSort(SongSortKey.PLAY_COUNT, descending = true), added.select(SongSortKey.PLAY_COUNT))
        val custom = SongSort(SongSortKey.CUSTOM)
        assertEquals(custom, custom.select(SongSortKey.CUSTOM))
    }

    @Test
    fun everyListOffersItsDefaultKey() {
        for (list in listOf(SongListId.Liked, SongListId.Downloads, SongListId.Recent, SongListId.Playlist(7))) {
            assertEquals(true, list.default.key in list.keys)
            assertEquals(list.keys.size, list.keys.toSet().size)
        }
        assertEquals("playlist:7", SongListId.Playlist(7).storageKey)
    }

    @Test
    fun durationParsing() {
        assertEquals(263L, parseDurationSeconds("4:23"))
        assertEquals(3723L, parseDurationSeconds(" 1:02:03 "))
        assertEquals(5L, parseDurationSeconds("0:05"))
        for (bad in listOf(null, "", "4", "4:", ":23", "a:23", "1:2:3:4", "4:-1", "1234:00")) {
            assertNull(bad, parseDurationSeconds(bad))
        }
    }

    @Test
    fun searchFoldsCaseAccentsAndTurkishI() {
        assertEquals("simarik", foldForSearch("Şımarık"))
        assertEquals("istanbul isik", foldForSearch("İSTANBUL IŞIK"))
        assertEquals("ole cafe", foldForSearch("Olé Café"))
    }

    @Test
    fun filterMatchesEveryWordAcrossTitleArtistAndAlbum() {
        val songs = listOf(
            song("1", "Şımarık", "Tarkan", "Ölürüm Sana"), song("2", "Kuzu Kuzu", "Tarkan", "Karma"),
            song("3", "Karma", "Other"),
        )
        fun find(q: String) = songs.filterSongs(q) { it }.map { it.videoId }
        assertEquals(listOf("1"), find("simarik"))
        assertEquals(listOf("2", "3"), find("KARMA"))
        assertEquals(listOf("2"), find("  tarkan   karma "))
        assertEquals(listOf("1"), find("olurum"))
        assertEquals(emptyList<String>(), find("tarkan other"))
        assertSame(songs, songs.filterSongs("   ") { it })
    }

    @Test
    fun playlistsSortByEachKey() {
        fun playlist(id: Long, name: String, count: Int, created: Long, updated: Long) =
            PlaylistSummary(id, name, count, emptyList(), created, updated)
        val lists = listOf(
            playlist(1, "çalışma", 5, created = 10, updated = 90),
            playlist(2, "Araba", 50, created = 30, updated = 40),
            playlist(3, "Cumartesi", 5, created = 20, updated = 70),
        )
        fun order(sort: PlaylistSort) = lists.sortedPlaylists(sort, turkish).map { it.id }
        assertEquals(listOf(1L, 3L, 2L), order(PlaylistSort.DEFAULT))
        assertEquals(listOf(2L, 3L, 1L), order(PlaylistSort(PlaylistSortKey.CREATED)))
        assertEquals(listOf(2L, 3L, 1L), order(PlaylistSort(PlaylistSortKey.NAME)))
        assertEquals(listOf(1L, 3L, 2L), order(PlaylistSort(PlaylistSortKey.NAME, descending = true)))
        assertEquals(listOf(2L, 1L, 3L), order(PlaylistSort(PlaylistSortKey.SONG_COUNT)))
        assertEquals(PlaylistSort(PlaylistSortKey.NAME, descending = true), PlaylistSort(PlaylistSortKey.NAME).select(PlaylistSortKey.NAME))
    }
}
