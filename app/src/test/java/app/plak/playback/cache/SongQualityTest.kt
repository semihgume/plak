@file:OptIn(UnstableApi::class)

package app.plak.playback.cache

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.DefaultContentMetadata
import app.plak.innertube.AudioQuality.HIGH
import app.plak.innertube.AudioQuality.LOW
import app.plak.playback.YouTubeDataSource
import app.plak.settings.AudioQualitySettings
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The audio quality setting against the caches: [QualityPlanner]'s rules on real reads. */
@RunWith(RobolectricTestRunner::class)
class SongQualityTest {
    private val t = TestCaches()
    private val net get() = t.network
    private val caches get() = t.caches

    private val id = "dQw4w9WgXcQ"
    private val key = SongCacheKeys.forVideoId(id)
    private val high = record(itag = 251, length = 300_000, loudness = 0.98)
    private val low = record(itag = 250, length = 150_000, loudness = 0.98)

    private val split = AudioQualitySettings(wifi = HIGH, mobile = LOW)

    @Before
    fun serveBoth() {
        net.files[id] = high
        net.lowFiles[id] = low
    }

    @After
    fun tearDown() = t.release()

    private fun stored(): SongRecord? = SongRecords.read(caches.playbackCache.getContentMetadata(key))

    @Test
    fun `with the default setting every request is high, on mobile data too`() {
        t.metered = true
        assertArrayEquals(fileBytes(high.file), readFrom(t.player(), id))
        assertEquals(listOf(HIGH), net.resolvedQualities)
        assertTrue(net.openedQualities.all { it == HIGH })
        assertEquals(high, stored())
    }

    @Test
    fun `on mobile data a new song plays and caches the low file, on wifi the high one`() {
        t.quality.value = split
        t.metered = true
        assertArrayEquals(fileBytes(low.file), readFrom(t.player(), id))
        assertEquals(low, stored())
        assertEquals(listOf(LOW), net.resolvedQualities)
        assertTrue(net.openedQualities.all { it == LOW })

        val other = "J7p4bzqLvCw"
        net.files[other] = record(251, 200_000)
        net.lowFiles[other] = record(249, 80_000)
        t.metered = false
        assertArrayEquals(fileBytes(net.files.getValue(other).file), readFrom(t.player(), other))
    }

    @Test
    fun `a song wholly on disk plays without any request whatever the setting and the network`() {
        readFrom(t.player(), id) // high, complete
        val lowSong = "J7p4bzqLvCw"
        net.files[lowSong] = record(251, 200_000)
        net.lowFiles[lowSong] = record(249, 80_000)
        t.quality.value = split
        t.metered = true
        readFrom(t.player(), lowSong) // low, complete
        net.resolves.set(0)
        net.opens.set(0)
        for (settings in listOf(AudioQualitySettings.DEFAULT, split, AudioQualitySettings(LOW, LOW), AudioQualitySettings(LOW, HIGH))) {
            for (metered in listOf(false, true)) {
                t.quality.value = settings
                t.metered = metered
                assertArrayEquals(fileBytes(high.file), readFrom(t.player(), id))
                assertArrayEquals(fileBytes(net.lowFiles.getValue(lowSong).file), readFrom(t.player(), lowSong))
            }
        }
        assertEquals(0, net.resolves.get())
        assertEquals(0, net.opens.get())
    }

    @Test
    fun `a read that started high stays high when the phone moves to mobile data`() {
        t.quality.value = split
        val player = t.player()
        assertArrayEquals(fileBytes(high.file, 0, 50_000), readFrom(player, id, 0, 50_000))
        t.metered = true
        // A seek: the same item opens again. Without its own quality it would ask for low and be refused.
        assertArrayEquals(fileBytes(high.file, 200_000, 250_000), readFrom(player, id, 200_000, 50_000))
        assertArrayEquals(fileBytes(high.file, 50_000, 300_000), readFrom(player, id, 50_000))
        assertTrue(net.resolvedQualities.all { it == HIGH })
        assertTrue(net.openedQualities.all { it == HIGH })
        assertEquals(high, stored())
    }

    @Test
    fun `a little high on disk gives way to low on mobile data, and low then stays on wifi`() {
        t.quality.value = split
        readFrom(t.player(), id, count = 50_000)
        assertEquals(high, stored())

        t.metered = true
        val since = lastLogId()
        assertArrayEquals(fileBytes(low.file, 0, 30_000), readFrom(t.player(), id, count = 30_000))
        assertTrue(logged("integrity: discarded $key from the playback cache", since))
        assertEquals(low, stored())

        t.metered = false
        val back = lastLogId()
        assertArrayEquals(fileBytes(low.file), readFrom(t.player(), id))
        assertFalse(logged("discarded", back))
        assertEquals(LOW, net.resolvedQualities.last())
        assertEquals(low, stored())
        assertTrue(caches.isAvailableOffline(id))
    }

    @Test
    fun `a high file at least half on disk is finished on mobile data`() {
        t.quality.value = split
        readFrom(t.player(), id, count = 160_000)
        t.metered = true
        val since = lastLogId()
        assertArrayEquals(fileBytes(high.file), readFrom(t.player(), id))
        assertFalse(logged("discarded", since))
        assertTrue(net.resolvedQualities.all { it == HIGH })
        assertEquals(high, stored())
        assertTrue(caches.isAvailableOffline(id))
    }

    @Test
    fun `the same quality on both networks replaces a file in the other quality`() {
        readFrom(t.player(), id, count = 200_000)
        t.quality.value = AudioQualitySettings(LOW, LOW)
        val since = lastLogId()
        assertArrayEquals(fileBytes(low.file), readFrom(t.player(), id))
        assertTrue(logged("integrity: discarded $key from the playback cache", since))
        assertEquals(low, stored())
    }

    @Test
    fun `downloads are high even where the player would ask for low`() {
        t.quality.value = AudioQualitySettings(LOW, LOW)
        t.metered = true
        val source = caches.downloadDataSourceFactory.createDataSourceForDownloading()
        CacheWriter(source, DataSpec(YouTubeDataSource.uriFor(id)), null, null).cache()
        assertTrue(caches.isDownloaded(id))
        assertEquals(high, SongRecords.read(caches.downloadCache.getContentMetadata(key)))
        assertTrue(net.openedQualities.isNotEmpty() && net.openedQualities.all { it == HIGH })
        // And it plays from the download, whatever the setting.
        net.resolves.set(0)
        assertArrayEquals(fileBytes(high.file), readFrom(t.player(), id))
        assertEquals(0, net.resolves.get())
    }

    /**
     * The on-disk form of a record is the same in either quality and the same as before the
     * setting existed (the keys below are what earlier versions wrote), so songs cached before
     * the update are read exactly as before.
     */
    @Test
    fun `records keep their on-disk form`() {
        fun raw(): Map<String, ByteArray> =
            (caches.playbackCache.getContentMetadata(key) as DefaultContentMetadata).entrySet().associate { it.key to it.value }
        val keys = setOf("custom_plak_itag", "custom_plak_length", "custom_plak_loudness", ContentMetadata.KEY_CONTENT_LENGTH)

        readFrom(t.player(), id)
        val metadata = caches.playbackCache.getContentMetadata(key)
        assertEquals(keys, raw().keys)
        assertEquals(251L, metadata.get("custom_plak_itag", -1L))
        assertEquals(300_000L, metadata.get("custom_plak_length", -1L))
        assertEquals("0.98", metadata.get("custom_plak_loudness", null as String?))
        assertEquals(300_000L, ContentMetadata.getContentLength(metadata))

        caches.clearPlaybackCache()
        t.quality.value = split
        t.metered = true
        readFrom(t.player(), id)
        assertEquals(keys, raw().keys)
        assertEquals(250L, caches.playbackCache.getContentMetadata(key).get("custom_plak_itag", -1L))
    }
}
