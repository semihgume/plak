package app.plak.catalog

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SavedCopyStoreTest {
    private val prefs: SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("saved_copies_test", Context.MODE_PRIVATE)

    @Test
    fun `a source never saved is unknown`() {
        assertNull(SavedCopyStore(prefs).playlistFor("album:MPREb_1"))
    }

    @Test
    fun `each source keeps the playlist it was last saved as, across restarts`() {
        val store = SavedCopyStore(prefs)
        store.record("album:MPREb_1", 3)
        store.record("playlist:PL1", 4)
        store.record("album:MPREb_1", 9)

        val reopened = SavedCopyStore(prefs)
        assertEquals(9L, reopened.playlistFor("album:MPREb_1"))
        assertEquals(4L, reopened.playlistFor("playlist:PL1"))
        assertNull(reopened.playlistFor("playlist:MPREb_1"))
    }

    @Test
    fun `a forgotten source is unknown and leaves no entry`() {
        val store = SavedCopyStore(prefs)
        store.record("album:MPREb_1", 3)
        store.forget("album:MPREb_1")
        store.forget("playlist:never-saved")

        assertNull(store.playlistFor("album:MPREb_1"))
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun `unreadable values count as unknown`() {
        prefs.edit {
            putString("album:a", "12")
            putInt("album:b", 12)
            putLong("album:c", 0)
            putLong("album:d", -5)
        }
        val store = SavedCopyStore(prefs)
        listOf("album:a", "album:b", "album:c", "album:d").forEach { assertNull(it, store.playlistFor(it)) }

        // Saving again replaces an unreadable value.
        store.record("album:a", 12)
        assertEquals(12L, SavedCopyStore(prefs).playlistFor("album:a"))
    }
}
