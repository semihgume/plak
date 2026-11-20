package app.plak.innertube

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class StreamResolverTest {

    private fun format(
        itag: Int,
        mime: String,
        bitrate: Int,
        url: String? = "https://cdn.example/$itag",
        length: String? = "1000",
        cipher: String? = null,
    ) = PlayerResponse.Format(
        itag = itag, url = url, mimeType = mime, bitrate = bitrate,
        contentLength = length, approxDurationMs = "60000", signatureCipher = cipher,
    )

    private val opus = "audio/webm; codecs=\"opus\""
    private val aac = "audio/mp4; codecs=\"mp4a.40.2\""

    private fun ok(vararg formats: PlayerResponse.Format, expires: String? = "21540") = PlayerResponse(
        PlayerResponse.PlayabilityStatus("OK"),
        PlayerResponse.StreamingData(expires, formats.toList()),
    )

    private fun unplayable(reason: String) = PlayerResponse(PlayerResponse.PlayabilityStatus("UNPLAYABLE", reason))

    /** Fake player endpoint; answers per profile name and counts calls. */
    private class FakePlayer(val answers: Map<String, () -> PlayerResponse>) : PlayerApi {
        val calls = AtomicInteger()
        val gate = CompletableDeferred<Unit>().apply { complete(Unit) }
        var waitOn: CompletableDeferred<Unit> = gate
        override suspend fun player(videoId: String, profile: ClientProfile): PlayerResponse {
            calls.incrementAndGet()
            waitOn.await()
            val answer = answers[profile.clientName] ?: throw NetworkException("no route")
            return answer()
        }
    }

    private val acceptAll = StreamVerifier { _, _ -> }

    private fun resolver(player: PlayerApi, verifier: StreamVerifier = acceptAll, clock: () -> Long = { 0L }) =
        StreamResolver(
            player, verifier,
            // Two profiles so the fallback logic is exercised regardless of the production list.
            profiles = listOf(ClientProfile.VISIONOS, ClientProfile.ANDROID_VR),
            clock = clock, workContext = Dispatchers.Unconfined,
        )

    // --- format selection ------------------------------------------------------------------

    @Test
    fun `prefers highest bitrate opus over aac`() {
        val chosen = StreamResolver.selectFormat(
            listOf(format(140, aac, 130_000), format(249, opus, 50_000), format(251, opus, 136_000), format(139, aac, 50_000)),
        )
        assertEquals(251, chosen?.itag)
    }

    @Test
    fun `falls back to highest bitrate aac when no usable opus`() {
        val chosen = StreamResolver.selectFormat(
            listOf(
                format(251, opus, 136_000, url = null, cipher = "s=abc"),
                format(139, aac, 50_000),
                format(140, aac, 130_000),
                format(328, "audio/mp4; codecs=\"ec-3\"", 384_000),
            ),
        )
        assertEquals(140, chosen?.itag)
    }

    @Test
    fun `ignores video formats and formats without size`() {
        assertNull(
            StreamResolver.selectFormat(
                listOf(format(137, "video/mp4; codecs=\"avc1\"", 4_000_000), format(251, opus, 136_000, length = null)),
            ),
        )
    }

    // --- resolution and fallback ----------------------------------------------------------

    @Test
    fun `first profile success yields its stream and limits`() = runTest {
        val player = FakePlayer(mapOf("VISIONOS" to { ok(format(251, opus, 136_000), format(140, aac, 130_000)) }))
        val stream = resolver(player, clock = { 1_000L }).resolve("vid")
        assertEquals("VISIONOS", stream.clientName)
        assertEquals(251, stream.itag)
        assertEquals(1000L, stream.contentLength)
        assertEquals(60_000L, stream.durationMs)
        assertEquals(1024L * 1024, stream.maxRangeBytes)
        assertEquals(1_000L + 21_540_000L, stream.expiresAtEpochMs)
        assertEquals(ClientProfile.VISIONOS.userAgent, stream.userAgent)
    }

    @Test
    fun `falls back to android vr when visionos is unplayable`() = runTest {
        val player = FakePlayer(
            mapOf("VISIONOS" to { unplayable("nope") }, "ANDROID_VR" to { ok(format(251, opus, 1)) }),
        )
        val stream = resolver(player).resolve("vid")
        assertEquals("ANDROID_VR", stream.clientName)
        assertEquals(512L * 1024, stream.maxRangeBytes)
    }

    @Test
    fun `falls back when the ranged check fails`() = runTest {
        val player = FakePlayer(
            mapOf("VISIONOS" to { ok(format(251, opus, 1, url = "https://bad")) }, "ANDROID_VR" to { ok(format(251, opus, 1)) }),
        )
        val verifier = StreamVerifier { url, _ -> if (url == "https://bad") throw NetworkException("403", httpCode = 403) }
        assertEquals("ANDROID_VR", resolver(player, verifier).resolve("vid").clientName)
    }

    @Test
    fun `exclude skips a profile`() = runTest {
        val player = FakePlayer(mapOf("VISIONOS" to { ok(format(251, opus, 1)) }, "ANDROID_VR" to { ok(format(251, opus, 1)) }))
        assertEquals("ANDROID_VR", resolver(player).resolve("vid", exclude = setOf("VISIONOS")).clientName)
        assertEquals(1, player.calls.get())
    }

    @Test
    fun `all profiles unplayable reports the playability status`() = runTest {
        val player = FakePlayer(mapOf("VISIONOS" to { unplayable("a") }, "ANDROID_VR" to { unplayable("b") }))
        try {
            resolver(player).resolve("vid")
            fail("expected UnplayableException")
        } catch (e: UnplayableException) {
            assertEquals("UNPLAYABLE", e.status)
            assertEquals("a", e.reason)
            assertEquals(1, e.suppressed.size)
        }
    }

    @Test
    fun `mixed failures report every attempt`() = runTest {
        val player = FakePlayer(
            mapOf("VISIONOS" to { unplayable("a") }, "ANDROID_VR" to { ok(format(251, opus, 1, url = null, cipher = "s=x")) }),
        )
        try {
            resolver(player).resolve("vid")
            fail("expected NoStreamException")
        } catch (e: NoStreamException) {
            assertEquals(listOf("VISIONOS", "ANDROID_VR"), e.attempts.map { it.clientName })
            assertTrue(e.attempts[1].reason, e.attempts[1].reason.contains("1 ciphered"))
        }
    }

    @Test
    fun `excluding every profile fails without requests`() = runTest {
        val player = FakePlayer(emptyMap())
        try {
            resolver(player).resolve("vid", exclude = setOf("VISIONOS", "ANDROID_VR"))
            fail("expected NoStreamException")
        } catch (e: NoStreamException) {
            assertTrue(e.attempts.isEmpty())
        }
        assertEquals(0, player.calls.get())
    }

    // --- cache --------------------------------------------------------------------------

    @Test
    fun `cached until sixty seconds before expiry`() = runTest {
        var now = 0L
        val player = FakePlayer(mapOf("VISIONOS" to { ok(format(251, opus, 1), expires = "600") }))
        val resolver = resolver(player, clock = { now })
        val first = resolver.resolve("vid")
        now = 600_000L - 60_000L - 1
        assertSame(first, resolver.resolve("vid"))
        assertEquals(1, player.calls.get())
        now = 600_000L - 60_000L
        resolver.resolve("vid")
        assertEquals(2, player.calls.get())
    }

    @Test
    fun `invalidate drops the cache entry`() = runTest {
        val player = FakePlayer(mapOf("VISIONOS" to { ok(format(251, opus, 1)) }))
        val resolver = resolver(player)
        resolver.resolve("vid")
        resolver.invalidate("vid")
        resolver.resolve("vid")
        assertEquals(2, player.calls.get())
    }

    @Test
    fun `cached stream of an excluded profile is not reused`() = runTest {
        val player = FakePlayer(mapOf("VISIONOS" to { ok(format(251, opus, 1)) }, "ANDROID_VR" to { ok(format(251, opus, 1)) }))
        val resolver = resolver(player)
        assertEquals("VISIONOS", resolver.resolve("vid").clientName)
        assertEquals("ANDROID_VR", resolver.resolve("vid", setOf("VISIONOS")).clientName)
        // The fallback result now is the cached entry.
        assertEquals("ANDROID_VR", resolver.resolve("vid").clientName)
        assertEquals(2, player.calls.get())
    }

    @Test
    fun `failures are not cached`() = runTest {
        var failing = true
        val player = FakePlayer(
            mapOf("VISIONOS" to { if (failing) unplayable("x") else ok(format(251, opus, 1)) }, "ANDROID_VR" to { unplayable("y") }),
        )
        val resolver = resolver(player)
        try { resolver.resolve("vid"); fail("expected failure") } catch (_: UnplayableException) {}
        failing = false
        assertEquals("VISIONOS", resolver.resolve("vid").clientName)
    }

    @Test
    fun `concurrent calls share one player request`() = runBlocking {
        val player = FakePlayer(mapOf("VISIONOS" to { ok(format(251, opus, 1)) }))
        val gate = CompletableDeferred<Unit>()
        player.waitOn = gate
        val resolver = StreamResolver(player, acceptAll, clock = { 0L }, workContext = Dispatchers.Default)
        val results = (1..8).map { async(Dispatchers.Default) { resolver.resolve("vid") } }
        // Give every caller time to reach the resolver while the fake player is still blocked.
        delay(300)
        gate.complete(Unit)
        val streams = results.awaitAll()
        assertEquals(1, player.calls.get())
        assertTrue(streams.all { it === streams.first() })
    }
}
