package app.plak.ui

import app.plak.library.ImportResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.time.LocalDate

class LibraryUiHelpersTest {
    private fun result(
        songsAdded: Int = 0,
        songsUpdated: Int = 0,
        favoritesAdded: Int = 0,
        favoritesUpdated: Int = 0,
        playlistsAdded: Int = 0,
        playlistsSkipped: Int = 0,
        historyAdded: Int = 0,
        albumsAdded: Int = 0,
        artistsAdded: Int = 0,
    ) = ImportResult(
        songsAdded, songsUpdated, favoritesAdded, favoritesUpdated, playlistsAdded, playlistsSkipped, historyAdded,
        albumsAdded, artistsAdded,
    )

    @Test
    fun `backup file name carries the ISO date`() {
        assertEquals("plak-library-2026-11-21.json", backupFileName(LocalDate.of(2026, 11, 21)))
        assertEquals("plak-library-2027-01-05.json", backupFileName(LocalDate.of(2027, 1, 5)))
    }

    @Test
    fun `summary lists only non-zero counts in display order`() {
        val items = importSummaryItems(result(songsAdded = 12, favoritesAdded = 3, historyAdded = 40, playlistsAdded = 2))
        assertEquals(
            listOf(
                ImportSummaryItem.LIKED_ADDED to 3,
                ImportSummaryItem.PLAYLISTS_ADDED to 2,
                ImportSummaryItem.PLAYS_ADDED to 40,
                ImportSummaryItem.SONGS_ADDED to 12,
            ),
            items,
        )
    }

    @Test
    fun `added albums and artists are listed after the playlists`() {
        val r = result(playlistsAdded = 1, albumsAdded = 2, artistsAdded = 3, historyAdded = 4)
        assertTrue(r.changed)
        assertTrue(result(artistsAdded = 1).changed)
        assertEquals(
            listOf(
                ImportSummaryItem.PLAYLISTS_ADDED to 1,
                ImportSummaryItem.ALBUMS_ADDED to 2,
                ImportSummaryItem.ARTISTS_ADDED to 3,
                ImportSummaryItem.PLAYS_ADDED to 4,
            ),
            importSummaryItems(r),
        )
    }

    @Test
    fun `a repeated import says nothing changed except skipped playlists`() {
        assertTrue(importSummaryItems(result()).isEmpty())
        // Moving a like time earlier is invisible to the user, so it is not listed.
        assertTrue(importSummaryItems(result(favoritesUpdated = 4)).isEmpty())
        assertEquals(
            listOf(ImportSummaryItem.PLAYLISTS_SKIPPED to 2),
            importSummaryItems(result(playlistsSkipped = 2)),
        )
    }

    @Test
    fun `cover layout needs four thumbnails for a grid`() {
        assertEquals(CoverLayout.PLACEHOLDER, coverLayout(0))
        assertEquals(CoverLayout.SINGLE, coverLayout(1))
        assertEquals(CoverLayout.SINGLE, coverLayout(3))
        assertEquals(CoverLayout.GRID, coverLayout(4))
    }

    @Test
    fun `capped read returns everything up to the limit`() {
        val bytes = ByteArray(200_000) { it.toByte() }
        assertArrayEquals(bytes, ByteArrayInputStream(bytes).readCapped(200_000))
        assertEquals(0, ByteArrayInputStream(ByteArray(0)).readCapped(10).size)
    }

    @Test
    fun `capped read fails past the limit`() {
        assertThrows(IOException::class.java) { ByteArrayInputStream(ByteArray(200_001)).readCapped(200_000) }
    }
}
