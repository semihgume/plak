package app.plak.sorting

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ListSortStoreTest {
    private val prefs: SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("list_sort_test", Context.MODE_PRIVATE)

    @Test
    fun `a list nothing was chosen for has its default`() = runBlocking {
        val store = ListSortStore(prefs)
        assertEquals(SongSort(SongSortKey.ADDED, true), store.currentSongSort(SongListId.Liked))
        assertEquals(SongSort(SongSortKey.CUSTOM), store.songSort(SongListId.Playlist(3)).first())
        assertEquals(PlaylistSort.DEFAULT, store.playlistSort.value)
    }

    @Test
    fun `each list keeps its own choice across restarts`() = runBlocking {
        val store = ListSortStore(prefs)
        store.setSongSort(SongListId.Liked, SongSort(SongSortKey.TITLE))
        store.setSongSort(SongListId.Playlist(3), SongSort(SongSortKey.ARTIST, descending = true))
        store.setPlaylistSort(PlaylistSort(PlaylistSortKey.NAME))

        val reopened = ListSortStore(prefs)
        assertEquals(SongSort(SongSortKey.TITLE, false), reopened.songSort(SongListId.Liked).first())
        assertEquals(SongSort(SongSortKey.ARTIST, true), reopened.currentSongSort(SongListId.Playlist(3)))
        assertEquals(SongSort(SongSortKey.CUSTOM), reopened.currentSongSort(SongListId.Playlist(4)))
        assertEquals(SongSort(SongSortKey.ADDED, true), reopened.currentSongSort(SongListId.Downloads))
        assertEquals(PlaylistSort(PlaylistSortKey.NAME, false), reopened.playlistSort.value)
    }

    @Test
    fun `going back to the default removes the entry`() {
        val store = ListSortStore(prefs)
        store.setSongSort(SongListId.Playlist(3), SongSort(SongSortKey.TITLE))
        assertTrue(prefs.all.isNotEmpty())
        store.setSongSort(SongListId.Playlist(3), SongSort(SongSortKey.CUSTOM, descending = true))
        store.setPlaylistSort(PlaylistSort(PlaylistSortKey.NAME))
        store.setPlaylistSort(PlaylistSort.DEFAULT)
        assertTrue(prefs.all.isEmpty())
        assertEquals(SongSort(SongSortKey.CUSTOM), store.currentSongSort(SongListId.Playlist(3)))
    }

    @Test
    fun `a deleted playlist is forgotten`() {
        val store = ListSortStore(prefs)
        store.setSongSort(SongListId.Playlist(3), SongSort(SongSortKey.TITLE))
        store.setSongSort(SongListId.Playlist(4), SongSort(SongSortKey.TITLE))
        store.forgetPlaylist(3)
        assertEquals(SongSort(SongSortKey.CUSTOM), store.currentSongSort(SongListId.Playlist(3)))
        assertEquals(SongSort(SongSortKey.TITLE), ListSortStore(prefs).currentSongSort(SongListId.Playlist(4)))
        assertFalse(prefs.all.keys.any { it.endsWith(":3") })
    }

    @Test
    fun `a key the list does not offer is refused and unreadable values count as nothing chosen`() {
        val store = ListSortStore(prefs)
        assertThrows(IllegalArgumentException::class.java) {
            store.setSongSort(SongListId.Liked, SongSort(SongSortKey.SIZE))
        }
        prefs.edit {
            putString("songs/liked", "SIZE:d")
            putString("songs/downloads", "nonsense")
            putString("songs/recent", "TITLE:x")
            putInt("songs/playlist:1", 5)
            putString("playlists", "WHATEVER:a")
        }
        val reopened = ListSortStore(prefs)
        assertEquals(SongListId.Liked.default, reopened.currentSongSort(SongListId.Liked))
        assertEquals(SongListId.Downloads.default, reopened.currentSongSort(SongListId.Downloads))
        assertEquals(SongListId.Recent.default, reopened.currentSongSort(SongListId.Recent))
        assertEquals(SongListId.Playlist(1).default, reopened.currentSongSort(SongListId.Playlist(1)))
        assertEquals(PlaylistSort.DEFAULT, reopened.playlistSort.value)
    }
}
