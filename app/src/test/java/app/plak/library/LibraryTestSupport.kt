package app.plak.library

import androidx.room.Room
import app.plak.innertube.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.robolectric.RuntimeEnvironment

internal fun inMemoryDatabase(): PlakDatabase =
    Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), PlakDatabase::class.java).build()

/** Strictly increasing fake time, so every write gets a distinct timestamp. */
internal class TestClock(var now: Long = 1_000_000L) : () -> Long {
    override fun invoke(): Long = now++
}

internal fun song(id: String, thumbnail: Boolean = true) = Song(
    videoId = id,
    title = "Title $id",
    artists = "Artist $id",
    album = "Album $id",
    durationText = "3:${id.length.toString().padStart(2, '0')}",
    thumbnailUrl = if (thumbnail) "https://img.example/$id.jpg" else null,
)

/** Collects a flow on a background thread so tests can await each emission. */
internal class FlowRecorder<T>(scope: CoroutineScope, flow: Flow<T>) {
    private val values = Channel<T>(Channel.UNLIMITED)
    private val job = scope.launch(Dispatchers.IO) { flow.collect { values.send(it) } }

    suspend fun next(): T = withTimeout(5_000) { values.receive() }

    /** Fails if another value arrives within [waitMs]. */
    suspend fun assertNoMore(waitMs: Long = 300) {
        val extra = kotlinx.coroutines.withTimeoutOrNull(waitMs) { values.receive() }
        check(extra == null) { "Unexpected emission: $extra" }
    }

    fun cancel() = job.cancel()
}
