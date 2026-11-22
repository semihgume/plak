package app.plak.artwork

import app.plak.diagnostics.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * The artwork of kept (downloaded) songs, stored on the phone so every place shows it sharp
 * without a network: in `files/artwork/`, one file per distinct image at
 * [ArtworkPlanner.STORED_PX], named by [ArtworkPlanner.fileName] (so any size of the same image
 * finds it, and an album's songs share one file).
 *
 * The download engine says which images are wanted ([keep], from the same reconciliation that
 * decides the audio); this class downloads what is missing and deletes what no kept song uses,
 * one image at a time in the background, separately from the audio, so a missing or failed
 * image never holds a song back. A failed image is tried again later ([ArtworkPlanner.retryDelayMs])
 * and whenever [retry] is called (the network requirement became met). Nothing is downloaded
 * while [mayFetch] says no ("download only on Wi-Fi").
 *
 * Readers ([fileFor]) look at an in-memory index, so they may ask from any thread, the main one
 * included. The car's provider, which may run before the app is set up, uses [storedFile].
 */
class OfflineArtwork(
    private val dir: File,
    private val scope: CoroutineScope,
    private val mayFetch: () -> Boolean,
    private val fetch: (String) -> ByteArray,
    private val clock: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val retryDelaysMs: List<Long> = ArtworkPlanner.RETRY_DELAYS_MS,
) {
    /** Names of the complete files on disk. */
    private val present: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Null until the first [keep]: before that nothing is known to be unwanted, so nothing is deleted. */
    @Volatile private var wanted: Map<String, String>? = null

    // Used by the sync loop only.
    private val failures = HashMap<String, Int>()
    private val retryNotBefore = HashMap<String, Long>()
    private var retryJob: Job? = null

    private val triggers = Channel<Unit>(Channel.CONFLATED)
    private val bytesFlow = MutableStateFlow(0L)
    private val idleFlow = MutableStateFlow(false)
    private val requested = AtomicLong()

    /** Bytes of artwork on the phone. */
    val bytes: StateFlow<Long> = bytesFlow.asStateFlow()

    /** True when the pass for the latest request finished with nothing left it could do now (tests). */
    internal val idle: StateFlow<Boolean> = idleFlow.asStateFlow()

    fun start() {
        scope.launch(io) {
            load()
            for (signal in triggers) {
                try {
                    sync()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    AppLog.e(TAG, "artwork pass failed", e)
                }
            }
        }
    }

    /**
     * Keeps the images of [thumbnailUrls] (the kept songs' thumbnails, any size, duplicates and
     * nulls allowed) and no others. Returns at once; the work happens in the background.
     */
    fun keep(thumbnailUrls: Iterable<String?>) {
        wanted = ArtworkPlanner.wanted(thumbnailUrls)
        request()
    }

    /**
     * Runs a pass now, for example because the network requirement is met again. Images that
     * failed still wait for their retry time.
     */
    fun retry() {
        if (wanted == null) return
        request()
    }

    private fun request() {
        synchronized(requested) {
            requested.incrementAndGet()
            idleFlow.value = false
        }
        triggers.trySend(Unit)
    }

    /** The kept file for [url] (any size of the image), or null. Cheap: no disk access. */
    fun fileFor(url: String?): File? {
        if (url == null || present.isEmpty()) return null
        val name = ArtworkPlanner.fileName(url) ?: return null
        return if (name in present) File(dir, name) else null
    }

    private fun load() {
        val files = dir.listFiles().orEmpty()
        for (file in files) {
            when {
                !file.isFile -> Unit
                // Leftovers of a download interrupted by a process death.
                !ArtworkPlanner.isFileName(file.name) -> file.delete()
                file.length() > 0 -> present += file.name
                else -> file.delete()
            }
        }
        updateBytes()
        if (present.isNotEmpty()) AppLog.i(TAG, "kept artwork: ${present.size} image(s), ${bytesFlow.value / 1024} KB")
    }

    private fun sync() {
        val generation = requested.get()
        val want = wanted ?: return
        val plan = ArtworkPlanner.plan(want, present.toSet(), retryNotBefore, clock(), mayFetch())
        for (name in plan.delete) {
            present.remove(name)
            File(dir, name).delete()
            failures.remove(name)
            retryNotBefore.remove(name)
        }
        var stored = 0
        var failed = 0
        for ((name, url) in plan.fetch) {
            if (!mayFetch()) break
            // No longer wanted since the plan was made: the next pass decides.
            if (wanted?.containsKey(name) != true) continue
            try {
                store(name, fetch(url))
                failures.remove(name)
                retryNotBefore.remove(name)
                stored++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val count = (failures[name] ?: 0) + 1
                failures[name] = count
                retryNotBefore[name] = clock() + ArtworkPlanner.retryDelayMs(count, retryDelaysMs)
                failed++
                if (failed == 1) AppLog.w(TAG, "artwork download failed (${e.javaClass.simpleName}: ${e.message}); tried again later")
            }
        }
        // Wanted entries dropped from bookkeeping once nothing wants them.
        failures.keys.retainAll(want.keys)
        retryNotBefore.keys.retainAll(want.keys)
        if (plan.delete.isNotEmpty() || stored > 0 || failed > 0) {
            updateBytes()
            AppLog.i(
                TAG,
                "artwork: kept ${present.size}, downloaded $stored, deleted ${plan.delete.size}" +
                    (if (failed > 0) ", failed $failed" else ""),
            )
        }
        scheduleRetry()
        synchronized(requested) { if (requested.get() == generation) idleFlow.value = true }
    }

    private fun store(name: String, bytes: ByteArray) {
        dir.mkdirs()
        val temp = File.createTempFile(name, ".tmp", dir)
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(File(dir, name))) throw IOException("could not store artwork")
        } finally {
            temp.delete()
        }
        present += name
    }

    private fun scheduleRetry() {
        retryJob?.cancel()
        val want = wanted ?: return
        val next = retryNotBefore.filterKeys { it in want && it !in present }.values.minOrNull() ?: return
        retryJob = scope.launch {
            delay((next - clock()).coerceAtLeast(0L))
            triggers.trySend(Unit)
        }
    }

    private fun updateBytes() {
        bytesFlow.value = present.sumOf { File(dir, it).length() }
    }

    companion object {
        /** Directory under the app's files directory. */
        const val DIR = "artwork"

        private const val TAG = "artwork"

        /** The kept file for [url] in [dir], checked on disk; for callers without an [OfflineArtwork]. */
        fun storedFile(dir: File, url: String?): File? {
            val name = ArtworkPlanner.fileName(url) ?: return null
            return File(dir, name).takeIf { it.length() > 0 }
        }
    }
}
