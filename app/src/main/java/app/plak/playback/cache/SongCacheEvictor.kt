@file:OptIn(UnstableApi::class)

package app.plak.playback.cache

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet

/**
 * Keeps track of a cache's size and, when [evicting], keeps it under [maxBytes] by removing the
 * least recently used songs as a whole (a song cut in half would need the network anyway). Songs
 * being written or played are only cut as a last resort, when they alone exceed the limit.
 *
 * Unlike Media3's `LeastRecentlyUsedCacheEvictor` the limit can change at run time ([setMaxBytes]).
 * Media3 calls the [CacheEvictor] methods with the cache's monitor held; so does [setMaxBytes].
 */
class SongCacheEvictor(
    maxBytes: Long,
    private val evicting: Boolean,
    /** Songs being played right now; spared like the song being written. Called with the cache's monitor held. */
    private val inUse: (key: String) -> Boolean = { false },
    private val onSizeChanged: (Long) -> Unit = {},
    private val onEvicted: (songs: Int, bytes: Long, sizeAfter: Long, maxBytes: Long) -> Unit = { _, _, _, _ -> },
) : CacheEvictor {
    private val spans = TreeSet(LRU_ORDER)

    @Volatile
    var maxBytes: Long = maxBytes
        private set

    /** Bytes in the cache. Read from any thread. */
    @Volatile
    var size: Long = 0L
        private set

    override fun requiresCacheSpanTouches(): Boolean = evicting

    /**
     * While the cache loads its files they are reported one by one; evicting then would pick
     * the oldest of the files seen so far, not of all. [trim] evicts once loading is done.
     */
    private var initialized = false

    override fun onCacheInitialized() {
        initialized = true
    }

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        if (length != C.LENGTH_UNSET.toLong()) evict(cache, length, protectedKey = key)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        spans.add(span)
        setSize(size + span.length)
        evict(cache, 0, protectedKey = span.key)
    }

    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        if (spans.remove(span)) setSize(size - span.length)
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        if (spans.remove(oldSpan)) setSize(size - oldSpan.length)
        spans.add(newSpan)
        setSize(size + newSpan.length)
    }

    /** Applies a new limit to [cache] at once. Blocks while the cache is busy; not on the main thread. */
    fun setMaxBytes(cache: Cache, bytes: Long) {
        synchronized(cache) {
            maxBytes = bytes
            evict(cache, 0, protectedKey = null)
        }
    }

    /** Evicts down to the current limit (after the cache has loaded). */
    fun trim(cache: Cache) = setMaxBytes(cache, maxBytes)

    private fun evict(cache: Cache, requiredBytes: Long, protectedKey: String?) {
        if (!evicting || !initialized || size + requiredBytes <= maxBytes) return
        val before = size
        val songs = HashSet<String>()
        // Whole songs first, least recently used first, sparing the songs being written or played.
        while (size + requiredBytes > maxBytes) {
            val victim = spans.firstOrNull { it.key != protectedKey && !inUse(it.key) } ?: break
            spans.filter { it.key == victim.key }.forEach { remove(cache, it) }
            songs += victim.key
        }
        // Then the song being written itself, oldest part first.
        while (size + requiredBytes > maxBytes) {
            val span = spans.firstOrNull() ?: break
            remove(cache, span)
            songs += span.key
        }
        if (before != size) onEvicted(songs.size, before - size, size, maxBytes)
    }

    private fun remove(cache: Cache, span: CacheSpan) {
        cache.removeSpan(span) // Calls back onSpanRemoved.
        // A span the cache no longer knows is not reported back; forget it here so the loops end.
        if (spans.remove(span)) setSize(size - span.length)
    }

    private fun setSize(bytes: Long) {
        size = bytes
        onSizeChanged(bytes)
    }

    private companion object {
        val LRU_ORDER = Comparator<CacheSpan> { a, b ->
            when {
                a.lastTouchTimestamp != b.lastTouchTimestamp -> a.lastTouchTimestamp.compareTo(b.lastTouchTimestamp)
                else -> a.compareTo(b)
            }
        }
    }
}
