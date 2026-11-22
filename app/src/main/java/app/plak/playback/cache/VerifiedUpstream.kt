@file:OptIn(UnstableApi::class)

package app.plak.playback.cache

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import app.plak.innertube.AudioQuality

/**
 * The network end of a cached read: wraps the YouTube source and, once it has resolved which
 * file it serves, lets [guard] check that file against the cache entry it will be written into
 * ([cache]) and against what the read expects ([read]). On a mismatch nothing is served: the
 * open fails with [StreamChangedException] before a single byte is read.
 *
 * [permit] tells the cache sink above whether the bytes may be written (only under a stored
 * record). Without a permit ([strict], the download path) a record that cannot be stored fails
 * the open instead, and so does an open past bytes that are no longer cached.
 */
class VerifiedUpstream(
    private val inner: IdentifiedDataSource,
    private val guard: IntegrityGuard,
    private val cache: Cache?,
    private val cacheName: String,
    private val read: ReadIdentity?,
    private val permit: WritePermit? = null,
) : DataSource {
    private val strict = permit == null
    private var registeredKey: String? = null

    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        permit?.allowed = false
        val key = dataSpec.key ?: SongCacheKeys.factory.buildCacheKey(dataSpec)
        if (strict && cache != null && dataSpec.position > 0 && !cache.isCached(key, 0, dataSpec.position)) {
            // Media3's CacheWriter fills holes front to back and remembers how far it got; bytes
            // before this point were dropped under it (an integrity discard or a removal). Going
            // on would leave a hole that it believes is filled: fail, and start over from byte 0.
            throw StreamChangedException("$key: bytes before ${dataSpec.position} are gone; the download must start over")
        }
        val length = inner.open(dataSpec)
        val opened = inner.openedFile
            ?: return length // Not a song (nothing to check); the inner source decided.
        val mayWrite = try {
            guard.admit(cache, key, cacheName, opened, read?.expectedOrServed, strict)
        } catch (e: Exception) {
            inner.close()
            throw e
        }
        if (cache != null) registeredKey = key
        permit?.allowed = mayWrite
        read?.onNetworkFile(opened.file)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = inner.read(buffer, offset, length)

    override fun getUri(): Uri? = inner.uri

    override fun getResponseHeaders(): Map<String, List<String>> = inner.responseHeaders

    override fun close() {
        permit?.allowed = false
        try {
            inner.close()
        } finally {
            registeredKey?.let { key -> cache?.let { guard.release(it, key) } }
            registeredKey = null
        }
    }
}

/**
 * Shared by a [VerifiedUpstream] and the [BestEffortCacheSink] above it: the sink writes only
 * while the upstream's file is recorded in the cache entry. Same thread (the loader's).
 */
class WritePermit {
    @Volatile var allowed = false
}

/**
 * What one player read (one [SongDataSource], i.e. one playlist item being prepared) has
 * committed to: the file it expects for the current open, the file it already served and the
 * quality it asked for when it did. Written by the loader thread only; volatile for the odd
 * cross-thread look.
 */
class ReadIdentity {
    @Volatile var expected: AudioFileId? = null
    @Volatile var served: AudioFileId? = null
    @Volatile var servedQuality: AudioQuality? = null

    val expectedOrServed: AudioFileId? get() = expected ?: served

    /** The network is serving [file] for this read (already checked against [expectedOrServed]). */
    fun onNetworkFile(file: AudioFileId) {
        if (expected == null) expected = file
        if (served == null) served = file
    }
}
