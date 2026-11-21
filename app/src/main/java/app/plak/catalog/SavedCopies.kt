package app.plak.catalog

import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Which of the user's playlists an album or service playlist was last saved as ("Save to
 * library"), so that saving it again can ask first. Sources are named by the keys of
 * `SaveCopyViewModel` (`album:…`, `playlist:…`). Kept on this phone only; not in the library
 * backup. Copies saved before this existed are unknown.
 */
interface SavedCopies {
    /** The playlist [source] was last saved as, or null if none is known. */
    fun playlistFor(source: String): Long?

    /** [source] was just saved as [playlistId]; replaces what was known. */
    fun record(source: String, playlistId: Long)

    fun forget(source: String)
}

/** [SavedCopies] in a SharedPreferences file: one long per source key. Anything unreadable counts as unknown. */
class SavedCopyStore(private val prefs: SharedPreferences) : SavedCopies {
    override fun playlistFor(source: String): Long? = (prefs.all[source] as? Long)?.takeIf { it > 0 }

    override fun record(source: String, playlistId: Long) {
        prefs.edit { putLong(source, playlistId) }
    }

    override fun forget(source: String) {
        prefs.edit { remove(source) }
    }

    companion object {
        const val FILE = "saved_copies"
    }
}
