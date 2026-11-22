@file:OptIn(UnstableApi::class)

package app.plak.playback.cache

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import app.plak.diagnostics.AppLog
import app.plak.innertube.AudioQuality
import app.plak.playback.YouTubeDataSource
import app.plak.settings.AudioQualitySettings
import java.io.IOException
import java.io.InterruptedIOException

/**
 * The player's data source for `plak://song/<videoId>`: reads through the download cache (read
 * only), then the playback cache (read and write), then the network ([VerifiedUpstream] around
 * the YouTube source). One instance serves one playlist item for as long as the player prepares
 * it, across seeks and retried loads.
 *
 * Before each open it decides with [ReadPlanner] where the bytes come from:
 * - the whole song in a cache: no network request at all;
 * - otherwise the network is asked first which file it serves, and cache entries holding
 *   another file are dropped (playback cache) or skipped (download cache) before a byte is read;
 * - without a network answer, what is cached is served and the rest fails as before.
 * Every open after the first must serve the file the first one served, and a discard by
 * anyone else during a read ends it ([StreamChangedException]; the player prepares again).
 *
 * Which quality the network is asked for is decided once per open by [QualityPlanner] and
 * travels down to the network source as the [DataSpec.customData] (an [AudioQuality]), so the
 * network end resolves exactly what this open resolved.
 */
class SongDataSource(private val caches: AudioCaches) : DataSource {
    private val identity = ReadIdentity()
    private val playbackCache = caches.usablePlaybackCache
    private val downloadCache = caches.usableDownloadCache

    private val permit = WritePermit()

    private val upstream: DataSource = VerifiedUpstream(
        caches.createNetworkSource(), caches.guard, playbackCache, AudioCaches.PLAYBACK, identity, permit,
    )

    /** Playback cache over the network. */
    private val playbackLayer: DataSource = if (playbackCache == null) upstream else CacheDataSource(
        playbackCache,
        upstream,
        FileDataSource(),
        BestEffortCacheSink(CacheDataSink(playbackCache, CacheDataSink.DEFAULT_FRAGMENT_SIZE), permit),
        CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
        /* eventListener = */ null,
        SongCacheKeys.factory,
    )

    /** Download cache (read only) over the playback layer. */
    private val downloadLayer: DataSource? = downloadCache?.let {
        CacheDataSource(
            it,
            playbackLayer,
            FileDataSource(),
            /* cacheWriteDataSink = */ null,
            CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR,
            /* eventListener = */ null,
            SongCacheKeys.factory,
        )
    }

    private var current: DataSource? = null
    private var key: String? = null
    private var watchDownloadEpoch = false
    private var playbackEpoch = 0L
    private var downloadEpoch = 0L
    private var opens = 0

    override fun addTransferListener(transferListener: TransferListener) {
        // The download layer passes it down to the playback layer and the network.
        (downloadLayer ?: playbackLayer).addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val videoId = YouTubeDataSource.videoIdOf(dataSpec.uri)
            ?: return playbackLayer.also { current = it }.open(dataSpec) // Not a song: the network source refuses it.
        val key = SongCacheKeys.forVideoId(videoId)
        this.key = key
        caches.markInUse(key)
        val download = downloadCache?.let { caches.guard.entry(it, key) } ?: ReadPlanner.Entry.EMPTY
        val playback = playbackCache?.let { caches.guard.entry(it, key) } ?: ReadPlanner.Entry.EMPTY

        val settings = caches.audioQualitySettings
        val metered = !settings.isUniform && caches.isMetered()
        val choice = QualityPlanner.choose(
            settings, metered, identity.servedQuality,
            listOfNotNull(onDisk(download, downloadCache, key), onDisk(playback, playbackCache, key)),
        )

        var resolved: SongRecord? = null
        var resolveError: IOException? = null
        if (ReadPlanner.needsResolve(download, playback)) {
            try {
                resolved = caches.resolve(videoId, choice.quality, dataSpec)
            } catch (e: InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                resolveError = e
            }
        }

        val plan = when (val p = ReadPlanner.plan(download, playback, resolved, identity.served)) {
            is ReadPlanner.Plan.Refuse -> {
                AppLog.w(TAG, "$videoId: integrity: ${p.why}; preparing it again")
                throw StreamChangedException("$videoId: ${p.why}")
            }
            is ReadPlanner.Plan.Read -> p
        }
        if (plan.discardPlaybackCache && playbackCache != null &&
            !caches.guard.discard(playbackCache, key, AudioCaches.PLAYBACK, "the read needs ${plan.expected ?: "a fresh start"}")
        ) {
            throw StreamChangedException("$videoId: the playback cache holds another file and is being written")
        }
        if (resolveError != null && !hasCachedByteAt(plan, key, dataSpec.position)) {
            // Nothing to play without the network: fail exactly as the network source would.
            throw resolveError
        }

        identity.expected = plan.expected
        plan.record?.loudnessDb?.let { caches.publishLoudness(videoId, it) }
        watchDownloadEpoch = plan.useDownloadCache && downloadLayer != null
        playbackEpoch = playbackCache?.let { caches.guard.epoch(it, key) } ?: 0L
        downloadEpoch = downloadCache?.let { caches.guard.epoch(it, key) } ?: 0L
        val source = if (watchDownloadEpoch) downloadLayer!! else playbackLayer
        current = source
        val length = source.open(dataSpec.buildUpon().setCustomData(choice.quality).build())
        if (identity.served == null) identity.served = plan.expected
        // Also when the network end set [ReadIdentity.served] during the open: it resolved this quality.
        if (identity.served != null && identity.servedQuality == null) identity.servedQuality = choice.quality
        log(videoId, plan, download, playback, dataSpec.position, quality(settings, metered, choice))
        return length
    }

    /** The file [entry] holds bytes of, with how many, or null if it holds none (or no trusted record). */
    private fun onDisk(entry: ReadPlanner.Entry, cache: Cache?, key: String): QualityPlanner.OnDisk? {
        val file = entry.file ?: return null
        if (!entry.hasData || cache == null) return null
        return QualityPlanner.OnDisk(file, cache.getCachedBytes(key, 0, file.contentLength))
    }

    /** For the log: nothing while the setting is high everywhere (as before it existed). */
    private fun quality(settings: AudioQualitySettings, metered: Boolean, choice: QualityPlanner.Choice): String {
        if (settings == AudioQualitySettings.DEFAULT && choice.quality == AudioQuality.HIGH) return ""
        val why = when {
            choice.reason != QualityPlanner.Reason.SETTING -> choice.reason.text
            settings.isUniform -> "setting: ${settings.describe()}"
            metered -> "mobile data"
            else -> "Wi-Fi"
        }
        return "; ${choice.quality.label} quality ($why)"
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = current!!.read(buffer, offset, length)
        val key = key ?: return read
        // Checked after every read, before the bytes are handed on: a cache entry may have been
        // discarded or taken over by another file (written by another reader) since the open.
        playbackCache?.let { checkEntry(it, key, playbackEpoch) }
        if (watchDownloadEpoch) downloadCache?.let { checkEntry(it, key, downloadEpoch) }
        return read
    }

    private fun checkEntry(cache: Cache, key: String, epochAtOpen: Long) {
        if (caches.guard.epoch(cache, key) != epochAtOpen) {
            throw StreamChangedException("$key: cached bytes were discarded during the read")
        }
        val expected = identity.expectedOrServed ?: return
        val recorded = caches.guard.recordedFile(cache, key)
        if (recorded != null && recorded != expected) {
            throw StreamChangedException("$key: the cache now holds $recorded, this read serves $expected")
        }
    }

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            current?.close()
        } finally {
            current = null
            identity.expected = null
            key?.let(caches::markNotInUse)
            key = null
        }
    }

    private fun hasCachedByteAt(plan: ReadPlanner.Plan.Read, key: String, position: Long): Boolean =
        (plan.useDownloadCache && downloadCache?.isCached(key, position, 1) == true) ||
            playbackCache?.isCached(key, position, 1) == true

    private fun log(
        videoId: String,
        plan: ReadPlanner.Plan.Read,
        download: ReadPlanner.Entry,
        playback: ReadPlanner.Entry,
        position: Long,
        quality: String,
    ) {
        opens++
        val where = when (plan.source) {
            ReadPlanner.Source.DOWNLOAD_CACHE -> "from the download cache"
            ReadPlanner.Source.PLAYBACK_CACHE -> "from the playback cache"
            ReadPlanner.Source.NETWORK -> "from the network" + partly(plan, download, playback)
            ReadPlanner.Source.CACHE_ONLY_OFFLINE -> "from the cache only, no network answer" + partly(plan, download, playback)
        }
        val message = "$videoId: serving $where at byte $position$quality"
        if (opens == 1) AppLog.i(TAG, message) else AppLog.d(TAG, message)
    }

    private fun partly(plan: ReadPlanner.Plan.Read, download: ReadPlanner.Entry, playback: ReadPlanner.Entry): String {
        val length = plan.expected?.contentLength ?: return ""
        val key = key ?: return ""
        val cached = maxOf(
            if (plan.useDownloadCache && download.hasData) downloadCache?.getCachedBytes(key, 0, length) ?: 0L else 0L,
            if (!plan.discardPlaybackCache && playback.hasData) playbackCache?.getCachedBytes(key, 0, length) ?: 0L else 0L,
        )
        return if (cached > 0) " (${cached * 100 / length}% cached)" else ""
    }

    class Factory(private val caches: AudioCaches) : DataSource.Factory {
        override fun createDataSource(): DataSource = SongDataSource(caches)
    }

    private companion object {
        const val TAG = "cache"
    }
}
