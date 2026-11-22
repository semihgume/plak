package app.plak.playback

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import androidx.core.content.edit
import app.plak.diagnostics.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The equalizer's saved settings (their own preferences file) and what the phone's equalizer can
 * do. Shared by the settings screens and the playback service ([EqualizerController]), which
 * applies the settings to the player.
 *
 * What the phone can do is found out once per process, on first need, with a throwaway effect on
 * a session of its own; so the equalizer screen works before anything has played and while the
 * playback service is not running.
 */
class EqualizerStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val settingsState = MutableStateFlow(EqualizerSettings.decode(prefs.getString(KEY_SETTINGS, null)))
    val settings: StateFlow<EqualizerSettings> = settingsState.asStateFlow()

    private val availabilityState = MutableStateFlow<EqualizerAvailability>(EqualizerAvailability.Unknown)
    val availability: StateFlow<EqualizerAvailability> = availabilityState.asStateFlow()

    private val probeLock = Mutex()

    /** Changes and saves the settings. Main thread. */
    fun update(change: (EqualizerSettings) -> EqualizerSettings) {
        val updated = change(settingsState.value)
        if (updated == settingsState.value) return
        settingsState.value = updated
        prefs.edit { putString(KEY_SETTINGS, updated.encode()) }
    }

    /** Finds out what the phone's equalizer can do, once; later calls return the first answer. */
    suspend fun probe(): EqualizerAvailability = probeLock.withLock {
        availabilityState.value.takeIf { it != EqualizerAvailability.Unknown }?.let { return it }
        val result = withContext(Dispatchers.IO) { probeNow() }
        availabilityState.value = result
        result
    }

    private fun probeNow(): EqualizerAvailability {
        val listed = try {
            AudioEffect.queryEffects()?.any { it.type == AudioEffect.EFFECT_TYPE_EQUALIZER } ?: false
        } catch (e: RuntimeException) {
            AppLog.w(TAG, "could not list audio effects: ${e.javaClass.simpleName}")
            false
        }
        if (!listed) {
            AppLog.i(TAG, "the phone has no equalizer effect")
            return EqualizerAvailability.Unavailable
        }
        val audio = appContext.getSystemService(AudioManager::class.java)
        val session = audio?.generateAudioSessionId() ?: AudioManager.ERROR
        if (session == AudioManager.ERROR) return EqualizerAvailability.Unavailable
        var effect: Equalizer? = null
        return try {
            val eq = Equalizer(0, session).also { effect = it }
            val bands = eq.numberOfBands.toInt()
            val range = eq.bandLevelRange
            val frequencies = List(bands) { eq.getCenterFreq(it.toShort()) / 1000 }
            val presets = List(eq.numberOfPresets.toInt()) { index ->
                eq.usePreset(index.toShort())
                EqualizerPreset(eq.getPresetName(index.toShort()), List(bands) { eq.getBandLevel(it.toShort()).toInt() })
            }
            if (bands == 0 || range.size < 2) {
                EqualizerAvailability.Unavailable
            } else {
                AppLog.i(TAG, "equalizer: $bands bands, ${presets.size} presets")
                EqualizerAvailability.Available(
                    EqualizerCapabilities(frequencies, range[0].toInt(), range[1].toInt(), presets),
                )
            }
        } catch (e: Exception) {
            // RuntimeException, UnsupportedOperationException, IllegalArgumentException, IllegalStateException.
            AppLog.w(TAG, "equalizer not available: ${e.javaClass.simpleName}")
            EqualizerAvailability.Unavailable
        } finally {
            try {
                effect?.release()
            } catch (_: RuntimeException) {
            }
        }
    }

    companion object {
        private const val TAG = "equalizer"
        private const val FILE = "equalizer"
        private const val KEY_SETTINGS = "settings"
    }
}
