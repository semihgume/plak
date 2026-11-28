package app.plak.auto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class ArtworkTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val auth = "app.plak.artwork"

    private fun segments(uri: String) = uri.removePrefix("content://$auth/").split('/')

    @Test
    fun youtubeImageUrlsRoundTrip() {
        for (url in listOf(
            "https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg?sqp=-oaymwE&rs=AOn4",
            "https://lh3.googleusercontent.com/abc=w320-h320-l90-rj",
            "https://yt3.ggpht.com/xyz=s320",
            // A generated mix cover from the home page.
            "https://music.youtube.com/image/mixart?r=AbC-123_x",
        )) {
            val uri = ArtworkUris.contentUri(auth, url)!!
            assertTrue(uri.startsWith("content://$auth/img/"))
            assertEquals(url, ArtworkUris.sourceUrl(segments(uri)))
        }
    }

    @Test
    fun otherUrlsAreNotServed() {
        for (url in listOf(
            "http://i.ytimg.com/vi/x/hq.jpg", "https://example.com/a.jpg", "https://ytimg.com.evil.net/a.jpg",
            "https://evil.net/i.ytimg.com/a.jpg", "https://user@i.ytimg.com/a.jpg", "https://i.ytimg.com:8443/a.jpg",
            "file:///data/data/app.plak/files/queue/queue.json", "content://x/y",
            // The HTTP client would connect to evil.net for all of these.
            "https://evil.net#.ytimg.com", "https://evil.net#@i.ytimg.com/a.jpg",
            "https://evil.net\\.ytimg.com/a.jpg", "https://evil.net?.ytimg.com", "https://evil.net/.ytimg.com",
            "https://i.ytimg.com@evil.net/a.jpg", "not a url",
            // The music site serves only its image path, and only on its own host.
            "https://music.youtube.com/watch?v=dQw4w9WgXcQ", "https://music.youtube.com/youtubei/v1/browse",
            "https://music.youtube.com/images/x", "https://evil.music.youtube.com/image/mixart",
            "http://music.youtube.com/image/mixart", "https://music.youtube.com.evil.net/image/mixart",
            // Dot segments are resolved before the path is checked.
            "https://music.youtube.com/image/../watch", "https://music.youtube.com/image/%2e%2e/watch",
            "https://music.youtube.com/image/%2E%2E/youtubei/v1/browse",
        )) {
            assertFalse(url, ArtworkUris.isAllowed(url))
            assertNull(url, ArtworkUris.contentUri(auth, url))
        }
        assertNull(ArtworkUris.contentUri(auth, null))
    }

    @Test
    fun foreignPathsAreRejected() {
        val evil = java.util.Base64.getUrlEncoder().encodeToString("https://example.com/a.jpg".toByteArray())
        assertNull(ArtworkUris.sourceUrl(listOf("img", evil)))
        assertNull(ArtworkUris.sourceUrl(listOf("img", "%%%")))
        assertNull(ArtworkUris.sourceUrl(listOf("other", "x")))
        assertNull(ArtworkUris.sourceUrl(listOf("img")))
    }

    @Test
    fun cacheDownloadsOnceAndServesFromDisk() {
        val fetches = AtomicInteger()
        val cache = ArtworkCache(tmp.root) { fetches.incrementAndGet(); byteArrayOf(1, 2, 3) }
        val a = cache.get("https://i.ytimg.com/a.jpg")
        val b = cache.get("https://i.ytimg.com/a.jpg")
        assertEquals(a, b)
        assertEquals(1, fetches.get())
        assertArrayEquals(byteArrayOf(1, 2, 3), a.readBytes())
    }

    @Test
    fun failedDownloadLeavesNothingBehind() {
        val cache = ArtworkCache(tmp.root) { throw IOException("offline") }
        assertThrows(IOException::class.java) { cache.get("https://i.ytimg.com/a.jpg") }
        assertEquals(0, tmp.root.listFiles()!!.size)
    }

    @Test
    fun cacheStaysWithinItsBudget() {
        val cache = ArtworkCache(tmp.root, maxBytes = 25) { ByteArray(10) }
        val first = cache.get("https://i.ytimg.com/1.jpg")
        first.setLastModified(1_000L)
        cache.get("https://i.ytimg.com/2.jpg").setLastModified(2_000L)
        val third = cache.get("https://i.ytimg.com/3.jpg")
        assertFalse(first.exists())
        assertTrue(third.exists())
        assertEquals(2, tmp.root.listFiles()!!.size)
    }
}
