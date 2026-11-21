@file:OptIn(UnstableApi::class)

package app.plak.playback.cache

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import app.plak.diagnostics.AppLog
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Carries out [ReadPlanner]'s rules on the real caches. Thread-safe; one per process.
 *
 * Changes of a song's record (and the discarding of its bytes) happen under one lock, and only
 * while nothing else is writing that song into that cache: a writer of the old file could
 * otherwise commit its bytes under the new record (Media3 even fails the commit when a span
 * ends past the recorded length). Every discard bumps the entry's epoch, so readers that
 * may have read the old bytes notice and stop.
 */
class IntegrityGuard {
    private val lock = Any()

    /** Open network sources per cache entry, i.e. possible writers. Guarded by [lock]. */
    private val writers = HashMap<EntryKey, Int>()

    private val epochs = ConcurrentHashMap<EntryKey, AtomicLong>()

    private data class EntryKey(val cache: Cache, val key: String)

    /** What [cache] holds for [key] now. */
    fun entry(cache: Cache, key: String): ReadPlanner.Entry {
        val metadata = cache.getContentMetadata(key)
        val stored = SongRecords.read(metadata)
        val length = ContentMetadata.getContentLength(metadata)
        val hasData = cache.getCachedSpans(key).isNotEmpty()
        val hasMetadata = stored != null || length != C.LENGTH_UNSET.toLong()
        // A record whose length disagrees with the stored content length is not trusted.
        val record = stored?.takeIf { length == C.LENGTH_UNSET.toLong() || length == it.file.contentLength }
        val complete = record != null && length == record.file.contentLength &&
            cache.isCached(key, 0, record.file.contentLength)
        return ReadPlanner.Entry(record, hasData, hasMetadata, complete)
    }

    /** The file [cache] records for [key] (trusted or not), or null. Cheap; any thread. */
    fun recordedFile(cache: Cache, key: String): AudioFileId? = SongRecords.read(cache.getContentMetadata(key))?.file

    /** Changes whenever the bytes of [key] in [cache] are discarded. */
    fun epoch(cache: Cache, key: String): Long = epochs[EntryKey(cache, key)]?.get() ?: 0L

    /**
     * Drops the bytes and record of [key] in [cache], unless something is writing it right now.
     * Returns whether it did.
     */
    fun discard(cache: Cache, key: String, cacheName: String, why: String): Boolean = synchronized(lock) {
        if ((writers[EntryKey(cache, key)] ?: 0) > 0) {
            AppLog.w(TAG, "$cacheName cache: $key holds another file ($why), but it is being written; not discarding now")
            return false
        }
        try {
            discardLocked(cache, key, cacheName, why)
            true
        } catch (e: Cache.CacheException) {
            AppLog.e(TAG, "$cacheName cache: could not discard $key", e)
            false
        }
    }

    /**
     * The network end of a read opened [opened] and is about to serve it into [cache] (null: no
     * cache to write). Throws [StreamChangedException] if that would mix files; otherwise
     * registers the caller as a writer of the entry until [release] and returns whether its
     * bytes may be written: only if the entry's record names [opened]. When the record cannot be
     * stored (disk full, broken index) a [strict] caller gets the [Cache.CacheException]; others
     * may serve the bytes but must not write them.
     */
    fun admit(
        cache: Cache?,
        key: String,
        cacheName: String,
        opened: SongRecord,
        expected: AudioFileId?,
        strict: Boolean,
    ): Boolean = synchronized(lock) {
        val entry = cache?.let { entry(it, key) } ?: ReadPlanner.Entry.EMPTY
        when (val admission = ReadPlanner.admit(entry, opened, expected)) {
            is ReadPlanner.Admission.Refuse -> {
                AppLog.w(TAG, "integrity: $key refused (${admission.why})")
                if (admission.discard && cache != null) {
                    if ((writers[EntryKey(cache, key)] ?: 0) == 0) {
                        try {
                            discardLocked(cache, key, cacheName, admission.why)
                        } catch (e: Cache.CacheException) {
                            AppLog.e(TAG, "$cacheName cache: could not discard $key", e)
                        }
                    } else {
                        AppLog.w(TAG, "$cacheName cache: $key is being written by another reader; discarding later")
                    }
                }
                throw StreamChangedException("$key: ${admission.why}")
            }
            is ReadPlanner.Admission.Admit -> {
                if (cache == null) return@synchronized false
                var recorded = true
                if (admission.writeRecord) {
                    try {
                        cache.applyContentMetadataMutations(key, SongRecords.write(opened))
                    } catch (e: Cache.CacheException) {
                        if (strict) throw e
                        AppLog.w(TAG, "$cacheName cache: cannot record $key, serving it uncached: ${e.message}")
                        recorded = false
                    }
                }
                val entryKey = EntryKey(cache, key)
                writers[entryKey] = (writers[entryKey] ?: 0) + 1
                recorded
            }
        }
    }

    /** The source [admit] registered for [cache] and [key] closed. */
    fun release(cache: Cache, key: String) {
        synchronized(lock) {
            val entryKey = EntryKey(cache, key)
            val count = (writers[entryKey] ?: return) - 1
            if (count <= 0) writers.remove(entryKey) else writers[entryKey] = count
        }
    }

    private fun discardLocked(cache: Cache, key: String, cacheName: String, why: String) {
        val bytes = cache.getCachedBytes(key, 0, C.LENGTH_UNSET.toLong())
        epochs.getOrPut(EntryKey(cache, key)) { AtomicLong() }.incrementAndGet()
        cache.removeResource(key)
        // The entry survives removeResource while it is locked (the caller may hold a lock).
        if (cache.getContentMetadata(key).let { SongRecords.read(it) != null || ContentMetadata.getContentLength(it) != C.LENGTH_UNSET.toLong() }) {
            cache.applyContentMetadataMutations(key, SongRecords.clear())
        }
        AppLog.w(TAG, "integrity: discarded $key from the $cacheName cache ($bytes bytes; $why)")
    }

    private companion object {
        const val TAG = "cache"
    }
}
