package app.plak.playback

import androidx.media3.common.PlaybackException
import app.plak.innertube.NetworkException
import app.plak.innertube.NoStreamException
import app.plak.innertube.ParseException
import app.plak.innertube.UnplayableException
import app.plak.playback.RecoveryPolicy.Decision
import app.plak.playback.RecoveryPolicy.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class RecoveryPolicyTest {
    private var now = 0L
    private val policy = RecoveryPolicy(clock = { now })

    private fun wrapped(cause: Throwable) = IOException("data source", cause)

    @Test
    fun `classifies by cause chain and error code`() {
        val unspecified = PlaybackException.ERROR_CODE_IO_UNSPECIFIED
        val failed = PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
        assertEquals(Kind.SONG, RecoveryPolicy.classify(unspecified, wrapped(UnplayableException("ERROR", "gone"))).kind)
        assertEquals(Kind.SONG, RecoveryPolicy.classify(unspecified, wrapped(NoStreamException(emptyList()))).kind)
        assertEquals(Kind.NETWORK, RecoveryPolicy.classify(failed, wrapped(NetworkException("down"))).kind)
        assertEquals(Kind.NETWORK, RecoveryPolicy.classify(failed, IOException("closed early")).kind)
        assertEquals(Kind.NETWORK, RecoveryPolicy.classify(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null).kind)
        assertEquals(Kind.NETWORK, RecoveryPolicy.classify(unspecified, wrapped(UnknownHostException("x"))).kind)
        assertEquals(Kind.SONG, RecoveryPolicy.classify(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, IOException("403")).kind)
        assertEquals(Kind.SONG, RecoveryPolicy.classify(unspecified, wrapped(ParseException("bad"))).kind)
        assertEquals(Kind.SONG, RecoveryPolicy.classify(PlaybackException.ERROR_CODE_DECODING_FAILED, null).kind)
    }

    @Test
    fun `a refusal from YouTube is about the song even with the network code`() {
        val c = RecoveryPolicy.classify(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, wrapped(UnplayableException("LOGIN_REQUIRED", null)))
        assertEquals(Kind.SONG, c.kind)
    }

    @Test
    fun `failed songs are skipped, the third in a row gives up`() {
        assertEquals(Decision.SkipToNext(1), policy.onError(Kind.SONG, playWhenReady = true, hasNext = true))
        assertEquals(Decision.SkipToNext(2), policy.onError(Kind.SONG, playWhenReady = true, hasNext = true))
        assertTrue(policy.onError(Kind.SONG, playWhenReady = true, hasNext = true) is Decision.GiveUp)
    }

    @Test
    fun `successful playback resets the failed song count`() {
        policy.onError(Kind.SONG, true, true)
        policy.onError(Kind.SONG, true, true)
        policy.onPlaying()
        assertEquals(Decision.SkipToNext(1), policy.onError(Kind.SONG, true, true))
    }

    @Test
    fun `no skip without a next song or while paused`() {
        assertTrue(policy.onError(Kind.SONG, playWhenReady = true, hasNext = false) is Decision.Stay)
        assertTrue(policy.onError(Kind.SONG, playWhenReady = false, hasNext = true) is Decision.Stay)
    }

    @Test
    fun `network failures are retried on the schedule and never skipped`() {
        val delays = mutableListOf<Long>()
        while (true) {
            val decision = policy.onError(Kind.NETWORK, playWhenReady = true, hasNext = true)
            if (decision is Decision.GiveUp) break
            decision as Decision.RetryLater
            assertTrue(policy.isWaitingToRetry)
            delays += decision.delayMs
            now += decision.delayMs
            assertTrue(policy.takeRetry())
            now += 5_000 // the retry takes a while to fail
        }
        assertEquals(listOf(3_000L, 10_000L, 30_000L), delays.take(3))
        assertTrue(delays.drop(3).all { it == 60_000L })
        assertTrue("gave up too early at $now", now > 9 * 60_000L)
        assertTrue("retried past ten minutes ($now)", now - 5_000 <= 10 * 60_000L)
        assertFalse(policy.isWaitingToRetry)
    }

    @Test
    fun `a pending retry is taken only once`() {
        policy.onError(Kind.NETWORK, true, true)
        assertTrue(policy.takeRetry())
        assertFalse(policy.takeRetry())
    }

    @Test
    fun `intent change cancels retries and restarts the schedule`() {
        policy.onError(Kind.NETWORK, true, true)
        policy.takeRetry()
        assertEquals(10_000L, (policy.onError(Kind.NETWORK, true, true) as Decision.RetryLater).delayMs)
        policy.onIntentChanged()
        assertFalse(policy.isWaitingToRetry)
        assertFalse(policy.takeRetry())
        assertEquals(3_000L, (policy.onError(Kind.NETWORK, true, true) as Decision.RetryLater).delayMs)
    }

    @Test
    fun `network failure while paused waits for the user`() {
        assertTrue(policy.onError(Kind.NETWORK, playWhenReady = false, hasNext = true) is Decision.Stay)
        assertFalse(policy.isWaitingToRetry)
    }

    @Test
    fun `success resets the network schedule`() {
        policy.onError(Kind.NETWORK, true, true)
        policy.takeRetry()
        policy.onError(Kind.NETWORK, true, true)
        policy.onPlaying()
        assertFalse(policy.isWaitingToRetry)
        assertEquals(3_000L, (policy.onError(Kind.NETWORK, true, true) as Decision.RetryLater).delayMs)
    }

    @Test
    fun `a song failure during network retries ends the retries`() {
        policy.onError(Kind.NETWORK, true, true)
        assertEquals(Decision.SkipToNext(1), policy.onError(Kind.SONG, true, true))
        assertFalse(policy.isWaitingToRetry)
    }

    @Test
    fun `network failures do not count as failed songs`() {
        policy.onError(Kind.SONG, true, true)
        policy.onError(Kind.SONG, true, true)
        policy.onError(Kind.NETWORK, true, true)
        policy.takeRetry()
        // Still two failed songs: the next song failure is the third.
        assertTrue(policy.onError(Kind.SONG, true, true) is Decision.GiveUp)
    }
}

class RefusalTest {
    @Test
    fun `refusals are recognised anywhere in the cause chain`() {
        assertTrue(RecoveryPolicy.isRefusal(IOException("x", UnplayableException("ERROR", null))))
        assertTrue(RecoveryPolicy.isRefusal(NoStreamException(emptyList())))
        assertFalse(RecoveryPolicy.isRefusal(IOException("x", NetworkException("down"))))
        assertFalse(RecoveryPolicy.isRefusal(null))
    }
}
