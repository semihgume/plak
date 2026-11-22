package app.plak.playback

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps [player]'s loudness-normalization gain (its part of [volume]) at that of the current song. Re-applies
 * when the current item changes, when any stream gets (re)resolved, and when the setting is
 * toggled. A song whose loudness is unknown plays at full volume.
 *
 * The loudness comes with the resolved stream; a song played from a cache without resolving
 * it uses the value stored with the cached song ([cachedLoudness], by video id).
 *
 * Must be created, started and released on the player's application thread (the main thread).
 */
class LoudnessController(
    private val player: Player,
    private val streams: ResolvedStreams,
    private val cachedLoudness: StateFlow<Map<String, Double>>,
    private val enabled: StateFlow<Boolean>,
    private val volume: PlayerVolume,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val listener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = apply()
    }

    fun start() {
        player.addListener(listener)
        scope.launch { combine(enabled, streams.streams, cachedLoudness) { _, _, _ -> }.collect { apply() } }
        apply()
    }

    fun release() {
        scope.cancel()
        player.removeListener(listener)
    }

    private fun apply() {
        val loudnessDb = currentVideoId()?.let { streams[it]?.loudnessDb ?: cachedLoudness.value[it] }
        val gain = LoudnessGain.forLoudness(loudnessDb, enabled.value)
        volume.setLoudnessGain(gain)
    }

    private fun currentVideoId(): String? {
        val item = player.currentMediaItem ?: return null
        return item.mediaId.takeIf { it.isNotEmpty() && it != MediaItem.DEFAULT_MEDIA_ID }
            ?: item.localConfiguration?.uri?.let(YouTubeDataSource::videoIdOf)
    }
}
