@file:OptIn(UnstableApi::class)

package app.plak.playback.cache

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSpec
import app.plak.diagnostics.AppLog

/**
 * Writes into the playback cache, but never fails the read it is attached to: when the disk is
 * full or the cache index cannot be stored, writing stops for the rest of this open and playback
 * goes on from the network. What was committed before the failure is consistent (Media3 commits
 * whole span files with their length and drops files whose length does not match).
 *
 * Writes only what [permit] allows: bytes whose file is recorded in the cache entry.
 */
class BestEffortCacheSink(private val inner: DataSink, private val permit: WritePermit) : DataSink {
    /** The inner sink is not in use for this open (not permitted, or it failed). */
    private var off = true
    private var innerOpen = false

    override fun open(dataSpec: DataSpec) {
        off = !permit.allowed
        if (off) return
        innerOpen = true
        attempt("open") { inner.open(dataSpec) }
    }

    override fun write(buffer: ByteArray, offset: Int, length: Int) {
        if (!off) attempt("write") { inner.write(buffer, offset, length) }
    }

    override fun close() {
        if (!innerOpen) return
        innerOpen = false
        // Close even after a failure: it deletes or commits the half-written file and resets
        // the inner sink for the next open.
        try {
            inner.close()
        } catch (e: Exception) {
            if (!off) AppLog.w(TAG, "playback cache: closing a cache file failed, the song continues uncached: ${e.message}")
        } finally {
            off = true
        }
    }

    private inline fun attempt(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            off = true
            AppLog.w(TAG, "playback cache: $what failed, the song continues uncached: ${e.javaClass.simpleName}: ${e.message}")
        }
    }

    private companion object {
        const val TAG = "cache"
    }
}
