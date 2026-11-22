@file:OptIn(UnstableApi::class)

package app.plak.downloads

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.scheduler.Requirements
import app.plak.artwork.ArtworkPlanner
import app.plak.artwork.OfflineArtwork
import app.plak.innertube.Song
import app.plak.innertube.UnplayableException
import app.plak.library.LibraryRepository
import app.plak.library.PlakDatabase
import app.plak.library.inMemoryDatabase
import app.plak.playback.YouTubeDataSource
import app.plak.playback.cache.TestCaches
import app.plak.playback.cache.fileBytes
import app.plak.playback.cache.readFrom
import app.plak.playback.cache.record
import app.plak.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.io.IOException
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * The engine end to end on the JVM: a real Media3 DownloadManager, real caches on disk, the
 * library in memory and a fake network. The test thread is Android's main thread; it never
 * blocks on the engine, it lets the main looper run until a condition holds.
 */
@RunWith(RobolectricTestRunner::class)
class DownloadEngineTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val t = TestCaches()
    private val net get() = t.network
    private lateinit var db: PlakDatabase
    private lateinit var repo: LibraryRepository
    private lateinit var settings: AppSettings
    private val media3Db = StandaloneDatabaseProvider(context)
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var engine: DownloadEngine
    private val fast = RetryPolicy(delaysMs = listOf(200L, 200L, 200L, 200L), offlineDelayMs = 200L)
    private val freeBytes = AtomicLong(64L * 1024 * 1024 * 1024)
    private val wake = FakeWake()

    private val a = "aaaaaaaaaaa"
    private val b = "bbbbbbbbbbb"
    private val c = "ccccccccccc"
    private val fileA = record(251, 300_000)
    private val fileB = record(140, 120_000)
    private val fileC = record(251, 90_000)

    private fun song(id: String) = Song(id, "Title $id", "Artist", null, "3:00", null)

    @get:Rule
    val tmp = TemporaryFolder()
    private val artworkFetches = ConcurrentHashMap<String, AtomicInteger>()
    private val artworkFailing = ConcurrentHashMap.newKeySet<String>()
    private lateinit var artwork: OfflineArtwork

    @Before
    fun setUp() {
        // A validated network, as Media3's network requirement checks it.
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(capabilities).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        shadowOf(connectivity).setNetworkCapabilities(connectivity.activeNetwork, capabilities)

        db = inMemoryDatabase()
        repo = LibraryRepository(db)
        settings = AppSettings(context).apply {
            setDownloadOnWifiOnly(false)
            setDownloadLiked(false)
        }
        net.files[a] = fileA
        net.files[b] = fileB
        net.files[c] = fileC
        artwork = newArtwork()
        engine = newEngine()
    }

    @After
    fun tearDown() {
        engine.release()
        scope.cancel()
        db.close()
        t.release()
        media3Db.close()
    }

    private fun newEngine() =
        DownloadEngine(
            context, repo, settings, t.caches, media3Db, scope, fast, artwork = artwork,
            freeBytes = { freeBytes.get() }, wake = wake,
        ).also { it.start() }

    private fun newArtwork() = OfflineArtwork(
        dir = File(tmp.root, "artwork"),
        scope = scope,
        mayFetch = { true },
        fetch = { url ->
            artworkFetches.getOrPut(url) { AtomicInteger() }.incrementAndGet()
            if (url in artworkFailing) throw IOException("HTTP 500")
            "image:$url".toByteArray()
        },
        retryDelaysMs = listOf(200L),
    ).also { it.start() }

    /** Runs the main looper (advancing its clock) until [condition] holds. */
    private fun waitUntil(what: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition()) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            if (System.currentTimeMillis() > deadline) fail("timed out waiting for: $what; states ${engine.states.value}")
            Thread.sleep(10)
        }
    }

    /** Runs a suspending call off the main thread while the main looper keeps running. */
    private fun <T> run(block: suspend () -> T): T {
        val result = scope.async { block() }
        waitUntil("call to finish") { result.isCompleted }
        return runBlocking { result.await() }
    }

    private fun status(id: String) = engine.states.value[id]?.status

    private fun downloaded(id: String) = status(id) == DownloadStatus.DOWNLOADED && t.caches.isDownloaded(id)

    @Test
    fun aPinnedSongIsDownloadedAndPlaysWithoutTheNetworkThenUnpinningDeletesIt() {
        run { engine.setSongPinned(song(a), true) }
        waitUntil("a downloaded") { downloaded(a) }
        assertEquals(setOf(a), run { engine.pinnedSongIds().first() })
        val listed = run { engine.songs().first() }
        assertEquals(listOf(a), listed.map { it.song.videoId })
        assertEquals("Title $a", listed.single().song.title)
        assertEquals(fileA.file.contentLength, listed.single().bytes)
        assertEquals(listOf(song(a)), run { engine.getDownloadedSongs() })

        net.offline = true
        assertArrayEquals(fileBytes(fileA.file), readFrom(t.player(), a))
        net.offline = false

        run { engine.setSongPinned(song(a), false) }
        waitUntil("a deleted") { status(a) == null && t.caches.downloadedBytes(a) == 0L && run { engine.songs().first() }.isEmpty() }
        assertFalse(t.caches.isDownloaded(a))
        assertEquals(emptyList<Song>(), run { engine.getDownloadedSongs() })
    }

    @Test
    fun pinnedPlaylistFollowsItsSongsAndDeletingItDeletesThem() {
        val list = run { repo.createPlaylist("Araba") }
        run { repo.addToPlaylist(list, listOf(song(a), song(b))) }
        run { engine.setPlaylistPinned(list, true) }
        waitUntil("playlist downloaded") { downloaded(a) && downloaded(b) }
        assertEquals(setOf(list), run { engine.pinnedPlaylistIds().first() })

        run { repo.addToPlaylist(list, listOf(song(c))) }
        waitUntil("added song downloaded") { downloaded(c) }

        val entryOfC = run { repo.getPlaylist(list)!!.entries.first { it.song.videoId == c }.entryId }
        run { repo.removeFromPlaylist(entryOfC) }
        waitUntil("removed song deleted") { status(c) == null && t.caches.downloadedBytes(c) == 0L }

        run { repo.deletePlaylist(list) }
        waitUntil("everything deleted") { engine.states.value.isEmpty() && t.caches.downloadCacheVideoIds().isEmpty() }
    }

    @Test
    fun likedSongsFollowTheSettingAndRemoveAllEmptiesThePhone() {
        run { repo.setFavorite(song(a), true) }
        run { repo.setFavorite(song(b), true) }
        run { engine.setSongPinned(song(c), true) }
        waitUntil("pinned downloaded") { downloaded(c) }
        assertNull(status(a))

        settings.setDownloadLiked(true)
        waitUntil("liked downloaded") { downloaded(a) && downloaded(b) }

        run { repo.setFavorite(song(a), false) }
        waitUntil("unliked deleted") { status(a) == null && t.caches.downloadedBytes(a) == 0L }

        // A song that is both liked and pinned stays when liked songs are turned off.
        run { repo.setFavorite(song(c), true) }
        settings.setDownloadLiked(false)
        waitUntil("liked-only deleted") { status(b) == null && t.caches.downloadedBytes(b) == 0L }
        assertTrue(downloaded(c))

        settings.setDownloadLiked(true)
        waitUntil("liked again") { downloaded(b) }
        run { engine.removeAll() }
        assertFalse(settings.downloadLiked.value)
        assertEquals(emptySet<String>(), run { engine.pinnedSongIds().first() })
        waitUntil("all removed") { engine.states.value.isEmpty() && t.caches.downloadCacheVideoIds().isEmpty() }
        assertEquals(0L, t.caches.downloadCacheBytes.value)
    }

    @Test
    fun aBrokenTransferIsRetriedAndResumesWhereItStopped() {
        net.failReadAt = 150_000
        run { engine.setSongPinned(song(a), true) }
        waitUntil("a downloaded after a retry") { downloaded(a) }
        assertArrayEquals(fileBytes(fileA.file), readFrom(t.player(), a))
        // Two opens: the first attempt and the resumed one (from byte 150000, not from 0).
        assertEquals(2, net.opens.get())
        assertTrue(net.bytesServed.get() < fileA.file.contentLength + 10_000)
    }

    @Test
    fun aSongTheServerRefusesFailsOnceAndCanBeRetried() {
        net.refusals[b] = HttpDataSourceException(
            "refused", UnplayableException("UNPLAYABLE", "Not available"), DataSpec(YouTubeDataSource.uriFor(b)),
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED, HttpDataSourceException.TYPE_OPEN,
        )
        run { engine.setSongPinned(song(b), true) }
        waitUntil("b failed") { status(b) == DownloadStatus.FAILED }
        val opens = net.opens.get()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(5))
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(DownloadStatus.FAILED, status(b))
        assertEquals(opens, net.opens.get())

        net.refusals.remove(b)
        run { engine.retryFailed() }
        waitUntil("b downloaded after retry") { downloaded(b) }
    }

    @Test
    fun repeatedFailuresGiveUpAfterTheLastAttempt() {
        net.refusals[c] = HttpDataSourceException(
            "server error", DataSpec(YouTubeDataSource.uriFor(c)), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            HttpDataSourceException.TYPE_OPEN,
        )
        run { engine.setSongPinned(song(c), true) }
        waitUntil("c failed for good") { status(c) == DownloadStatus.FAILED }
        net.refusals.remove(c)
        run { engine.retry(c) }
        waitUntil("c downloaded") { downloaded(c) }
    }

    @Test
    fun atStartLostBytesAreDownloadedAgainAndUnownedBytesDeleted() {
        run { engine.setSongPinned(song(a), true) }
        waitUntil("a downloaded") { downloaded(a) }
        engine.release()
        scope.cancel()

        // While the app was not running: a's bytes were lost, and bytes nobody owns appeared.
        t.caches.removeDownload(a)
        CacheWriter(t.caches.downloadDataSourceFactory.createDataSourceForDownloading(), DataSpec(YouTubeDataSource.uriFor(b)), null, null).cache()
        assertTrue(t.caches.isDownloaded(b))

        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        engine = newEngine()
        waitUntil("a downloaded again, b deleted") { downloaded(a) && t.caches.downloadCacheVideoIds() == setOf(a) }
        assertNull(status(b))
    }

    @Test
    fun theWifiSettingBecomesTheNetworkRequirementAtOnce() {
        assertEquals(Requirements.NETWORK, engine.manager.requirements.requirements)
        settings.setDownloadOnWifiOnly(true)
        waitUntil("requirement changed") { engine.manager.requirements.isUnmeteredNetworkRequired }
        settings.setDownloadOnWifiOnly(false)
        waitUntil("requirement back") { engine.manager.requirements.requirements == Requirements.NETWORK }
    }

    @Test
    fun songsAreListedMostRecentlyAddedFirstWithTheirStates() {
        run { engine.setSongPinned(song(a), true) }
        waitUntil("a downloaded") { downloaded(a) }
        Thread.sleep(5)
        run { engine.setSongPinned(song(b), true) }
        waitUntil("b downloaded") { downloaded(b) }
        val listed = run { engine.songs().first() }
        assertEquals(listOf(b, a), listed.map { it.song.videoId })
        assertTrue(listed.all { it.state.status == DownloadStatus.DOWNLOADED })
        assertEquals(listOf(b, a), run { engine.getDownloadedSongs() }.map { it.videoId })
        assertEquals(2, engine.manager.downloadIndex.getDownloads(Download.STATE_COMPLETED).use { it.count })
    }

    @Test
    fun keptSongsKeepTheirArtworkWithoutHoldingTheAudioBack() {
        val cover = "https://lh3.googleusercontent.com/cover=w120-h120-l90-rj"
        val other = "https://lh3.googleusercontent.com/other=w120-h120-l90-rj"
        artworkFailing += ArtworkPlanner.sourceUrl(other)!!
        // Two songs of one album (their thumbnails in different sizes) and one of another.
        run { engine.setSongPinned(song(a).copy(thumbnailUrl = cover), true) }
        run { engine.setSongPinned(song(b).copy(thumbnailUrl = cover.replace("w120-h120", "w60-h60")), true) }
        run { engine.setSongPinned(song(c).copy(thumbnailUrl = other), true) }
        waitUntil("songs and the album cover kept") { downloaded(a) && downloaded(b) && downloaded(c) && artwork.fileFor(cover) != null }
        assertEquals(1, artworkFetches[ArtworkPlanner.sourceUrl(cover)]?.get())
        waitUntil("storage counts the artwork") {
            run { engine.storage.first() }.downloadBytes == t.caches.downloadCacheBytes.value + artwork.bytes.value &&
                artwork.bytes.value > 0
        }

        // The failed cover is tried again later.
        artworkFailing.clear()
        waitUntil("other cover retried") { artwork.fileFor(other) != null }

        // The album cover stays while one of its songs is kept.
        run { engine.setSongPinned(song(a), false) }
        run { engine.setSongPinned(song(c), false) }
        waitUntil("c's cover deleted") { artwork.fileFor(other) == null && status(a) == null && status(c) == null }
        assertTrue(artwork.fileFor(cover)!!.exists())

        run { engine.removeAll() }
        waitUntil("all removed") {
            engine.states.value.isEmpty() && artwork.fileFor(cover) == null && File(tmp.root, "artwork").list().orEmpty().isEmpty()
        }
        assertEquals(0L, artwork.bytes.value)
    }

    @Test
    fun aWakeIsScheduledWhileSongsAreLeftAndCancelledWhenDone() {
        run { engine.setSongPinned(song(a), true) }
        waitUntil("a downloaded, wake cancelled") { downloaded(a) && wake.current == null }
        val first = wake.history.first()!!
        assertFalse(first.unmetered)
        assertFalse(first.storageNotLow)
        assertNull(wake.history.last())
    }

    @Test
    fun aFullPhoneHoldsDownloadsWithoutFailingThemUntilSpaceIsBack() {
        freeBytes.set(FreeSpacePolicy.FLOOR_BYTES - 1)
        run { engine.setSongPinned(song(a), true) }
        waitUntil("held for space") { engine.waitingForSpace.value && status(a) == DownloadStatus.QUEUED }
        assertTrue(engine.manager.downloadsPaused)
        waitUntil("wake waits for storage") { wake.current?.storageNotLow == true }
        settings.setDownloadOnWifiOnly(true)
        waitUntil("wake needs Wi-Fi") { wake.current?.unmetered == true }
        settings.setDownloadOnWifiOnly(false)
        waitUntil("wake needs any network") { wake.current?.unmetered == false }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        Thread.sleep(300)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(DownloadStatus.QUEUED, status(a))
        assertEquals(0, net.opens.get())

        // Just above the floor is not enough to start again after a hold.
        freeBytes.set(FreeSpacePolicy.FLOOR_BYTES + 1)
        run { engine.onWoken() }
        assertTrue(engine.waitingForSpace.value)

        freeBytes.set(FreeSpacePolicy.FLOOR_BYTES + FreeSpacePolicy.RESUME_MARGIN_BYTES)
        run { engine.onWoken() }
        waitUntil("a downloaded once space is back") { downloaded(a) && !engine.waitingForSpace.value }
        waitUntil("nothing left to wake for") { wake.current == null }
    }
}

/** Records the wakes the engine plans, as the real scheduler would keep them. */
private class FakeWake : WakeScheduler {
    @Volatile var current: WakePlanner.Wake? = null
    val history = mutableListOf<WakePlanner.Wake?>()

    override fun update(wanted: WakePlanner.Wake?, work: WakePlanner.Work) {
        if (!WakePlanner.needsReschedule(current, wanted)) return
        current = wanted
        history += wanted
    }

    override fun jobEnded() {
        current = null
    }
}
