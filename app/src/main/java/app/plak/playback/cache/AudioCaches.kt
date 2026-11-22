@file:OptIn(UnstableApi::class)

package app.plak.playback.cache

import androidx.annotation.OptIn
import androidx.annotation.WorkerThread
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.Cache.CacheException
import androidx.media3.datasource.cache.SimpleCache
import app.plak.diagnostics.AppLog
import app.plak.innertube.AudioQuality
import app.plak.settings.AudioQualitySettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Resolves which file the network serves for a song (one network request at most; cached). */
fun interface SongResolver {
    /** Blocking; throws [IOException] (as the network data source would) when it cannot tell. */
    @Throws(IOException::class)
    fun resolve(videoId: String, quality: AudioQuality, dataSpec: DataSpec): SongRecord
}

/**
 * The two on-disk caches of song audio and everything built on them. One per process, owned by
 * `AppContainer`; both live in app-private storage under [rootDir] (not the system's cache
 * directory, which may be wiped under a playing song).
 *
 * - **Playback cache** (`rootDir/playback`): every played byte is written here; least recently
 *   used songs are evicted to stay under [cacheLimitBytes], which applies at once when it changes.
 * - **Download cache** (`rootDir/downloads`): written only by the download engine through
 *   [downloadDataSourceFactory]; never evicted.
 *
 * Entries are keyed by song ([SongCacheKeys]) and carry a [SongRecord] (file identity and
 * loudness); [IntegrityGuard] keeps bytes of different files apart. Players read through
 * [playerDataSourceFactory], in the quality [QualityPlanner] picks from [audioQuality] and
 * [isMeteredNetwork]; downloads are always high. Everything here is thread-safe; the caches
 * open on a background thread at start, and methods called before that finishes wait for it.
 */
class AudioCaches(
    private val rootDir: File,
    private val databaseProvider: DatabaseProvider,
    private val cacheLimitBytes: StateFlow<Long>,
    /** Creates the network source ([app.plak.playback.YouTubeDataSource]); must be [IdentifiedDataSource]s. */
    private val networkSourceFactory: DataSource.Factory,
    private val resolver: SongResolver,
    /** The audio quality setting; read at every open of a song by the player. */
    private val audioQuality: StateFlow<AudioQualitySettings>,
    /** Whether the phone is on mobile data now ([app.plak.playback.MeteredNetwork]). Any thread. */
    private val isMeteredNetwork: () -> Boolean,
    private val scope: CoroutineScope,
) {
    val guard = IntegrityGuard()

    private val inUse = ConcurrentHashMap<String, Int>()

    private val playbackBytes = MutableStateFlow(0L)
    private val downloadBytes = MutableStateFlow(0L)
    private val loudness = MutableStateFlow<Map<String, Double>>(emptyMap())

    /** Bytes in the playback cache, updated as songs are written and evicted. */
    val playbackCacheBytes: StateFlow<Long> = playbackBytes.asStateFlow()

    /** Bytes in the download cache. */
    val downloadCacheBytes: StateFlow<Long> = downloadBytes.asStateFlow()

    /**
     * Loudness (as in `AudioStream.loudnessDb`) of recently opened cached songs by video id, so
     * a song played without resolving it is still normalized. At most [LOUDNESS_CAPACITY] entries.
     */
    val cachedLoudness: StateFlow<Map<String, Double>> = loudness.asStateFlow()

    private class Opened(val cache: SimpleCache, val evictor: SongCacheEvictor, val usable: Boolean)

    private val playback: Opened by lazy {
        open(PLAYBACK, File(rootDir, "playback")) {
            SongCacheEvictor(
                maxBytes = cacheLimitBytes.value,
                evicting = true,
                inUse = ::isInUse,
                onSizeChanged = { playbackBytes.value = it },
                onEvicted = { songs, bytes, after, max ->
                    AppLog.i(TAG, "playback cache: evicted $songs song(s), ${mb(bytes)}; now ${mb(after)} of ${mb(max)}")
                },
            )
        }
    }

    private val download: Opened by lazy {
        open(DOWNLOAD, File(rootDir, "downloads")) {
            SongCacheEvictor(Long.MAX_VALUE, evicting = false, onSizeChanged = { downloadBytes.value = it })
        }
    }

    /** The playback cache (evicting). */
    val playbackCache: Cache get() = playback.cache

    /** The download cache (never evicts). The download engine writes it via [downloadDataSourceFactory]. */
    val downloadCache: Cache get() = download.cache

    internal val usablePlaybackCache: Cache? get() = playback.takeIf { it.usable }?.cache
    internal val usableDownloadCache: Cache? get() = download.takeIf { it.usable }?.cache

    /** For the player: download cache, then playback cache, then the network. */
    val playerDataSourceFactory: DataSource.Factory = SongDataSource.Factory(this)

    /**
     * For Media3's downloader (`DownloadManager` / `ProgressiveDownloader`): writes into the
     * download cache, reads missing bytes from the network with the same integrity rules (a
     * partial download of another file is discarded and the download fails once, so its retry
     * starts over). Download requests use `plak://song/<videoId>` URIs; their cache key is
     * [SongCacheKeys.forVideoId] (set `customCacheKey` to it or leave it unset). Downloads are
     * always the high file: their requests carry no quality, which the network source reads as
     * high (`YouTubeDataSource.qualityOf`).
     */
    val downloadDataSourceFactory: CacheDataSource.Factory by lazy {
        CacheDataSource.Factory()
            .setCache(downloadCache)
            .setCacheKeyFactory(SongCacheKeys.factory)
            .setUpstreamDataSourceFactory {
                VerifiedUpstream(createNetworkSource(), guard, downloadCache, DOWNLOAD, read = null)
            }
    }

    /** Opens both caches in the background, logs their sizes and follows the size limit. */
    fun start() {
        scope.launch(Dispatchers.IO) {
            val p = playback
            val d = download
            AppLog.i(
                TAG,
                "playback cache: ${p.cache.keys.size} song(s), ${mb(playbackBytes.value)} of ${mb(p.evictor.maxBytes)}" +
                    (if (p.usable) "" else " (unusable)") +
                    "; download cache: ${d.cache.keys.size} song(s), ${mb(downloadBytes.value)}" +
                    (if (d.usable) "" else " (unusable)"),
            )
            cacheLimitBytes.collect { limit ->
                if (limit != p.evictor.maxBytes) {
                    AppLog.i(TAG, "playback cache limit: ${mb(limit)}")
                    p.evictor.setMaxBytes(p.cache, limit)
                }
            }
        }
    }

    /** True if the whole song is in either cache, so it plays without a network. Any thread. */
    fun isAvailableOffline(videoId: String): Boolean {
        val key = SongCacheKeys.forVideoId(videoId)
        return usableDownloadCache?.let { guard.entry(it, key).complete } == true ||
            usablePlaybackCache?.let { guard.entry(it, key).complete } == true
    }

    /** True if the whole song is in the download cache. Any thread. */
    fun isDownloaded(videoId: String): Boolean =
        usableDownloadCache?.let { guard.entry(it, SongCacheKeys.forVideoId(videoId)).complete } == true

    /** Whether the download cache could be opened; when not, [isDownloaded] proves nothing. Any thread. */
    val isDownloadCacheUsable: Boolean get() = usableDownloadCache != null

    /** Video ids with any bytes or record in the download cache. Any thread. */
    fun downloadCacheVideoIds(): Set<String> =
        usableDownloadCache?.keys?.mapNotNullTo(HashSet()) { SongCacheKeys.videoIdOf(it) } ?: emptySet()

    /** Bytes of [videoId] in the download cache (complete or not). Any thread. */
    fun downloadedBytes(videoId: String): Long =
        usableDownloadCache?.getCachedBytes(SongCacheKeys.forVideoId(videoId), 0, Long.MAX_VALUE) ?: 0L

    /** Deletes the playback cache's songs. Downloads stay. Songs being written may leave a part behind. */
    @WorkerThread
    fun clearPlaybackCache() {
        val cache = usablePlaybackCache ?: return
        val before = playbackBytes.value
        for (key in cache.keys) cache.removeResource(key)
        AppLog.i(TAG, "playback cache cleared (${mb(before)} before, ${mb(playbackBytes.value)} after)")
    }

    /**
     * Deletes one song from the download cache. Stop its download first; Media3's
     * `DownloadManager.removeDownload` does both for songs it manages.
     */
    @WorkerThread
    fun removeDownload(videoId: String) {
        val cache = usableDownloadCache ?: return
        val key = SongCacheKeys.forVideoId(videoId)
        val bytes = cache.getCachedBytes(key, 0, Long.MAX_VALUE)
        cache.removeResource(key)
        AppLog.i(TAG, "download cache: removed $videoId (${mb(bytes)})")
    }

    internal fun createNetworkSource(): IdentifiedDataSource =
        networkSourceFactory.createDataSource() as IdentifiedDataSource

    internal fun resolve(videoId: String, quality: AudioQuality, dataSpec: DataSpec): SongRecord =
        resolver.resolve(videoId, quality, dataSpec)

    internal val audioQualitySettings: AudioQualitySettings get() = audioQuality.value

    internal fun isMetered(): Boolean = isMeteredNetwork()

    internal fun publishLoudness(videoId: String, loudnessDb: Double) {
        loudness.update { current ->
            if (current[videoId] == loudnessDb) return@update current
            val next = LinkedHashMap(current)
            next.remove(videoId)
            next[videoId] = loudnessDb
            while (next.size > LOUDNESS_CAPACITY) next.remove(next.keys.first())
            next
        }
    }

    internal fun markInUse(key: String) {
        inUse.merge(key, 1, Int::plus)
    }

    internal fun markNotInUse(key: String) {
        inUse.computeIfPresent(key) { _, count -> if (count <= 1) null else count - 1 }
    }

    private fun isInUse(key: String): Boolean = inUse.containsKey(key)

    /** Releases both caches (tests). */
    fun release() {
        playback.cache.release()
        download.cache.release()
    }

    /**
     * Opens the cache in [dir]. If its index cannot be read it is deleted and started over empty
     * (losing its songs beats losing playback); if that fails too it stays unusable and reads
     * skip it.
     */
    private fun open(name: String, dir: File, evictor: () -> SongCacheEvictor): Opened {
        val first = evictor()
        val cache = SimpleCache(dir, first, databaseProvider)
        try {
            cache.checkInitialization()
            first.trim(cache) // The limit may have been lowered while the app was not running.
            return Opened(cache, first, usable = true)
        } catch (e: CacheException) {
            AppLog.e(TAG, "$name cache could not be opened; starting it over empty", e)
        }
        cache.release()
        try {
            SimpleCache.delete(dir, databaseProvider)
        } catch (e: RuntimeException) {
            AppLog.e(TAG, "$name cache could not be deleted", e)
        }
        val second = evictor()
        val fresh = SimpleCache(dir, second, databaseProvider)
        return try {
            fresh.checkInitialization()
            Opened(fresh, second, usable = true)
        } catch (e: CacheException) {
            AppLog.e(TAG, "$name cache stays off: it cannot be opened", e)
            Opened(fresh, second, usable = false)
        }
    }

    companion object {
        const val PLAYBACK = "playback"
        const val DOWNLOAD = "download"
        const val LOUDNESS_CAPACITY = 64
        private const val TAG = "cache"

        private fun mb(bytes: Long): String =
            if (bytes == Long.MAX_VALUE) "no limit" else String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1_048_576.0)
    }
}
