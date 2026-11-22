package app.plak.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StatsRankingTest {
    private fun row(
        id: String,
        plays: Int,
        last: Long,
        artists: String = "Artist $id",
        album: String? = "Album $id",
        duration: String? = "3:00",
        artistId: String? = null,
        albumId: String? = null,
    ) = SongPlays(id, "Title $id", artists, album, duration, "https://img/$id", artistId, albumId, plays, last)

    @Test
    fun `empty input gives empty stats`() {
        assertEquals(PeriodStats.EMPTY, rankStats(emptyList()))
    }

    @Test
    fun `plays and listening time sum plays times duration and skip unreadable durations`() {
        val stats = rankStats(
            listOf(
                row("a", plays = 2, last = 1, duration = "3:00"),
                row("b", plays = 1, last = 2, duration = "1:02:03"),
                row("c", plays = 5, last = 3, duration = null),
                row("d", plays = 1, last = 4, duration = "LIVE"),
            ),
        )
        assertEquals(9, stats.plays)
        assertEquals(2 * 180L + 3723L, stats.listeningSeconds)
    }

    @Test
    fun `songs rank by plays then by most recent play and are capped`() {
        val rows = listOf(
            row("old", plays = 3, last = 10),
            row("new", plays = 3, last = 20),
            row("top", plays = 9, last = 1),
            row("low", plays = 1, last = 99),
        )
        assertEquals(listOf("top", "new", "old", "low"), rankStats(rows).topSongs.map { it.song.videoId })
        assertEquals(listOf("top", "new"), rankStats(rows, top = 2).topSongs.map { it.song.videoId })
        assertEquals(9, rankStats(rows).topSongs.first().plays)
    }

    @Test
    fun `artists group by id and show the shortest name`() {
        val stats = rankStats(
            listOf(
                row("a", 2, 1, artists = "Kanye West & JAY-Z", artistId = "UC1"),
                row("b", 1, 2, artists = "Kanye West", artistId = "UC1"),
                row("c", 2, 3, artists = "Other", artistId = "UC2"),
            ),
        )
        assertEquals(listOf("Kanye West", "Other"), stats.topArtists.map { it.name })
        assertEquals(listOf(3, 2), stats.topArtists.map { it.plays })
        assertEquals(listOf("UC1", "UC2"), stats.topArtists.map { it.browseId })
    }

    @Test
    fun `artists without an id group by text and are not openable`() {
        val stats = rankStats(
            listOf(
                row("a", 1, 1, artists = "Same"),
                row("b", 1, 5, artists = "Same"),
                row("c", 1, 2, artists = "  "),
            ),
        )
        assertEquals(1, stats.topArtists.size)
        assertEquals("Same", stats.topArtists.single().name)
        assertEquals(2, stats.topArtists.single().plays)
        assertNull(stats.topArtists.single().browseId)
        assertEquals(5L, stats.topArtists.single().lastPlayedAt)
    }

    @Test
    fun `albums group by id, else by title and artists, and skip songs without an album`() {
        val stats = rankStats(
            listOf(
                row("a", 2, 1, album = "Alb", albumId = "MPREb_1", artists = "X"),
                row("b", 1, 2, album = "Alb", albumId = "MPREb_1", artists = "X"),
                row("c", 1, 3, album = "Self-titled", artists = "P"),
                row("d", 1, 4, album = "Self-titled", artists = "Q"),
                row("e", 1, 5, album = "Self-titled", artists = "P"),
                row("f", 9, 6, album = null),
                row("g", 9, 7, album = " "),
            ),
        )
        assertEquals(listOf("Alb", "Self-titled", "Self-titled"), stats.topAlbums.map { it.name })
        assertEquals(listOf(3, 2, 1), stats.topAlbums.map { it.plays })
        assertEquals(listOf("X", "P", "Q"), stats.topAlbums.map { it.detail })
        assertEquals(listOf("MPREb_1", null, null), stats.topAlbums.map { it.browseId })
    }
}
