package app.plak.playback

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.edit

/** Keeps the [SleepTimer] in its own preferences file (see [SavedSleepTimer] for the form). */
class PrefsSleepTimerStorage(private val prefs: SharedPreferences) : SleepTimerStorage {
    constructor(context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    override fun read(): String? = prefs.all[KEY_TIMER] as? String

    override fun write(text: String?) {
        if (text == read()) return
        prefs.edit { if (text == null) remove(KEY_TIMER) else putString(KEY_TIMER, text) }
    }

    companion object {
        const val FILE = "sleep_timer"
        private const val KEY_TIMER = "timer"
    }
}

/**
 * The phone's clocks as the [SleepTimer] reads them. The boot count does not change while the
 * process lives, so it is read once.
 */
fun systemTimerClock(context: Context): () -> TimerMoment {
    val bootCount = try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }
    } catch (_: RuntimeException) {
        null
    }
    return { TimerMoment(System.currentTimeMillis(), SystemClock.elapsedRealtime(), bootCount) }
}
