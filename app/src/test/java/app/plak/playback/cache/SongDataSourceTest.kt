@file:OptIn(UnstableApi::class)

package app.plak.playback.cache

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.cache.CacheWriter
import app.plak.playback.YouTubeDataSource
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class SongDataSourceTest {
    private val t = TestCaches()
    private val net get() = t.network
    private val caches get() = t.caches

    private val id = "dQw4w9WgXcQ"
    private val key = SongCacheKeys.forVideoId(id)
    private val a = record(itag = 251, length = 300_000, loudness = 9.3)
    private val b = record(itag = 251, length = 310_000, loudness = 2.0)

    @After
    fun tearDown() = t.release()

    private fun download(videoId: String = id) {
        val source = caches.downloadDataSourceFactory.createDataSourceForDownloading()
        CacheWriter(source, DataSpec(YouTubeDataSource.uriFor(videoId)), null, null).cache()
    }

    @Test
    fun `a played song is replayed from the playback cache without any network request`() {
        net.files[id] = a
        assertArrayEquals(fileBytes(a.file), readFrom(t.player(), id))
        assertTrue(caches.isAvailableOffline(id))
        assertEquals(a, SongRecords.read(caches.playbackCache.getContentMetadata(key)))

        net.resolves.set(0)
        net.opens.set(0)
        net.offline = true
        assertArrayEquals(fileBytes(a.file), readFrom(t.player(), id))
        assertEquals(0, net.resolves.get())
        assertEquals(0, net.opens.get())
    }

    @Test
    fun `loudness comes with the cached song`() {
        net.files[id] = a
        readFrom(t.player(), id)
        net.offline = true
        // A fresh process would not have it; the cached record brings it back.
        readFrom(t.player(), id)
        assertEquals(9.3, caches.cachedLoudness.value[id]!!, 0.0)
    }

    @Test
    fun `a partly cached song continues from the network at the right offset`() {
        net.files[id] = a
        assertArrayEquals(fileBytes(a.file, 0, 100_000), readFrom(t.player(), id, count = 100_000))
        assertFalse(caches.isAvailableOffline(id))
        net.bytesServed.set(0)
        assertArrayEquals(fileBytes(a.file), readFrom(t.player(), id))
        // Only the missing part came from the network (Media3 may read a little ahead when the first read stopped).
        assertTrue("network served ${net.bytesServed.get()}", net.bytesServed.get() <= 200_000 + 8192)
        assertTrue(caches.isAvailableOffline(id))
    }

    @Test
    fun `seeking into an uncached region and back`() {
        net.files[id] = a
        val player = t.player()
        assertArrayEquals(fileBytes(a.file, 0, 50_000), readFrom(player, id, 0, 50_000))
        assertArrayEquals(fileBytes(a.file, 200_000, 260_000), readFrom(player, id, 200_000, 60_000))
        assertArrayEquals(fileBytes(a.file, 10_000, 300_000), readFrom(player, id, 10_000))
        assertTrue(caches.isAvailableOffline(id))
    }

    @Test
    fun `offline, a partly cached song plays its cached part and then fails like the network`() {
        net.files[id] = a
        readFrom(t.player(), id, count = 100_000)
        net.offline = true
        val player = t.player()
        player.open(spec(id))
        val buffer = ByteArray(8192)
        var got = 0
        val error = assertThrows(HttpDataSourceException::class.java) {
            while (true) {
                val n = player.read(buffer, 0, buffer.size)
                if (n < 0) break
                got += n
            }
        }
        player.close()
        assertTrue("served $got cached bytes", got >= 100_000 - 8192)
        assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, error.reason)
    }

    @Test
    fun `offline with nothing cached fails at open with the network error`() {
        net.files[id] = a
        net.offline = true
        val player = t.player()
        val error = assertThrows(HttpDataSourceException::class.java) { player.open(spec(id)) }
        player.close()
        assertEquals(androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, error.reason)
    }

    @Test
    fun `mismatch at position 0 discards the old file and plays the new one cleanly`() {
        net.files[id] = a
        readFrom(t.player(), id, count = 120_000)
        net.files[id] = b
        val since = lastLogId()
        assertArrayEquals(fileBytes(b.file), readFrom(t.player(), id))
        assertTrue(logged("integrity: discarded $key from the playback cache", since))
        assertEquals(b, SongRecords.read(caches.playbackCache.getContentMetadata(key)))
        assertTrue(caches.isAvailableOffline(id))
        net.offline = true
        assertArrayEquals(fileBytes(b.file), readFrom(t.player(), id))
    }

    @Test
    fun `mismatch when resuming an open read is refused and the next read starts clean`() {
        net.files[id] = a
        val player = t.player()
        readFrom(player, id, 0, 100_000) // this item has now served file a
        net.files[id] = b
        assertThrows(StreamChangedException::class.java) { player.open(spec(id, 150_000)) }
        player.close()
        // Preparing again (a new data source) starts over on b.
        assertArrayEquals(fileBytes(b.file), readFrom(t.player(), id))
        assertEquals(b, SongRecords.read(caches.playbackCache.getContentMetadata(key)))
    }

    @Test
    fun `a file change behind the resolver is caught at the network end before any byte`() {
        net.files[id] = a
        readFrom(t.player(), id, count = 100_000)
        // The open's pre-check is told a; by the time the cached part is read, the network serves b.
        val player = t.player()
        player.open(spec(id))
        val buffer = ByteArray(8192)
        var read = 0
        net.files[id] = b
        assertThrows(StreamChangedException::class.java) {
            while (true) {
                val n = player.read(buffer, 0, buffer.size)
                if (n < 0) break
                read += n
            }
        }
        player.close()
        assertTrue("read $read bytes of a before the change", read <= 100_000 + 8192)
        // The stale entry is gone; a new read starts clean on b.
        assertNull(SongRecords.read(caches.playbackCache.getContentMetadata(key)))
        assertArrayEquals(fileBytes(b.file), readFrom(t.player(), id))
    }

    @Test
    fun `a whole download plays without the network and is reported offline`() {
        net.files[id] = a
        download()
        assertTrue(caches.isDownloaded(id))
        assertTrue(caches.isAvailableOffline(id))
        assertEquals(0L, caches.playbackCacheBytes.value)
        net.offline = true
        assertArrayEquals(fileBytes(a.file), readFrom(t.player(), id))
        assertEquals(a.file.contentLength, caches.downloadCacheBytes.value)
    }

    @Test
    fun `a partial download of another file is skipped by the player and discarded by the download`() {
        net.files[id] = a
        net.failReadAt = 100_000
        assertThrows(HttpDataSourceException::class.java) { download() }
        assertTrue(caches.downloadedBytes(id) in 1..100_000)
        net.files[id] = b
        // The player reads b from the network; the download cache's a is not used.
        assertArrayEquals(fileBytes(b.file), readFrom(t.player(), id))
        // The download notices, drops a and fails once; its retry fetches b whole.
        assertThrows(StreamChangedException::class.java) { download() }
        assertEquals(0L, caches.downloadedBytes(id))
        download()
        assertTrue(caches.isDownloaded(id))
        assertEquals(b, SongRecords.read(caches.downloadCache.getContentMetadata(key)))
        net.offline = true
        assertArrayEquals(fileBytes(b.file), readFrom(t.player(), id))
    }

    @Test
    fun `player and download of the same song at the same time both end up with the right bytes`() {
        val big = record(itag = 251, length = 4_000_000)
        net.files[id] = big
        // A partial download first, so the player reads through the download cache too.
        net.failReadAt = 1_000_000
        assertThrows(HttpDataSourceException::class.java) { download() }
        val pool = Executors.newFixedThreadPool(2)
        val start = CountDownLatch(1)
        val downloading = pool.submit<Unit> { start.await(); download() }
        val playing = pool.submit<ByteArray> { start.await(); readFrom(t.player(), id) }
        start.countDown()
        downloading.get(30, TimeUnit.SECONDS)
        assertArrayEquals(fileBytes(big.file), playing.get(30, TimeUnit.SECONDS))
        pool.shutdown()
        assertTrue(caches.isDownloaded(id))
        net.offline = true
        assertArrayEquals(fileBytes(big.file), readFrom(t.player(), id))
    }

    @Test
    fun `removing a download and clearing the playback cache`() {
        net.files[id] = a
        download()
        readFrom(t.player(), "aaaaaaaaaaa".also { net.files[it] = b })
        assertTrue(caches.playbackCacheBytes.value > 0)
        caches.clearPlaybackCache()
        assertEquals(0L, caches.playbackCacheBytes.value)
        assertTrue(caches.isDownloaded(id))
        caches.removeDownload(id)
        assertFalse(caches.isAvailableOffline(id))
        assertEquals(0L, caches.downloadCacheBytes.value)
    }

    @Test
    fun `a failing cache write never fails playback`() {
        net.files[id] = a
        // Pull the cache directory away: span files cannot be created any more.
        val player = t.player()
        caches.playbackCache // opened
        t.dir.resolve("playback").setWritable(false)
        try {
            t.dir.resolve("playback").listFiles()?.filter { it.isDirectory }?.forEach { it.setWritable(false) }
            val since = lastLogId()
            assertArrayEquals(fileBytes(a.file), readFrom(player, id))
            assertTrue(logged("the song continues uncached", since))
            assertFalse(caches.isAvailableOffline(id))
        } finally {
            t.dir.resolve("playback").setWritable(true)
            t.dir.resolve("playback").listFiles()?.forEach { it.setWritable(true) }
        }
    }
}
