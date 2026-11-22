@file:OptIn(UnstableApi::class)

package app.plak.playback.cache

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import app.plak.innertube.AudioQuality
import app.plak.playback.YouTubeDataSource
import app.plak.settings.AudioQualitySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.robolectric.RuntimeEnvironment
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** The bytes of a fake audio file: a pattern that differs between files and positions. */
internal fun fileBytes(file: AudioFileId, from: Long = 0, until: Long = file.contentLength): ByteArray =
    ByteArray((until - from).toInt()) { i -> byteAt(file, from + i) }

private fun byteAt(file: AudioFileId, position: Long): Byte =
    ((position * 31 + file.itag * 7 + file.contentLength) % 251).toByte()

/**
 * A fake YouTube: serves, per video id, whatever file [files] (high quality) or [lowFiles] (low
 * quality; falls back to [files] like the real resolver) says right now. Counts resolutions and
 * opens and records the quality each asked for; [offline] makes both fail like a dead network.
 */
internal class FakeNetwork {
    val files = ConcurrentHashMap<String, SongRecord>()
    val lowFiles = ConcurrentHashMap<String, SongRecord>()
    val resolves = AtomicInteger()
    val opens = AtomicInteger()
    val bytesServed = AtomicInteger()

    /** The quality of every resolution and every network open, in order. */
    val resolvedQualities = java.util.concurrent.CopyOnWriteArrayList<AudioQuality>()
    val openedQualities = java.util.concurrent.CopyOnWriteArrayList<AudioQuality>()

    private fun fileFor(videoId: String, quality: AudioQuality): SongRecord? =
        (if (quality == AudioQuality.LOW) lowFiles[videoId] else null) ?: files[videoId]

    @Volatile var offline = false

    /** Opens of these video ids fail with the given exception (a song the server refuses, say). */
    val refusals = ConcurrentHashMap<String, java.io.IOException>()

    /** Fails reads at this absolute position (simulates a dropped connection), once. */
    @Volatile var failReadAt: Long? = null

    val resolver = SongResolver { videoId, quality, spec ->
        resolves.incrementAndGet()
        resolvedQualities += quality
        if (offline) throw networkError(spec)
        fileFor(videoId, quality) ?: throw HttpDataSourceException(
            "unknown $videoId", spec, PlaybackException.ERROR_CODE_IO_UNSPECIFIED, HttpDataSourceException.TYPE_OPEN,
        )
    }

    val sourceFactory = DataSource.Factory { Source() }

    private fun networkError(spec: DataSpec) = HttpDataSourceException(
        "offline", spec, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSourceException.TYPE_OPEN,
    )

    inner class Source : BaseDataSource(true), IdentifiedDataSource {
        private var spec: DataSpec? = null
        private var file: SongRecord? = null
        private var position = 0L
        private var remaining = 0L

        override val openedFile: SongRecord? get() = file

        override fun open(dataSpec: DataSpec): Long {
            spec = dataSpec
            val id = YouTubeDataSource.videoIdOf(dataSpec.uri) ?: error("not a song: ${dataSpec.uri}")
            if (offline) throw networkError(dataSpec)
            refusals[id]?.let { throw it }
            opens.incrementAndGet()
            val quality = YouTubeDataSource.qualityOf(dataSpec)
            openedQualities += quality
            val record = fileFor(id, quality) ?: error("unknown $id")
            file = record
            val length = record.file.contentLength
            check(dataSpec.position <= length) { "position ${dataSpec.position} beyond $length" }
            position = dataSpec.position
            remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) length - position
            else minOf(dataSpec.length, length - position)
            transferInitializing(dataSpec)
            transferStarted(dataSpec)
            return remaining
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (remaining == 0L) return C.RESULT_END_OF_INPUT
            val failAt = failReadAt
            if (offline || (failAt != null && position >= failAt)) {
                failReadAt = null
                throw HttpDataSourceException(
                    "connection lost", spec!!, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    HttpDataSourceException.TYPE_READ,
                )
            }
            var n = minOf(length.toLong(), remaining, 4096L).toInt()
            if (failAt != null && failAt > position) n = minOf(n.toLong(), failAt - position).toInt()
            val f = file!!.file
            for (i in 0 until n) buffer[offset + i] = byteAt(f, position + i)
            position += n
            remaining -= n
            bytesServed.addAndGet(n)
            bytesTransferred(n)
            return n
        }

        override fun getUri(): Uri? = spec?.uri

        override fun close() {
            if (spec != null && file != null) transferEnded()
            spec = null
            file = null
        }
    }
}

/** Caches in a fresh temporary directory, over [network]. */
internal class TestCaches(
    val network: FakeNetwork = FakeNetwork(),
    limitBytes: Long = 100L * 1024 * 1024,
    val dir: File = Files.createTempDirectory("plak-cache").toFile(),
) {
    val limit = MutableStateFlow(limitBytes)
    val quality = MutableStateFlow(AudioQualitySettings.DEFAULT)

    /** Whether the phone is "on mobile data". */
    @Volatile var metered = false
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val database = StandaloneDatabaseProvider(RuntimeEnvironment.getApplication())
    val caches = AudioCaches(
        rootDir = dir,
        databaseProvider = database,
        cacheLimitBytes = limit,
        networkSourceFactory = network.sourceFactory,
        resolver = network.resolver,
        audioQuality = quality,
        isMeteredNetwork = { metered },
        scope = scope,
    )

    fun player(): SongDataSource = SongDataSource(caches)

    fun release(keepFiles: Boolean = false) {
        scope.cancel()
        caches.release()
        database.close()
        if (!keepFiles) dir.deleteRecursively()
    }
}

internal fun spec(videoId: String, position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()): DataSpec =
    DataSpec.Builder()
        .setUri(YouTubeDataSource.uriFor(videoId))
        .setPosition(position)
        .setLength(length)
        .setFlags(DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN or DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION)
        .build()

/** Opens [source] at [position] and reads [count] bytes (or to the end), then closes it. */
internal fun readFrom(source: DataSource, videoId: String, position: Long = 0, count: Long = Long.MAX_VALUE): ByteArray {
    val out = ByteArrayOutputStream()
    try {
        source.open(spec(videoId, position))
        val buffer = ByteArray(8192)
        while (out.size() < count) {
            val n = source.read(buffer, 0, minOf(buffer.size.toLong(), count - out.size()).toInt())
            if (n == C.RESULT_END_OF_INPUT) break
            out.write(buffer, 0, n)
        }
    } finally {
        source.close()
    }
    return out.toByteArray()
}

/** Whether the app's event log has an entry containing [text] after entry [sinceId]. */
internal fun logged(text: String, sinceId: Long = -1): Boolean =
    app.plak.diagnostics.AppLog.events.entries.value.any { it.id > sinceId && text in it.message }

internal fun lastLogId(): Long = app.plak.diagnostics.AppLog.events.entries.value.lastOrNull()?.id ?: -1

internal fun record(itag: Int, length: Long, loudness: Double? = null) = SongRecord(AudioFileId(itag, length), loudness)
