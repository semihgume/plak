package app.plak.settings

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** User settings, stored in SharedPreferences and exposed as flows so changes apply at once. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val normalizeLoudnessState = MutableStateFlow(prefs.getBoolean(KEY_NORMALIZE_LOUDNESS, true))

    /** Turn loud songs down to a common level. On by default. */
    val normalizeLoudness: StateFlow<Boolean> = normalizeLoudnessState.asStateFlow()

    fun setNormalizeLoudness(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_NORMALIZE_LOUDNESS, enabled) }
        normalizeLoudnessState.value = enabled
    }

    private val autoplayState = MutableStateFlow(prefs.getBoolean(KEY_AUTOPLAY, true))

    /** When the queue runs low, extend it with similar songs. On by default. */
    val autoplay: StateFlow<Boolean> = autoplayState.asStateFlow()

    fun setAutoplay(enabled: Boolean) {
        prefs.edit { putBoolean(KEY_AUTOPLAY, enabled) }
        autoplayState.value = enabled
    }

    private companion object {
        const val FILE = "settings"
        const val KEY_NORMALIZE_LOUDNESS = "normalize_loudness"
        const val KEY_AUTOPLAY = "autoplay"
    }
}
