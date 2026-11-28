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
        loudness: Double? = null,
    ) = PlayerResponse.Format(
        itag = itag, url = url, mimeType = mime, bitrate = bitrate,
        contentLength = length, approxDurationMs = "60000", signatureCipher = cipher,
        loudnessDb = loudness,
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

    // --- quality --------------------------------------------------------------------------

    private val heAac = "audio/mp4; codecs=\"mp4a.40.5\""

    /** The five audio formats every song offered on 2026-11-22 (dQw4w9WgXcQ's bitrates). */
    private fun measured(vararg without: Int) = listOf(
        format(251, opus, 136_544), format(140, aac, 130_677), format(250, opus, 65_508),
        format(139, heAac, 50_152), format(249, opus, 49_496),
    ).filter { it.itag !in without }

    @Test
    fun `high picks what it always picked from the measured formats`() {
        assertEquals(251, StreamResolver.selectFormat(measured())?.itag)
        assertEquals(251, StreamResolver.selectFormat(measured(), AudioQuality.HIGH)?.itag)
        assertEquals(140, StreamResolver.selectFormat(measured(251, 250, 249))?.itag)
    }

    @Test
    fun `low steps down 250, 249, 139, then whatever high picks`() {
        fun low(vararg without: Int) = StreamResolver.selectFormat(measured(*without), AudioQuality.LOW)?.itag
        assertEquals(250, low())
        assertEquals(249, low(250))
        // 139's peak bitrate is above 249's here; the rank decides, not the bitrate.
        assertEquals(139, low(250, 249))
        assertEquals(251, low(250, 249, 139))
        assertEquals(140, low(251, 250, 249, 139))
    }

    @Test
    fun `low skips unusable low formats and checks their codec`() {
        val chosen = StreamResolver.selectFormat(
            listOf(
                format(251, opus, 136_000),
                format(250, opus, 65_000, url = null, cipher = "s=abc"),
                format(249, opus, 50_000, length = null),
                // An itag in the wrong container is not the format the rank means.
                format(139, opus, 49_000),
            ),
            AudioQuality.LOW,
        )
        assertEquals(251, chosen?.itag)
    }

    @Test
    fun `quality of an itag`() {
        assertEquals(listOf(250, 249, 139).map { AudioQuality.LOW }, listOf(250, 249, 139).map(AudioQuality::of))
        assertEquals(listOf(251, 140, 141, 0).map { AudioQuality.HIGH }, listOf(251, 140, 141, 0).map(AudioQuality::of))
        // Asking again with the quality of a pick finds the same pick.
        for (without in listOf(intArrayOf(), intArrayOf(250), intArrayOf(250, 249), intArrayOf(250, 249, 139), intArrayOf(251, 250, 249, 139))) {
            val formats = measured(*without)
            for (q in AudioQuality.entries) {
                val pick = StreamResolver.selectFormat(formats, q)!!
                assertSame(pick, StreamResolver.selectFormat(formats, AudioQuality.of(pick.itag)))
            }
        }
    }

    @Test
    fun `resolves each quality to its own file and caches them apart`() = runTest {
        val player = FakePlayer(mapOf("VISIONOS" to { ok(*measured().toTypedArray()) }))
        val resolver = resolver(player)
        val high = resolver.resolve("vid")
        val low = resolver.resolve("vid", quality = AudioQuality.LOW)
        assertEquals(251, high.itag)
        assertEquals(250, low.itag)
        assertEquals(2, player.calls.get())
        // Each quality now answers from the cache with its own stream, in either order.
        assertSame(low, resolver.resolve("vid", quality = AudioQuality.LOW))
        assertSame(high, resolver.resolve("vid", quality = AudioQuality.HIGH))
        assertSame(high, resolver.resolve("vid"))
        assertEquals(2, player.calls.get())
    }

    @Test
    fun `a cached low stream is not handed to a high request`() = runTest {
        val player = FakePlayer(mapOf("VISIONOS" to { ok(*measured().toTypedArray()) }))
        val resolver = resolver(player)
        assertEquals(250, resolver.resolve("vid", quality = AudioQuality.LOW).itag)
        assertEquals(251, resolver.resolve("vid").itag)
        assertEquals(2, player.calls.get())
    }

    @Test
    fun `when low falls back to the high pick both qualities share one resolution`() = runTest {
        val player = FakePlayer(mapOf("VISIONOS" to { ok(*measured(250, 249, 139).toTypedArray()) }))
        val resolver = resolver(player)
        val low = resolver.resolve("vid", quality = AudioQuality.LOW)
        assertEquals(251, low.itag)
        assertSame(low, resolver.resolve("vid", quality = AudioQuality.HIGH))
        assertEquals(1, player.calls.get())
    }

    @Test
    fun `a high resolution is not reused for low even when the response offered low formats`() = runTest {
        // The response is not kept, only the verified stream; low needs its own verified URL.
        val player = FakePlayer(mapOf("VISIONOS" to { ok(*measured().toTypedArray()) }))
        val resolver = resolver(player)
        resolver.resolve("vid")
        assertEquals(250, resolver.resolve("vid", quality = AudioQuality.LOW).itag)
        assertEquals(2, player.calls.get())
    }

    @Test
    fun `low falls back to the next profile like high does`() = runTest {
        val player = FakePlayer(
            mapOf(
                "VISIONOS" to { ok(format(250, opus, 65_000, url = "https://bad"), format(251, opus, 136_000)) },
                "ANDROID_VR" to { ok(*measured().toTypedArray()) },
            ),
        )
        val verifier = StreamVerifier { url, _ -> if (url == "https://bad") throw NetworkException("403", httpCode = 403) }
        val stream = resolver(player, verifier).resolve("vid", quality = AudioQuality.LOW)
        assertEquals("ANDROID_VR", stream.clientName)
        assertEquals(250, stream.itag)
    }

    @Test
    fun `invalidate drops every quality`() = runTest {
        val player = FakePlayer(mapOf("VISIONOS" to { ok(*measured().toTypedArray()) }))
        val resolver = resolver(player)
        resolver.resolve("vid")
        resolver.resolve("vid", quality = AudioQuality.LOW)
        resolver.invalidate("vid")
        resolver.resolve("vid")
        resolver.resolve("vid", quality = AudioQuality.LOW)
        assertEquals(4, player.calls.get())
    }

    @Test
    fun `concurrent calls for different qualities do not share a resolution`() = runBlocking {
        val player = FakePlayer(mapOf("VISIONOS" to { ok(*measured().toTypedArray()) }))
        val gate = CompletableDeferred<Unit>()
        player.waitOn = gate
        val resolver = StreamResolver(player, acceptAll, clock = { 0L }, workContext = Dispatchers.Default)
        val calls = (1..8).map { i ->
            val quality = if (i % 2 == 0) AudioQuality.LOW else AudioQuality.HIGH
            async(Dispatchers.Default) { quality to resolver.resolve("vid", quality = quality) }
        }
        delay(300)
        gate.complete(Unit)
        val results = calls.awaitAll()
        assertEquals(2, player.calls.get())
        results.forEach { (quality, stream) -> assertEquals(if (quality == AudioQuality.LOW) 250 else 251, stream.itag) }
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

    // --- loudness -------------------------------------------------------------------------

    private fun withAudioConfig(response: PlayerResponse, config: PlayerResponse.AudioConfig) =
        response.copy(playerConfig = PlayerResponse.PlayerConfig(config))

    /** Shape of VISIONOS `audioConfig` as measured on 2026-11-21 (no global `loudnessDb`). */
    private val visionOsAudioConfig = PlayerResponse.AudioConfig(
        perceptualLoudnessDb = -4.73, trackAbsoluteLoudnessLkfs = -4.73,
        loudnessTargetLkfs = -14.0, enablePerFormatLoudness = true,
    )

    @Test
    fun `loudness comes from the chosen format`() = runTest {
        val response = withAudioConfig(
            ok(format(251, opus, 136_000, loudness = 9.26), format(140, aac, 130_000, loudness = 9.27)),
            visionOsAudioConfig,
        )
        val stream = resolver(FakePlayer(mapOf("VISIONOS" to { response }))).resolve("vid")
        assertEquals(251, stream.itag)
        assertEquals(9.26, stream.loudnessDb!!, 1e-9)
    }

    @Test
    fun `loudness falls back to track loudness minus target`() = runTest {
        val response = withAudioConfig(ok(format(251, opus, 136_000)), visionOsAudioConfig)
        val stream = resolver(FakePlayer(mapOf("VISIONOS" to { response }))).resolve("vid")
        assertEquals(9.27, stream.loudnessDb!!, 1e-9)
    }

    @Test
    fun `global loudnessDb wins over the absolute values`() = runTest {
        val response = withAudioConfig(
            ok(format(251, opus, 136_000)),
            visionOsAudioConfig.copy(loudnessDb = -3.0),
        )
        assertEquals(-3.0, resolver(FakePlayer(mapOf("VISIONOS" to { response }))).resolve("vid").loudnessDb!!, 1e-9)
    }

    @Test
    fun `loudness is null when the response carries none`() = runTest {
        val noTarget = withAudioConfig(
            ok(format(251, opus, 136_000)),
            PlayerResponse.AudioConfig(perceptualLoudnessDb = -8.0),
        )
        assertNull(resolver(FakePlayer(mapOf("VISIONOS" to { ok(format(251, opus, 1)) }))).resolve("a").loudnessDb)
        assertNull(resolver(FakePlayer(mapOf("VISIONOS" to { noTarget }))).resolve("b").loudnessDb)
    }

    @Test
    fun `loudness fields are parsed from a player response`() {
        val text = """{"playabilityStatus":{"status":"OK"},
            "playerConfig":{"audioConfig":{"perceptualLoudnessDb":-13.01,"enablePerFormatLoudness":true,
              "trackAbsoluteLoudnessLkfs":-13.01,"loudnessTargetLkfs":-14,
              "loudnessNormalizationConfig":{"applyStatefulNormalization":false}}},
            "streamingData":{"adaptiveFormats":[{"itag":251,"mimeType":"audio/webm; codecs=\"opus\"",
              "loudnessDb":0.97999954,"trackAbsoluteLoudnessLkfs":-13.02}]}}"""
        val response = json.decodeFromString(PlayerResponse.serializer(), text)
        val config = response.playerConfig!!.audioConfig!!
        assertEquals(-13.01, config.perceptualLoudnessDb!!, 1e-9)
        assertEquals(-14.0, config.loudnessTargetLkfs!!, 1e-9)
        assertEquals(true, config.enablePerFormatLoudness)
        assertEquals(0.99, config.relativeLoudnessDb()!!, 1e-9)
        assertEquals(0.97999954, response.streamingData!!.adaptiveFormats.single().loudnessDb!!, 1e-9)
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

    // --- events -------------------------------------------------------------------------

    @Test
    fun `events describe each attempt, cache hits and invalidation without the url`() = runTest {
        val lines = mutableListOf<String>()
        val events = EventSink { level, tag, message -> lines += "${level.letter} $tag $message" }
        val player = FakePlayer(
            mapOf(
                "VISIONOS" to { unplayable("Sign in") },
                "ANDROID_VR" to { ok(format(251, opus, 136_000, url = "https://rr1---sn-x.googlevideo.com/videoplayback?ip=198.51.100.4")) },
            ),
        )
        val resolver = StreamResolver(
            player, acceptAll, profiles = listOf(ClientProfile.VISIONOS, ClientProfile.ANDROID_VR),
            clock = { 0L }, workContext = Dispatchers.Unconfined, events = events,
        )
        resolver.resolve("vid")
        resolver.resolve("vid")
        resolver.invalidate("vid")
        resolver.resolve("vid", quality = AudioQuality.LOW)
        resolver.resolve("vid", quality = AudioQuality.LOW)
        assertEquals(7, lines.size)
        assertTrue(lines[0], lines[0].startsWith("W resolver vid: VISIONOS 1.02 failed after"))
        assertTrue(lines[0], lines[0].endsWith("playability UNPLAYABLE (Sign in)"))
        assertTrue(lines[1], lines[1].startsWith("I resolver vid: ANDROID_VR 1.65.10 OK, itag 251"))
        assertTrue(lines[1], lines[1].contains("host *.googlevideo.com"))
        // The two steps are timed apart, so a slow one can be told from the other.
        assertTrue(lines[1], Regex(""" ms \(player request \d+ ms, check \d+ ms\)$""").containsMatchIn(lines[1]))
        assertTrue(lines[2], lines[2].startsWith("D resolver vid: cache hit (ANDROID_VR, itag 251"))
        assertEquals("I resolver vid: invalidated", lines[3])
        assertTrue(lines[1], lines[1].contains("high quality"))
        assertTrue(lines[2], lines[2].contains("high quality"))
        // VISIONOS still refuses, so low comes from ANDROID_VR too (the fake offers only 251: low falls back to it).
        assertTrue(lines[4], lines[4].startsWith("W resolver vid: VISIONOS 1.02 failed after"))
        assertTrue(lines[5], lines[5].startsWith("I resolver vid: ANDROID_VR 1.65.10 OK, itag 251"))
        assertTrue(lines[5], lines[5].contains("low quality"))
        assertTrue(lines[6], lines[6].startsWith("D resolver vid: cache hit (ANDROID_VR, itag 251, low quality"))
        assertTrue(lines.none { "videoplayback" in it || "198.51.100.4" in it })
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
