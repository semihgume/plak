package app.plak.playback

import app.plak.innertube.AudioStream
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * The most recently resolved [AudioStream] per video id, as seen by the data source. Safe to
 * use from any thread. Songs may be resolved before they become current (pre-buffering), so
 * readers look up the id they care about instead of assuming "the latest is the current".
 *
 * Holds at most [capacity] entries; the least recently recorded ones are dropped first.
 */
class ResolvedStreams(private val capacity: Int = DEFAULT_CAPACITY) {
    init {
        require(capacity > 0) { "capacity must be positive" }
    }

    private val state = MutableStateFlow<Map<String, AudioStream>>(emptyMap())

    /** Every entry, keyed by video id. Emits whenever an entry is added or replaced. */
    val streams: StateFlow<Map<String, AudioStream>> = state.asStateFlow()

    operator fun get(videoId: String): AudioStream? = state.value[videoId]

    /** Records [stream] as the latest for its video. Re-recording an equal stream emits nothing. */
    fun record(stream: AudioStream) {
        state.update { current ->
            if (current[stream.videoId] == stream) return@update current
            val next = LinkedHashMap<String, AudioStream>(current)
            next.remove(stream.videoId)
            next[stream.videoId] = stream
            while (next.size > capacity) next.remove(next.keys.first())
            next
        }
    }

    companion object {
        const val DEFAULT_CAPACITY = 32
    }
}
