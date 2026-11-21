package app.plak.playback.cache

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SongCacheEvictorTest {
    private val t = TestCaches(limitBytes = 1_000_000)
    private val ids = listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc", "ddddddddddd")

    @After
    fun tearDown() = t.release()

    private fun play(id: String, length: Long = 300_000) {
        t.network.files[id] = record(251, length)
        readFrom(t.player(), id)
    }

    @Test
    fun `least recently used songs are evicted as a whole to stay under the limit`() {
        ids.forEach { play(it) } // 4 x 300 kB into a 1 MB cache
        assertTrue(t.caches.playbackCacheBytes.value <= 1_000_000)
        assertFalse("the oldest song goes first", t.caches.isAvailableOffline(ids[0]))
        assertEquals(0L, t.caches.playbackCache.getCachedBytes(SongCacheKeys.forVideoId(ids[0]), 0, Long.MAX_VALUE))
        ids.drop(1).forEach { assertTrue(it, t.caches.isAvailableOffline(it)) }
    }

    @Test
    fun `a replayed song counts as recently used`() {
        ids.take(3).forEach { play(it) }
        readFrom(t.player(), ids[0]) // touches the first song
        play(ids[3])
        assertTrue(t.caches.isAvailableOffline(ids[0]))
        assertFalse(t.caches.isAvailableOffline(ids[1]))
    }

    @Test
    fun `lowering the limit evicts at once, without a restart`() = runBlocking {
        t.caches.start()
        ids.take(3).forEach { play(it) }
        assertEquals(900_000L, t.caches.playbackCacheBytes.value)
        t.limit.value = 500_000
        withTimeout(5_000) { t.caches.playbackCacheBytes.first { it <= 500_000 } }
        assertTrue(t.caches.isAvailableOffline(ids[2]))
        assertFalse(t.caches.isAvailableOffline(ids[0]))
        // Raising it again keeps what is there. The new limit applies in the background; wait for it.
        val since = lastLogId()
        t.limit.value = 2_000_000
        withTimeout(5_000) { while (!logged("playback cache limit: 1.9 MB", since)) delay(10) }
        play(ids[3])
        assertTrue(t.caches.isAvailableOffline(ids[2]) && t.caches.isAvailableOffline(ids[3]))
    }

    @Test
    fun `a limit lowered while the app was not running applies when the cache opens`() {
        ids.take(3).forEach { play(it) }
        t.release(keepFiles = true)
        val reopened = TestCaches(network = t.network, limitBytes = 500_000, dir = t.dir)
        try {
            assertTrue(reopened.caches.playbackCacheBytes.value <= 500_000)
            assertTrue("the most recent song stays", reopened.caches.isAvailableOffline(ids[2]))
            assertFalse(reopened.caches.isAvailableOffline(ids[0]))
            assertArrayEquals(fileBytes(AudioFileId(251, 300_000)), readFrom(reopened.player(), ids[2]))
        } finally {
            reopened.release()
        }
    }

    @Test
    fun `a song larger than the whole limit still plays`() {
        t.network.files["eeeeeeeeeee"] = record(251, 1_500_000)
        assertArrayEquals(fileBytes(AudioFileId(251, 1_500_000)), readFrom(t.player(), "eeeeeeeeeee"))
        assertTrue(t.caches.playbackCacheBytes.value <= 1_000_000)
    }
}
