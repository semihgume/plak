package app.plak.sorting

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import app.plak.library.FollowedArtist
import app.plak.library.SavedAlbumSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
class CollectionSortingTest {
    private val turkish = textOrder(Locale.forLanguageTag("tr"))

    private fun album(id: String, title: String, artists: String, savedAt: Long) =
        SavedAlbumSummary(id, title, artists, null, null, null, 1, savedAt)

    @Test
    fun `albums sort by date saved, title and artist`() {
        // In the order the library reads them: most recently saved first.
        val albums = listOf(
            album("c", "Çiçek", "Zerrin", 30),
            album("b", "Ağaç", "Barış", 20),
            album("a", "Ceviz", "Barış", 10),
        )
        fun order(sort: AlbumSort) = albums.sortedAlbums(sort, turkish).map { it.browseId }
        assertEquals(listOf("c", "b", "a"), order(AlbumSort.DEFAULT))
        assertEquals(listOf("a", "b", "c"), order(AlbumSort(AlbumSortKey.ADDED, descending = false)))
        // Turkish order: "Ceviz" before "Çiçek".
        assertEquals(listOf("b", "a", "c"), order(AlbumSort(AlbumSortKey.TITLE)))
        // Equal artists by title.
        assertEquals(listOf("b", "a", "c"), order(AlbumSort(AlbumSortKey.ARTIST)))
        assertEquals(listOf("c", "a", "b"), order(AlbumSort(AlbumSortKey.ARTIST, descending = true)))
        assertEquals(AlbumSort(AlbumSortKey.TITLE, descending = true), AlbumSort(AlbumSortKey.TITLE).select(AlbumSortKey.TITLE))
        assertEquals(AlbumSort(AlbumSortKey.ADDED, descending = true), AlbumSort(AlbumSortKey.TITLE).select(AlbumSortKey.ADDED))
    }

    @Test
    fun `artists sort by date followed and name`() {
        val artists = listOf(
            FollowedArtist("z", "İlhan", null, 30),
            FollowedArtist("y", "Işık", null, 20),
            FollowedArtist("x", "Ajda", null, 10),
        )
        fun order(sort: ArtistSort) = artists.sortedArtists(sort, turkish).map { it.browseId }
        assertEquals(listOf("z", "y", "x"), order(ArtistSort.DEFAULT))
        // Turkish order: "ı" comes before "i".
        assertEquals(listOf("x", "y", "z"), order(ArtistSort(ArtistSortKey.NAME)))
        assertEquals(listOf("z", "y", "x"), order(ArtistSort(ArtistSortKey.NAME, descending = true)))
        assertEquals(listOf("x", "y", "z"), order(ArtistSort(ArtistSortKey.FOLLOWED, descending = false)))
    }

    private val prefs: SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("collection_sort_test", Context.MODE_PRIVATE)

    @Test
    fun `the chosen orders are remembered and the defaults leave no entry`() {
        val store = CollectionSortStore(prefs)
        assertEquals(AlbumSort.DEFAULT, store.albumSort.value)
        assertEquals(ArtistSort.DEFAULT, store.artistSort.value)
        store.setAlbumSort(AlbumSort(AlbumSortKey.ARTIST))
        store.setArtistSort(ArtistSort(ArtistSortKey.NAME, descending = true))

        val reopened = CollectionSortStore(prefs)
        assertEquals(AlbumSort(AlbumSortKey.ARTIST, false), reopened.albumSort.value)
        assertEquals(ArtistSort(ArtistSortKey.NAME, true), reopened.artistSort.value)

        reopened.setAlbumSort(AlbumSort.DEFAULT)
        reopened.setArtistSort(ArtistSort.DEFAULT)
        assertFalse(prefs.contains("albums"))
        assertFalse(prefs.contains("artists"))
    }

    @Test
    fun `unreadable values count as the default and the song list store ignores these keys`() {
        prefs.edit {
            putString("albums", "NOPE:a")
            putString("artists", "NAME")
        }
        val store = CollectionSortStore(prefs)
        assertEquals(AlbumSort.DEFAULT, store.albumSort.value)
        assertEquals(ArtistSort.DEFAULT, store.artistSort.value)
        // Both stores share one file: the playlists' order is not disturbed by these keys.
        prefs.edit { putString("albums", "TITLE:d") }
        assertEquals(PlaylistSort.DEFAULT, ListSortStore(prefs).playlistSort.value)
        assertEquals(AlbumSort(AlbumSortKey.TITLE, true), CollectionSortStore(prefs).albumSort.value)
    }
}
