@file:OptIn(UnstableApi::class)

package app.plak.playback

import android.media.audiofx.Equalizer
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.plak.diagnostics.AppLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Applies the saved equalizer settings ([EqualizerStore]) to [player]'s audio session. While the
 * equalizer is off no effect exists at all, so the sound is exactly as without it. A new audio
 * session gets a new effect; the effect is released with the service.
 *
 * If the effect cannot be created (the phone has none, or another app holds it), playback goes
 * on without it. Main thread only.
 */
class EqualizerController(
    private val player: ExoPlayer,
    private val store: EqualizerStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var effect: Equalizer? = null
    private var effectSession = C.AUDIO_SESSION_ID_UNSET

    /** The session the effect last failed on, so a failure is logged (and retried) once per session. */
    private var failedSession = C.AUDIO_SESSION_ID_UNSET

    private val listener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) = apply()
    }

    fun start() {
        player.addListener(listener)
        scope.launch { store.settings.collect { apply() } }
    }

    fun release() {
        scope.cancel()
        player.removeListener(listener)
        releaseEffect()
    }

    private fun apply() {
        val settings = store.settings.value
        val session = player.audioSessionId
        if (!settings.enabled || session == C.AUDIO_SESSION_ID_UNSET) {
            releaseEffect()
            return
        }
        if (effectSession != session) releaseEffect()
        val eq = effect ?: create(session) ?: return
        try {
            val range = eq.bandLevelRange
            for (band in 0 until eq.numberOfBands) {
                val level = settings.level(band).coerceIn(range[0].toInt(), range[1].toInt())
                eq.setBandLevel(band.toShort(), level.toShort())
            }
            if (!eq.enabled) eq.enabled = true
        } catch (e: RuntimeException) {
            AppLog.w(TAG, "could not apply the equalizer: ${e.javaClass.simpleName}")
        }
    }

    private fun create(session: Int): Equalizer? {
        if (failedSession == session) return null
        return try {
            Equalizer(0, session).also {
                effect = it
                effectSession = session
                AppLog.i(TAG, "attached")
            }
        } catch (e: RuntimeException) {
            failedSession = session
            AppLog.w(TAG, "could not create the equalizer: ${e.javaClass.simpleName}")
            null
        }
    }

    private fun releaseEffect() {
        val eq = effect ?: return
        effect = null
        effectSession = C.AUDIO_SESSION_ID_UNSET
        try {
            eq.enabled = false
            eq.release()
        } catch (e: RuntimeException) {
            AppLog.w(TAG, "could not release the equalizer: ${e.javaClass.simpleName}")
        }
        AppLog.i(TAG, "detached")
    }

    private companion object {
        const val TAG = "equalizer"
    }
}
