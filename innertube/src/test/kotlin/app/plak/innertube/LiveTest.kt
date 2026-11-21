package app.plak.innertube

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import java.util.concurrent.TimeUnit

/**
 * Talks to YouTube. Runs only with `./gradlew :innertube:test -Dplak.live=true`;
 * otherwise every test here is skipped.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class LiveTest {
    companion object {
        private val live = System.getProperty("plak.live").toBoolean()
        private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
        private val innerTube = InnerTube(http)
        private lateinit var firstSong: Song

        @BeforeClass
        @JvmStatic
        fun searchOnce() {
            if (!live) return
            firstSong = runBlocking { innerTube.searchSongs("daft punk get lucky") }.first()
        }
    }

    @Test
    fun a_searchReturnsSongs() {
        assumeTrue("live tests disabled", live)
        val songs = runBlocking { innerTube.searchSongs("daft punk get lucky") }
        println("search: ${songs.size} songs; first: $firstSong")
        assertTrue("expected >= 5 songs, got ${songs.size}", songs.size >= 5)
        songs.forEach {
            assertTrue("blank videoId in $it", it.videoId.isNotBlank())
            assertTrue("blank title in $it", it.title.isNotBlank())
            assertTrue("blank artists in $it", it.artists.isNotBlank())
        }
    }

    @Test
    fun b_resolvedStreamServesARange() {
        assumeTrue("live tests disabled", live)
        val stream = runBlocking { innerTube.resolveAudio(firstSong.videoId) }
        println("resolved: ${stream.clientName} itag=${stream.itag} ${stream.mimeType} bitrate=${stream.bitrate} size=${stream.contentLength}")
        val code = get(stream, 0, 65_535).use { it.code }
        assertEquals(206, code)
    }

    @Test
    fun d_radioReturnsSimilarSongsWithPaging() {
        assumeTrue("live tests disabled", live)
        val first = runBlocking { innerTube.radio("J7p4bzqLvCw") }
        println("radio: ${first.songs.size} songs; seed: ${first.songs.first()}")
        assertTrue("expected >= 20 songs, got ${first.songs.size}", first.songs.size >= 20)
        assertEquals("J7p4bzqLvCw", first.songs.first().videoId)
        val token = first.continuation
        assertTrue("no continuation", token != null)
        val second = runBlocking { innerTube.radioContinuation(token!!) }
        println("radio continuation: ${second.songs.size} songs")
        assertTrue("continuation returned no songs", second.songs.isNotEmpty())
        // The server reshuffles the radio between calls, so a continuation page sometimes repeats
        // songs of the first page (about 30 of 49 in 2 of 6 runs on 2026-11-21); callers must
        // drop repeats themselves. It must still bring a fair number of new songs.
        val known = first.songs.map { it.videoId }.toSet()
        val fresh = second.songs.map { it.videoId }.toSet() - known
        println("radio continuation: ${fresh.size} new songs")
        assertTrue("continuation brought only ${fresh.size} new songs", fresh.size >= 10)
    }

    /** Every profile used for playback must serve the whole file, not just its beginning. */
    @Test
    fun c_everyPlaybackProfileServesTheWholeFile() {
        assumeTrue("live tests disabled", live)
        val names = ClientProfile.PLAYBACK.map { it.clientName }
        assertTrue("no playback profiles configured", names.isNotEmpty())
        for (name in names) {
            innerTube.invalidate(firstSong.videoId)
            val stream = runBlocking { innerTube.resolveAudio(firstSong.videoId, exclude = names.toSet() - name) }
            assertEquals(name, stream.clientName)
            downloadAll(stream)
        }
    }

    /** The in-app self-test, including its fixed query and video id, passes against YouTube today. */
    @Test
    fun d_selfTestPasses() {
        assumeTrue("live tests disabled", live)
        val results = runBlocking { innerTube.runSelfTest() }
        results.forEach { println("self-test: ${it.step.title} ${it.outcome} ${it.durationMs} ms — ${it.detail}") }
        assertTrue(results.toString(), results.all { it.outcome == SelfTest.Outcome.PASSED })
    }

    private fun get(stream: AudioStream, start: Long, end: Long) = http.newCall(
        Request.Builder().url(stream.url)
            .header("User-Agent", stream.userAgent)
            .header("Range", "bytes=$start-$end")
            .build(),
    ).execute()

    private fun downloadAll(stream: AudioStream) {
        val started = System.nanoTime()
        var got = 0L
        var requests = 0
        while (got < stream.contentLength) {
            val end = minOf(got + stream.maxRangeBytes, stream.contentLength) - 1
            get(stream, got, end).use { response ->
                assertEquals("range $got-$end", 206, response.code)
                val bytes = response.body.bytes().size
                assertTrue("empty body at $got", bytes > 0)
                got += bytes
            }
            requests++
        }
        val secs = (System.nanoTime() - started) / 1e9
        println(
            "downloaded ${stream.clientName} itag=${stream.itag}: $got/${stream.contentLength} bytes " +
                "in $requests requests of <= ${stream.maxRangeBytes}, %.1fs".format(secs),
        )
        assertEquals(stream.contentLength, got)
    }
}
