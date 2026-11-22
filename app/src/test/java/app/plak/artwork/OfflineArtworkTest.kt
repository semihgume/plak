@file:OptIn(UnstableApi::class)

package app.plak.artwork

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.UnstableApi
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.asImage
import coil3.size.Size
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The store on a real directory with a fake network; Robolectric only for the event log. */
@RunWith(RobolectricTestRunner::class)
class OfflineArtworkTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val network = AtomicBoolean(true)
    private val fetches = ConcurrentHashMap<String, AtomicInteger>()
    private val failing = ConcurrentHashMap.newKeySet<String>()
    private lateinit var dir: File

    private val album = "https://lh3.googleusercontent.com/cover=w120-h120-l90-rj"
    private val albumLarge = "https://lh3.googleusercontent.com/cover=w544-h544-l90-rj"
    private val single = "https://lh3.googleusercontent.com/single=w120-h120-l90-rj"

    private fun bytesOf(url: String) = "image:$url".toByteArray()

    private fun fetchCount(url: String) = fetches[ArtworkPlanner.sourceUrl(url)]?.get() ?: 0

    private fun newStore(retryDelaysMs: List<Long> = listOf(100L)): OfflineArtwork {
        dir = File(tmp.root, "artwork")
        return OfflineArtwork(
            dir = dir,
            scope = scope,
            mayFetch = { network.get() },
            fetch = { url ->
                fetches.getOrPut(url) { AtomicInteger() }.incrementAndGet()
                if (url in failing) throw IOException("HTTP 500")
                bytesOf(url)
            },
            retryDelaysMs = retryDelaysMs,
        ).also { it.start() }
    }

    @After
    fun tearDown() = scope.cancel()

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            if (System.currentTimeMillis() > deadline) fail("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun OfflineArtwork.settle() = waitUntil("artwork pass") { idle.value }

    private fun names() = dir.list().orEmpty().toSet()

    @Test
    fun keptImagesAreStoredOncePerImageAndFoundInAnySize() {
        val store = newStore()
        store.keep(listOf(album, albumLarge, single, null))
        store.settle()
        assertEquals(setOf(ArtworkPlanner.fileName(album), ArtworkPlanner.fileName(single)), names())
        assertEquals(1, fetchCount(album))
        val file = store.fileFor("https://lh3.googleusercontent.com/cover=w1080-h1080-l90-rj")
        assertNotNull(file)
        assertArrayEquals(bytesOf(ArtworkPlanner.sourceUrl(album)!!), file!!.readBytes())
        assertEquals(file, store.fileFor(albumLarge))
        assertEquals(file, OfflineArtwork.storedFile(dir, album))
        assertNull(store.fileFor("https://lh3.googleusercontent.com/unknown=w120-h120"))
        assertEquals(names().sumOf { File(dir, it).length() }, store.bytes.value)
    }

    @Test
    fun anImageStaysWhileAnyKeptSongUsesItAndGoesWithTheLast() {
        val store = newStore()
        store.keep(listOf(album, album, single))
        store.settle()
        // One of the album's songs is no longer kept; the other still is.
        store.keep(listOf(album, single))
        store.settle()
        assertNotNull(store.fileFor(album))
        store.keep(listOf(single))
        store.settle()
        assertNull(store.fileFor(album))
        assertEquals(setOf(ArtworkPlanner.fileName(single)), names())
        store.keep(emptyList())
        store.settle()
        assertTrue(names().isEmpty())
        assertEquals(0L, store.bytes.value)
        assertEquals(1, fetchCount(album))
    }

    @Test
    fun nothingIsFetchedWhileTheNetworkRequirementIsNotMet() {
        network.set(false)
        val store = newStore()
        store.keep(listOf(album))
        store.settle()
        assertEquals(0, fetchCount(album))
        assertTrue(names().isEmpty())

        network.set(true)
        store.retry()
        store.settle()
        assertNotNull(store.fileFor(album))
    }

    @Test
    fun aFailedImageIsTriedAgainLater() {
        failing += ArtworkPlanner.sourceUrl(album)!!
        val store = newStore(retryDelaysMs = listOf(200L))
        store.keep(listOf(album, single))
        store.settle()
        assertNull(store.fileFor(album))
        assertNotNull(store.fileFor(single))
        assertEquals(1, fetchCount(album))
        // A pass before the retry time does not try it again.
        store.retry()
        store.settle()
        assertEquals(1, fetchCount(album))

        failing.clear()
        waitUntil("album retried") { store.fileFor(album) != null }
        assertEquals(2, fetchCount(album))
    }

    @Test
    fun atStartExistingFilesAreKnownLeftoversDeletedAndNothingDeletedBeforeTheFirstKeep() {
        val first = newStore()
        first.keep(listOf(album, single))
        first.settle()
        File(dir, "${ArtworkPlanner.fileName(album)}123.tmp").writeText("partial")

        val second = newStore()
        waitUntil("index loaded") { second.fileFor(album) != null }
        assertNotNull(second.fileFor(single))
        assertEquals(setOf(ArtworkPlanner.fileName(album), ArtworkPlanner.fileName(single)), names())
        second.keep(listOf(single))
        second.settle()
        assertEquals(setOf(ArtworkPlanner.fileName(single)), names())
        assertEquals(1, fetchCount(single))
    }

    // --- the readers ---

    /** Records the data of every request it is asked to run; files fail if [failFiles]. */
    private class FakeChain(
        override val request: ImageRequest,
        val seen: MutableList<Any> = mutableListOf(),
        private val failFiles: Boolean,
    ) : Interceptor.Chain {
        override val size: Size = Size.ORIGINAL
        override fun withRequest(request: ImageRequest): Interceptor.Chain = FakeChain(request, seen, failFiles)
        override fun withSize(size: Size): Interceptor.Chain = this
        override suspend fun proceed(): ImageResult {
            seen += request.data
            val image = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).asImage()
            return if (request.data is File && failFiles) ErrorResult(null, request, IOException("gone"))
            else SuccessResult(image, request, DataSource.DISK, null, null, false, false)
        }
    }

    @Test
    fun theImageLoaderReadsKeptImagesFromThePhoneAndFallsBackToTheNetwork() = runBlocking {
        val store = newStore()
        store.keep(listOf(album))
        store.settle()
        val context = RuntimeEnvironment.getApplication()
        val interceptor = OfflineArtworkInterceptor { store }

        val kept = FakeChain(ImageRequest.Builder(context).data(albumLarge).build(), failFiles = false)
        interceptor.intercept(kept)
        assertEquals(listOf<Any>(store.fileFor(album)!!), kept.seen)

        val unreadable = FakeChain(ImageRequest.Builder(context).data(albumLarge).build(), failFiles = true)
        interceptor.intercept(unreadable)
        assertEquals(listOf(store.fileFor(album)!!, albumLarge), unreadable.seen)

        val notKept = FakeChain(ImageRequest.Builder(context).data(single).build(), failFiles = false)
        interceptor.intercept(notKept)
        assertEquals(listOf<Any>(single), notKept.seen)
    }

    private class FakeBitmapLoader(private val failFiles: Boolean) : BitmapLoader {
        val loaded = mutableListOf<Uri>()
        override fun supportsMimeType(mimeType: String) = true
        override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = throw UnsupportedOperationException()
        override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> {
            loaded += uri
            return if (uri.scheme == "file" && failFiles) Futures.immediateFailedFuture(IOException("gone"))
            else Futures.immediateFuture(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))
        }
    }

    @Test
    fun theSessionReadsKeptArtworkFromThePhoneAndFallsBackToTheNetwork() {
        val store = newStore()
        store.keep(listOf(album))
        store.settle()
        val file = Uri.fromFile(store.fileFor(album))

        val delegate = FakeBitmapLoader(failFiles = false)
        OfflineBitmapLoader(store, delegate).loadBitmap(Uri.parse(albumLarge)).get()
        OfflineBitmapLoader(store, delegate).loadBitmap(Uri.parse(single)).get()
        assertEquals(listOf(file, Uri.parse(single)), delegate.loaded)

        val failing = FakeBitmapLoader(failFiles = true)
        assertNotNull(OfflineBitmapLoader(store, failing).loadBitmap(Uri.parse(albumLarge)).get())
        assertEquals(listOf(file, Uri.parse(albumLarge)), failing.loaded)
    }
}
