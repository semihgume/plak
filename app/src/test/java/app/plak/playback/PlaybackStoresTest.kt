package app.plak.playback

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
class PlaybackStoresTest {
    private val prefs: SharedPreferences =
        RuntimeEnvironment.getApplication().getSharedPreferences("playback_stores_test", Context.MODE_PRIVATE)

    @Test
    fun `speed starts normal, is kept, and normal is kept as no entry`() {
        val store = PlaybackSpeedStore(prefs)
        assertEquals(PlaybackSpeed.NORMAL, store.speed)
        store.save(1.25f)
        assertEquals(1.25f, PlaybackSpeedStore(prefs).speed)
        store.save(1f)
        assertEquals(PlaybackSpeed.NORMAL, store.speed)
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun `a damaged speed counts as normal`() {
        prefs.edit { putString("speed", "fast") }
        assertEquals(PlaybackSpeed.NORMAL, PlaybackSpeedStore(prefs).speed)
        prefs.edit { putFloat("speed", 7f) }
        assertEquals(PlaybackSpeed.NORMAL, PlaybackSpeedStore(prefs).speed)
    }

    @Test
    fun `the sleep timer text is written and removed`() {
        val storage = PrefsSleepTimerStorage(prefs)
        assertNull(storage.read())
        storage.write("m|60000|1|2|3")
        assertEquals("m|60000|1|2|3", PrefsSleepTimerStorage(prefs).read())
        storage.write(null)
        assertNull(storage.read())
    }
}
