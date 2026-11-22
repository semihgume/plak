package app.plak.playback

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * The playback speed last chosen, in its own preferences file. The playback service starts each
 * player at [speed] and saves every change the player reports, whoever made it. Normal speed is
 * kept as no entry; anything unreadable counts as normal (see [PlaybackSpeed.restore]).
 */
class PlaybackSpeedStore(private val prefs: SharedPreferences) {
    constructor(context: Context) : this(context.getSharedPreferences(FILE, Context.MODE_PRIVATE))

    val speed: Float
        get() = PlaybackSpeed.restore(prefs.all[KEY_SPEED] as? Float)

    fun save(speed: Float) {
        if (PlaybackSpeed.matches(speed, this.speed)) return
        prefs.edit { if (PlaybackSpeed.isNormal(speed)) remove(KEY_SPEED) else putFloat(KEY_SPEED, speed) }
    }

    companion object {
        const val FILE = "playback_speed"
        private const val KEY_SPEED = "speed"
    }
}
