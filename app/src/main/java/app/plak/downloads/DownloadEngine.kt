@file:OptIn(UnstableApi::class)

package app.plak.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import android.os.StatFs
import androidx.annotation.MainThread
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.ProgressiveDownloader
import androidx.media3.exoplayer.scheduler.Requirements
import app.plak.artwork.OfflineArtwork
import app.plak.diagnostics.AppLog
import app.plak.innertube.Song
import app.plak.library.LibraryRepository
import app.plak.playback.YouTubeDataSource
import app.plak.playback.cache.AudioCaches
import app.plak.playback.cache.SongCacheKeys
import app.plak.settings.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The download engine: keeps the phone equal to the wanted songs (see [Downloads]).
 *
 * - **What is wanted** comes from the library's pins and likes plus the "download liked songs"
 *   setting. A change of any of them (debounced by [DEBOUNCE_MS]) and the app start run
 *   [reconcile], which plans with [DownloadPlanner] and carries the plan out.
 * - **Transfers** are Media3's [DownloadManager] (its index, in Media3's database next to the
 *   caches, is the bookkeeping: one download per song, id = video id, request data =
 *   [DownloadRequestData]). Each attempt reads `plak://song/<videoId>` through
 *   [AudioCaches.downloadDataSourceFactory] into the never-evicted download cache, on a fresh
 *   [ProgressiveDownloader]. At most [MAX_PARALLEL] at a time; the network requirement follows
 *   `AppSettings.downloadOnWifiOnly`. [PlakDownloadService] keeps the process alive meanwhile.
 * - **Failures**: Media3 does not retry by itself here; [RetryPolicy] decides, and a download
 *   waiting for its next attempt is parked as stopped ([DownloadStates.STOP_REASON_RETRY_WAIT]),
 *   which survives a process death and is resumed at the next start.
 * - **In the background**: while downloads are unfinished, [wake] keeps a job scheduled
 *   ([WakePlanner], [DownloadWakeJob]) that brings the process back when the required network is
 *   there, also after a process death, a reboot or an update. The process start resumes the
 *   downloads; the job keeps the process alive while they run.
 * - **Free space**: while less than [FreeSpacePolicy] allows is free on the volume of the
 *   download cache ([freeBytes]), the manager is paused: nothing new starts, what is there stays,
 *   nothing counts as failed, and the owner is told once ([waitingForSpace], a notification).
 *   Each reconciliation, wake and app start looks again, and so does the progress ticker.
 * - **Deletion**: removing a Media3 download deletes its bytes through
 *   [AudioCaches.removeDownload]; bytes no download owns are deleted by [reconcile].
 * - **Artwork**: each [reconcile] also tells [artwork] the thumbnails of the wanted songs, which
 *   it keeps on the phone (and deletes when no wanted song uses them) on its own, after the audio
 *   plan is carried out, so artwork never holds the audio back. It counts in [storage].
 *
 * Create on the main thread; the Media3 manager and [model] are used on the main thread only.
 */
class DownloadEngine(
    private val context: Context,
    private val library: LibraryRepository,
    private val settings: AppSettings,
    private val caches: AudioCaches,
    databaseProvider: DatabaseProvider,
    private val scope: CoroutineScope,
    private val retryPolicy: RetryPolicy = RetryPolicy(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val artwork: OfflineArtwork? = null,
    private val freeBytes: () -> Long = { StatFs(context.filesDir.path).availableBytes },
    private val wake: WakeScheduler? = JobWakeScheduler(context),
) : Downloads {
    private val main = Dispatchers.Main.immediate

    val manager: DownloadManager = DownloadManager(
        context,
        DefaultDownloadIndex(databaseProvider),
        { request -> SongDownloader(request) },
    ).apply {
        maxParallelDownloads = MAX_PARALLEL
        // Media3 would retry inside one attempt with the same CacheWriter, which cannot start over
        // after an integrity discard; every retry goes through RetryPolicy and a fresh downloader.
        minRetryCount = 0
        requirements = requirementsFor(settings.downloadOnWifiOnly.value)
    }

    /** Every download Media3 knows (plus ones just requested), by video id. Main thread only. */
    private val model = HashMap<String, Download>()

    /** Counted failed attempts per song since its last success or manual retry. Main thread only. */
    private val attempts = HashMap<String, Int>()
    private val retryJobs = HashMap<String, Job>()

    /** When each parked retry is due (wall clock), for planning the wake. Main thread only. */
    private val retryDueAt = HashMap<String, Long>()

    /** Downloads are paused for lack of free space (and the owner was told). Main thread only. */
    private var spaceHeld = false
    private val spaceFlow = MutableStateFlow(false)
    private var ticks = 0
    private val ready = CompletableDeferred<Unit>()
    private val reconcileLock = Mutex()
    private var reconciled = false
    private var ticker: Job? = null
    private var serviceStartRefusedAt = 0L

    private val statesFlow = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    private val modelFlow = MutableStateFlow<Map<String, Download>>(emptyMap())
    private val decoded = ConcurrentHashMap<String, Pair<ByteArray?, DownloadRequestData>>()

    private val wakeLock: PowerManager.WakeLock? =
        context.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "plak:downloads")
            ?.apply { setReferenceCounted(false) }
    private var wakeLockRefreshedAt = 0L

    override val states: StateFlow<Map<String, DownloadState>> = statesFlow.asStateFlow()

    override val waitingForSpace: StateFlow<Boolean> = spaceFlow.asStateFlow()

    @OptIn(FlowPreview::class)
    @MainThread
    fun start() {
        manager.addListener(listener)
        // Media3 starts paused and only its service resumes; downloads must also run while the
        // service may not be started (Android's limits on starting services from the background).
        // A phone already short of space stays paused until the index is loaded and checked.
        if (FreeSpacePolicy.mayDownload(readFreeBytes(), 0L, holding = false)) manager.resumeDownloads()
        scope.launch(main) {
            settings.downloadOnWifiOnly.drop(1).collect { wifiOnly ->
                manager.requirements = requirementsFor(wifiOnly)
                AppLog.i(TAG, "downloads now use ${networkName(wifiOnly)}")
                artwork?.retry()
                syncWake()
            }
        }
        scope.launch {
            ready.await()
            combine(library.downloadSources(), settings.downloadLiked) { sources, liked -> DownloadPlanner.wanted(sources, liked) }
                .distinctUntilChanged()
                .debounce(DEBOUNCE_MS)
                .collect { reconcileSafely(if (reconciled) "library or setting changed" else "start") }
        }
    }

    /** Stops the manager and every timer (tests; the app's engine lives as long as the process). */
    @MainThread
    fun release() {
        manager.removeListener(listener)
        retryJobs.values.forEach { it.cancel() }
        retryJobs.clear()
        ticker?.cancel()
        if (spaceHeld) DownloadNotification.cancel(context, DownloadNotification.NO_SPACE_ID)
        releaseWakeLock()
        manager.release()
    }

    // --- Downloads ---

    override fun songs(): Flow<List<DownloadedSong>> = modelFlow.map { downloads ->
        downloads.values.mapNotNull { download ->
            val state = DownloadStates.toUi(download.state, download.percentDownloaded) ?: return@mapNotNull null
            val data = dataOf(download.request)
            Triple(data, download, DownloadedSong(data.toSong(), state, bytesOf(download)))
        }.sortedWith(NEWEST_FIRST).map { it.third }
    }.distinctUntilChanged()

    override suspend fun getDownloadedSongs(): List<Song> {
        withTimeoutOrNull(READY_TIMEOUT_MS) { ready.await() }
        val completed = withContext(main) { model.values.filter { it.state == Download.STATE_COMPLETED } }
        return withContext(Dispatchers.IO) {
            completed.filter { caches.isDownloaded(it.request.id) }
                .map { dataOf(it.request) to it }
                .sortedWith(compareByDescending<Pair<DownloadRequestData, Download>> { it.first.keptSince }.thenByDescending { it.second.startTimeMs })
                .map { it.first.toSong() }
        }
    }

    override fun pinnedSongIds(): Flow<Set<String>> = library.pinnedSongIds()

    override suspend fun setSongPinned(song: Song, pinned: Boolean) = library.setSongPinned(song, pinned)

    override fun pinnedPlaylistIds(): Flow<Set<Long>> = library.pinnedPlaylistIds()

    override suspend fun setPlaylistPinned(playlistId: Long, pinned: Boolean) = library.setPlaylistPinned(playlistId, pinned)

    override fun pinnedAlbumIds(): Flow<Set<String>> = library.pinnedAlbumIds()

    override fun pinnedAlbumSongIds(): Flow<Set<String>> =
        library.downloadSources().map { it.pinnedAlbumSongIds }.distinctUntilChanged()

    override suspend fun setAlbumPinned(albumId: String, pinned: Boolean) = library.setAlbumPinned(albumId, pinned)

    override suspend fun retry(videoId: String) {
        ready.await()
        withContext(main) {
            val download = model[videoId]?.takeIf { it.state == Download.STATE_FAILED } ?: return@withContext
            AppLog.i(TAG, "retry requested: $videoId")
            attempts.remove(videoId)
            restart(download.request)
            checkSpace()
            publish()
            ensureService()
        }
    }

    override suspend fun retryFailed() {
        ready.await()
        withContext(main) {
            val failed = model.values.filter { it.state == Download.STATE_FAILED }
            AppLog.i(TAG, "retry requested for ${failed.size} failed download(s)")
            failed.forEach {
                attempts.remove(it.request.id)
                restart(it.request)
            }
            checkSpace()
            publish()
            ensureService()
        }
    }

    override suspend fun removeAll() {
        AppLog.i(TAG, "remove all downloads: unpinning everything, liked songs off")
        library.unpinAll()
        settings.setDownloadLiked(false)
        reconcile("remove all")
    }

    /** Downloads include the kept artwork. */
    override val storage: Flow<StorageUse> = combine(
        caches.downloadCacheBytes,
        artwork?.bytes ?: flowOf(0L),
        caches.playbackCacheBytes,
        settings.cacheLimitBytes,
    ) { downloads, artworkBytes, cache, limit -> StorageUse(downloads + artworkBytes, cache, limit) }.distinctUntilChanged()

    override suspend fun clearCache() = withContext(Dispatchers.IO) { caches.clearPlaybackCache() }

    // --- reconciliation ---

    private suspend fun reconcileSafely(reason: String) {
        try {
            reconcile(reason)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "reconcile ($reason) failed", e)
        }
    }

    /**
     * Makes the phone keep exactly the wanted songs: downloads what is missing (or whose bytes
     * were lost), deletes what nothing wants. Idempotent; serialized.
     */
    suspend fun reconcile(reason: String) = reconcileLock.withLock {
        ready.await()
        val sources = library.getDownloadSources()
        val downloadLiked = settings.downloadLiked.value
        val wanted = DownloadPlanner.wanted(sources, downloadLiked)
        val before = withContext(main) { model.mapValues { DownloadStates.toEntry(it.value.state) } }
        val disk = withContext(Dispatchers.IO) {
            val readable = caches.isDownloadCacheUsable
            val completed = before.filter { it.value == DownloadPlanner.Entry.COMPLETED && it.key in wanted }.keys
            DiskFacts(
                readable = readable,
                missing = if (readable) completed.filterTo(HashSet()) { !caches.isDownloaded(it) } else emptySet(),
                cached = if (readable) caches.downloadCacheVideoIds() else emptySet(),
            )
        }
        val needMetadata = wanted.filter { before[it] == null || before[it] == DownloadPlanner.Entry.REMOVING }
        val songs = if (needMetadata.isEmpty()) emptyMap() else library.getSongs(needMetadata)

        val orphans = withContext(main) {
            val entries = model.mapValues { DownloadStates.toEntry(it.value.state) }
            val plan = DownloadPlanner.plan(wanted, entries, disk.missing, disk.cached, disk.readable)
            val message = "reconcile ($reason): wanted ${wanted.size} (pinned ${sources.pinnedSongIds.size}, " +
                "in pinned playlists ${sources.pinnedPlaylistSongIds.size}, " +
                "in pinned albums ${sources.pinnedAlbumSongIds.size}, liked " +
                (if (downloadLiked) "${sources.likedSongIds.size}" else "off") + "), kept ${entries.count { it.value != DownloadPlanner.Entry.REMOVING }}; " +
                "to download ${plan.add.size}, to delete ${plan.remove.size}, to re-download ${plan.redownload.size}, " +
                "orphaned files ${plan.deleteOrphans.size}" + (if (disk.readable) "" else " (download cache unreadable)")
            if (!plan.isEmpty || !reconciled) AppLog.i(TAG, message) else AppLog.d(TAG, message)
            reconciled = true
            apply(plan, songs)
            plan.deleteOrphans
        }
        if (orphans.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                val present = caches.downloadCacheVideoIds()
                for (id in orphans) {
                    // Re-checked: the song may have been pinned again meanwhile.
                    val stillOrphan = id in present && withContext(main) { id !in model }
                    if (stillOrphan) caches.removeDownload(id)
                }
            }
        }
        keepArtwork(wanted)
    }

    /**
     * Tells [artwork] the thumbnails of [wanted]: the library's and the one recorded with the
     * download (they can differ when the library's copy was updated later; both are kept so the
     * song's cover is found whichever list shows it). Never fails the reconciliation.
     */
    private suspend fun keepArtwork(wanted: Set<String>) {
        val store = artwork ?: return
        try {
            val recorded = withContext(main) { wanted.mapNotNull { id -> model[id]?.let { dataOf(it.request).thumbnailUrl } } }
            val current = library.getSongs(wanted).values.map { it.thumbnailUrl }
            store.keep(current + recorded)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AppLog.e(TAG, "could not work out the artwork to keep", e)
        }
    }

    private class DiskFacts(val readable: Boolean, val missing: Set<String>, val cached: Set<String>)

    @MainThread
    private fun apply(plan: DownloadPlanner.Plan, songs: Map<String, Song>) {
        val now = clock()
        // Hold before adding anything on a phone already short of space, so no transfer starts
        // in the moment before checkSpace() below; it then records the hold or lifts it.
        if (!spaceHeld && (plan.add.isNotEmpty() || plan.redownload.isNotEmpty()) &&
            !FreeSpacePolicy.mayDownload(readFreeBytes(), 0L, holding = false)
        ) {
            manager.pauseDownloads()
        }
        for (id in plan.add) {
            val song = songs[id]
            if (song == null) {
                AppLog.w(TAG, "cannot download $id: its song is not in the library (any more)")
                continue
            }
            val request = DownloadRequest.Builder(id, YouTubeDataSource.uriFor(id))
                .setCustomCacheKey(SongCacheKeys.forVideoId(id))
                .setData(DownloadRequestData.of(song, keptSince = now).encode())
                .build()
            attempts.remove(id)
            manager.addDownload(request)
            model[id] = placeholder(request, Download.STATE_QUEUED)
        }
        for (id in plan.remove) {
            retryJobs.remove(id)?.cancel()
            attempts.remove(id)
            manager.removeDownload(id)
            model[id]?.let { model[id] = placeholder(it.request, Download.STATE_REMOVING) }
        }
        for (id in plan.redownload) {
            val download = model[id] ?: continue
            AppLog.w(TAG, "download of $id is recorded as finished but its file is not complete on disk; downloading it again")
            attempts.remove(id)
            restart(download.request)
        }
        checkSpace()
        publish()
        if (plan.add.isNotEmpty() || plan.remove.isNotEmpty() || plan.redownload.isNotEmpty()) ensureService()
    }

    // --- Media3 events (main thread) ---

    private val listener = object : DownloadManager.Listener {
        override fun onInitialized(downloadManager: DownloadManager) = loadIndex()

        override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
            val id = download.request.id
            val previous = model.put(id, download)
            when (download.state) {
                Download.STATE_COMPLETED -> if (previous?.state != Download.STATE_COMPLETED) onCompleted(download)
                Download.STATE_FAILED -> if (finalException != null) {
                    onFailed(download, RetryPolicy.classify(finalException), RetryPolicy.describe(finalException))
                }
                Download.STATE_DOWNLOADING -> startTicker()
                else -> Unit
            }
            publish()
        }

        override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
            val id = download.request.id
            // A song pinned again while its removal ran is already back in the model as queued.
            if (model[id]?.state == Download.STATE_REMOVING || model[id] === download) model.remove(id)
            retryJobs.remove(id)?.cancel()
            retryDueAt.remove(id)
            attempts.remove(id)
            decoded.remove(id)
            publish()
        }

        override fun onRequirementsStateChanged(downloadManager: DownloadManager, requirements: Requirements, notMetRequirements: Int) {
            if (notMetRequirements == 0) artwork?.retry()
        }

        override fun onWaitingForRequirementsChanged(downloadManager: DownloadManager, waitingForRequirements: Boolean) {
            val waiting = model.values.count { it.state == Download.STATE_QUEUED || it.state == Download.STATE_RESTARTING }
            if (waitingForRequirements) {
                AppLog.i(TAG, "waiting for ${networkName(settings.downloadOnWifiOnly.value)}: $waiting download(s) on hold")
            } else {
                AppLog.i(TAG, "network requirement met; downloads may run")
            }
        }
    }

    @MainThread
    private fun loadIndex() {
        val loaded = try {
            manager.downloadIndex.getDownloads().use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.download) }
            }
        } catch (e: IOException) {
            AppLog.e(TAG, "download index could not be read", e)
            emptyList()
        }
        loaded.forEach { model.putIfAbsent(it.request.id, it) }
        val byState = model.values.groupingBy { it.state }.eachCount()
        val parked = model.values.filter { it.state == Download.STATE_STOPPED && it.stopReason == DownloadStates.STOP_REASON_RETRY_WAIT }
        AppLog.i(
            TAG,
            "download index: ${model.size} song(s): ${byState[Download.STATE_COMPLETED] ?: 0} downloaded, " +
                "${byState[Download.STATE_DOWNLOADING] ?: 0} downloading, " +
                "${(byState[Download.STATE_QUEUED] ?: 0) + (byState[Download.STATE_RESTARTING] ?: 0)} queued, " +
                "${parked.size} waiting to retry, ${byState[Download.STATE_FAILED] ?: 0} failed, " +
                "${byState[Download.STATE_REMOVING] ?: 0} being removed; network: ${networkName(settings.downloadOnWifiOnly.value)}" +
                (if (manager.notMetRequirements != 0) " (not available now)" else ""),
        )
        // Retries that were waiting when the process ended: try them now.
        parked.forEach { manager.setStopReason(it.request.id, Download.STOP_REASON_NONE) }
        checkSpace()
        publish()
        ready.complete(Unit)
        ensureService()
        syncWake()
    }

    @MainThread
    private fun onCompleted(download: Download) {
        val id = download.request.id
        attempts.remove(id)
        scope.launch {
            val (complete, bytes) = withContext(Dispatchers.IO) { caches.isDownloaded(id) to caches.downloadedBytes(id) }
            if (complete) {
                AppLog.i(TAG, "download finished: $id, ${mb(bytes)}")
                return@launch
            }
            withContext(main) {
                val current = model[id]?.takeIf { it.state == Download.STATE_COMPLETED } ?: return@withContext
                onFailed(current, RetryPolicy.Failure.OTHER, "finished, but only ${mb(bytes)} of the file is on disk")
                publish()
            }
        }
    }

    @MainThread
    private fun onFailed(download: Download, failure: RetryPolicy.Failure, detail: String) {
        val id = download.request.id
        if (failure != RetryPolicy.Failure.UNPLAYABLE && !FreeSpacePolicy.mayDownload(readFreeBytes(), 0L, holding = false)) {
            // Most likely the phone filled up: wait for space instead of using up attempts.
            AppLog.w(TAG, "download stopped: $id (${failure.name.lowercase()}: $detail); the phone is short of free space, not counted")
            restart(download.request)
            checkSpace()
            return
        }
        val before = attempts[id] ?: 0
        when (val decision = retryPolicy.decide(failure, before, networkAvailable())) {
            is RetryPolicy.Decision.RetryAfter -> {
                if (decision.counted) attempts[id] = before + 1
                AppLog.w(
                    TAG,
                    "download failed: $id (${failure.name.lowercase()}: $detail); " +
                        (if (decision.counted) "attempt ${before + 1} of ${RetryPolicy.MAX_ATTEMPTS}" else "no network, not counted") +
                        ", next try in ${decision.delayMs / 1000} s",
                )
                retryLater(download.request, decision.delayMs)
            }
            is RetryPolicy.Decision.GiveUp -> {
                attempts.remove(id)
                AppLog.e(TAG, "download failed for good: $id (${failure.name.lowercase()}: $detail); ${decision.why}")
            }
        }
    }

    /** Parks the download as stopped until [delayMs] have passed, then queues it again. */
    @MainThread
    private fun retryLater(request: DownloadRequest, delayMs: Long) {
        val id = request.id
        manager.addDownload(request, DownloadStates.STOP_REASON_RETRY_WAIT)
        model[id] = placeholder(request, Download.STATE_STOPPED, DownloadStates.STOP_REASON_RETRY_WAIT)
        retryJobs.remove(id)?.cancel()
        retryDueAt[id] = clock() + delayMs
        retryJobs[id] = scope.launch(main) {
            delay(delayMs)
            retryJobs.remove(id)
            retryDueAt.remove(id)
            val current = model[id] ?: return@launch
            if (current.state == Download.STATE_STOPPED && current.stopReason == DownloadStates.STOP_REASON_RETRY_WAIT) {
                manager.setStopReason(id, Download.STOP_REASON_NONE)
                ensureService()
            }
        }
    }

    /** Queues [request] again as a fresh download (after a failure, or when its bytes were lost). */
    @MainThread
    private fun restart(request: DownloadRequest) {
        retryJobs.remove(request.id)?.cancel()
        retryDueAt.remove(request.id)
        manager.addDownload(request)
        model[request.id] = placeholder(request, Download.STATE_QUEUED)
    }

    // --- publishing ---

    @MainThread
    private fun publish() {
        val states = HashMap<String, DownloadState>(model.size)
        for ((id, download) in model) DownloadStates.toUi(download.state, download.percentDownloaded)?.let { states[id] = it }
        if (states != statesFlow.value) statesFlow.value = states
        modelFlow.value = HashMap(model)
        syncWake()
    }

    /** While something downloads: publishes its progress every [TICK_MS] and holds a wake lock. */
    @MainThread
    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch(main) {
            try {
                while (model.values.any { it.state == Download.STATE_DOWNLOADING }) {
                    holdWakeLock()
                    delay(TICK_MS)
                    val states = HashMap(statesFlow.value)
                    for ((id, download) in model) {
                        if (download.state == Download.STATE_DOWNLOADING) {
                            DownloadStates.toUi(download.state, download.percentDownloaded)?.let { states[id] = it }
                        }
                    }
                    if (states != statesFlow.value) statesFlow.value = states
                    if (++ticks % SPACE_CHECK_TICKS == 0) checkSpace()
                    ensureService()
                }
            } finally {
                releaseWakeLock()
            }
        }
    }

    private fun holdWakeLock() {
        val lock = wakeLock ?: return
        val now = clock()
        if (lock.isHeld && now - wakeLockRefreshedAt < WAKE_LOCK_REFRESH_MS) return
        try {
            lock.acquire(WAKE_LOCK_TIMEOUT_MS)
            wakeLockRefreshedAt = now
        } catch (e: RuntimeException) {
            AppLog.w(TAG, "wake lock unavailable: ${e.message}")
        }
    }

    private fun releaseWakeLock() {
        val lock = wakeLock ?: return
        if (lock.isHeld) {
            try {
                lock.release()
            } catch (_: RuntimeException) {
                // Timed out meanwhile.
            }
        }
    }

    /**
     * Starts [PlakDownloadService] (foreground) when there is work and it is not running. Android
     * 12+ refuses that from the background; the downloads then run while the process lives, and
     * the start is tried again later (at most once a minute).
     */
    @MainThread
    private fun ensureService() {
        if (PlakDownloadService.isRunning || spaceHeld) return
        if (model.values.none { DownloadStates.needsService(it.state) }) return
        val now = clock()
        if (now - serviceStartRefusedAt < SERVICE_RETRY_MS) return
        try {
            DownloadService.startForeground(context, PlakDownloadService::class.java)
        } catch (e: IllegalStateException) {
            serviceStartRefusedAt = now
            AppLog.w(TAG, "download service cannot start now (${e.javaClass.simpleName}); downloads go on while Plak runs")
        }
    }

    // --- free space ---

    /**
     * Pauses the downloads when the phone is short of free space ([FreeSpacePolicy]) and
     * resumes them when space is back or nothing is left to download.
     */
    @MainThread
    private fun checkSpace() {
        val pending = model.values.filter {
            it.state == Download.STATE_QUEUED || it.state == Download.STATE_DOWNLOADING || it.state == Download.STATE_RESTARTING
        }
        val free = if (pending.isEmpty()) Long.MAX_VALUE else readFreeBytes()
        val needed = FreeSpacePolicy.neededBytes(
            pending.sortedByDescending { it.state == Download.STATE_DOWNLOADING }
                .map { FreeSpacePolicy.Transfer(it.contentLength, it.bytesDownloaded) },
            MAX_PARALLEL,
        )
        if (pending.isEmpty() || FreeSpacePolicy.mayDownload(free, needed, spaceHeld)) {
            if (spaceHeld) {
                spaceHeld = false
                spaceFlow.value = false
                manager.resumeDownloads()
                DownloadNotification.cancel(context, DownloadNotification.NO_SPACE_ID)
                AppLog.i(
                    TAG,
                    if (pending.isEmpty()) "no download waits for free space any more" else "free space is back (${mb(free)} free): ${pending.size} download(s) go on",
                )
                ensureService()
                syncWake()
            } else if (manager.downloadsPaused) {
                manager.resumeDownloads()
            }
        } else if (!spaceHeld) {
            spaceHeld = true
            spaceFlow.value = true
            manager.pauseDownloads()
            AppLog.w(
                TAG,
                "not enough free space: ${mb(free)} free, ${mb(needed)} about to be written, " +
                    "${mb(FreeSpacePolicy.FLOOR_BYTES)} kept free; ${pending.size} download(s) wait",
            )
            DownloadNotification.post(context, DownloadNotification.NO_SPACE_ID, DownloadNotification.buildNoSpace(context, pending.size))
            syncWake()
        }
    }

    /** Free bytes on the download cache's volume; a failed read does not hold the downloads. */
    private fun readFreeBytes(): Long = try {
        freeBytes()
    } catch (e: RuntimeException) {
        AppLog.w(TAG, "free space unknown: ${e.javaClass.simpleName}")
        Long.MAX_VALUE
    }

    // --- waking in the background ---

    /** What is left of the downloads, as [WakePlanner] sees it. */
    @MainThread
    fun wakeWork(): WakePlanner.Work {
        var runnable = 0
        val retries = ArrayList<Long>()
        val now = clock()
        for ((id, download) in model) {
            when {
                download.state == Download.STATE_QUEUED || download.state == Download.STATE_DOWNLOADING ||
                    download.state == Download.STATE_RESTARTING -> runnable++
                download.state == Download.STATE_STOPPED && download.stopReason == DownloadStates.STOP_REASON_RETRY_WAIT ->
                    retries += retryDueAt[id] ?: now
            }
        }
        return WakePlanner.Work(runnable, retries, spaceHeld, PlakDownloadService.isRunning)
    }

    /** Keeps the scheduled wake equal to the plan. Not while the wake job runs: it plans when it ends. */
    @MainThread
    private fun syncWake(notBeforeDelayMs: Long = 0L) {
        val scheduler = wake ?: return
        // Before the index is loaded the model is incomplete; a wake kept from earlier stays.
        if (DownloadWakeJob.isRunning || !ready.isCompleted) return
        val work = wakeWork()
        val now = clock()
        scheduler.update(WakePlanner.plan(work, settings.downloadOnWifiOnly.value, now, now + notBeforeDelayMs), work)
    }

    /** The download service started or stopped. */
    @MainThread
    fun onServiceStateChanged() {
        // Media3 resumes the manager when a process creates its first service.
        if (spaceHeld) manager.pauseDownloads()
        syncWake()
    }

    /** The wake job ended; plans the next wake, no earlier than [notBeforeDelayMs] from now. */
    @MainThread
    fun onWakeJobEnded(notBeforeDelayMs: Long) {
        wake?.jobEnded()
        syncWake(notBeforeDelayMs)
    }

    /**
     * The system started the wake job: waits for the index, then reconciles, which also
     * looks at the free space and hands the kept artwork its list.
     */
    suspend fun onWoken() {
        if (withTimeoutOrNull(WOKEN_READY_TIMEOUT_MS) { ready.await() } == null) {
            AppLog.w(TAG, "woken, but the download index is not ready")
            return
        }
        val work = withContext(main) { wakeWork() }
        AppLog.i(
            TAG,
            "woken: ${work.runnable} to download, ${work.retryDueAtMs.size} waiting to retry" +
                (if (work.waitingForSpace) ", waiting for free space" else "") +
                (if (work.pending == 0) "; nothing to do" else ""),
        )
        reconcileSafely("woken by the system")
    }

    /** Waits up to [timeoutMs] until the kept artwork has nothing left it can do now. */
    suspend fun awaitArtwork(timeoutMs: Long) {
        val idle = artwork?.idle ?: return
        withTimeoutOrNull(timeoutMs) { idle.first { it } }
    }

    // --- helpers ---

    private fun dataOf(request: DownloadRequest): DownloadRequestData {
        val cached = decoded[request.id]
        if (cached != null && cached.first === request.data) return cached.second
        return DownloadRequestData.decode(request.id, request.data).also { decoded[request.id] = request.data to it }
    }

    private fun bytesOf(download: Download): Long =
        if (download.state == Download.STATE_COMPLETED && download.contentLength > 0) download.contentLength
        else download.bytesDownloaded.coerceAtLeast(0L)

    private fun placeholder(request: DownloadRequest, state: Int, stopReason: Int = Download.STOP_REASON_NONE): Download {
        val now = clock()
        return Download(request, state, now, now, C.LENGTH_UNSET.toLong(), stopReason, Download.FAILURE_REASON_NONE)
    }

    /** Whether the default network has validated internet now (as Media3's requirement checks it). */
    private fun networkAvailable(): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return true
        return try {
            val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (_: SecurityException) {
            true
        }
    }

    /**
     * One Media3 download attempt of a song. A new [ProgressiveDownloader] (and with it a new
     * CacheWriter) per attempt, created on the download thread; removal deletes the song's bytes
     * through [AudioCaches.removeDownload].
     */
    private inner class SongDownloader(private val request: DownloadRequest) : Downloader {
        private val videoId = request.id

        @Volatile private var inner: ProgressiveDownloader? = null

        @Volatile private var canceled = false

        override fun download(progressListener: Downloader.ProgressListener?) {
            val item = MediaItem.Builder()
                .setUri(request.uri)
                .setCustomCacheKey(request.customCacheKey ?: SongCacheKeys.forVideoId(videoId))
                .build()
            val downloader = ProgressiveDownloader(item, caches.downloadDataSourceFactory)
            inner = downloader
            if (canceled) return
            val already = caches.downloadedBytes(videoId)
            AppLog.i(TAG, "download started: $videoId" + if (already > 0) " (resuming at ${mb(already)})" else "")
            downloader.download(progressListener)
        }

        override fun cancel() {
            canceled = true
            inner?.cancel()
        }

        override fun remove() = caches.removeDownload(videoId)
    }

    companion object {
        private const val TAG = "downloads"

        /** Parallel transfers; kept low to be gentle with the server. */
        const val MAX_PARALLEL = 2

        /** Library and setting changes within this window are reconciled once. */
        const val DEBOUNCE_MS = 500L

        /** Progress is published at most this often. */
        const val TICK_MS = 500L

        private const val READY_TIMEOUT_MS = 5_000L
        private const val WOKEN_READY_TIMEOUT_MS = 30_000L

        /** The progress ticker looks at the free space every this many ticks. */
        private const val SPACE_CHECK_TICKS = 10
        private const val SERVICE_RETRY_MS = 60_000L
        private const val WAKE_LOCK_TIMEOUT_MS = 10 * 60_000L
        private const val WAKE_LOCK_REFRESH_MS = 60_000L

        private val NEWEST_FIRST = compareByDescending<Triple<DownloadRequestData, Download, DownloadedSong>> { it.first.keptSince }
            .thenByDescending { it.second.startTimeMs }
            .thenBy { it.first.videoId }

        fun requirementsFor(wifiOnly: Boolean) =
            Requirements(if (wifiOnly) Requirements.NETWORK_UNMETERED else Requirements.NETWORK)

        private fun networkName(wifiOnly: Boolean) = if (wifiOnly) "Wi-Fi (unmetered networks) only" else "any network"

        private fun mb(bytes: Long) = String.format(Locale.ROOT, "%.1f MB", bytes / 1_048_576.0)
    }
}
