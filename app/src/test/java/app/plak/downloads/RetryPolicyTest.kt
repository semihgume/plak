package app.plak.downloads

import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import app.plak.downloads.RetryPolicy.Decision
import app.plak.downloads.RetryPolicy.Failure
import app.plak.innertube.NetworkException
import app.plak.innertube.NoStreamException
import app.plak.innertube.UnplayableException
import app.plak.playback.cache.StreamChangedException
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
class RetryPolicyTest {
    private val policy = RetryPolicy()
    private val spec get() = DataSpec(Uri.parse("plak://song/dQw4w9WgXcQ"))

    private fun wrapped(cause: Throwable, code: Int = PlaybackException.ERROR_CODE_IO_UNSPECIFIED) =
        HttpDataSourceException("could not resolve", cause as? IOException ?: IOException(cause), spec, code, HttpDataSourceException.TYPE_OPEN)

    @Test
    fun failuresAreClassifiedByTheirCause() {
        assertEquals(Failure.UNPLAYABLE, RetryPolicy.classify(wrapped(UnplayableException("LOGIN_REQUIRED", "Sign in"))))
        assertEquals(Failure.UNPLAYABLE, RetryPolicy.classify(wrapped(NoStreamException(emptyList()))))
        assertEquals(Failure.STREAM_CHANGED, RetryPolicy.classify(StreamChangedException("bytes before 10 are gone")))
        assertEquals(Failure.NETWORK, RetryPolicy.classify(wrapped(NetworkException("timeout"), PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)))
        assertEquals(Failure.NETWORK, RetryPolicy.classify(UnknownHostException("no host")))
        assertEquals(Failure.NETWORK, RetryPolicy.classify(IOException("read", SocketTimeoutException())))
        val forbidden = InvalidResponseCodeException(403, "Forbidden", null, emptyMap(), spec, ByteArray(0))
        assertEquals(Failure.OTHER, RetryPolicy.classify(HttpDataSourceException(forbidden, spec, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, HttpDataSourceException.TYPE_OPEN)))
        assertEquals(Failure.OTHER, RetryPolicy.classify(IllegalStateException("bug")))
        assertEquals(Failure.OTHER, RetryPolicy.classify(null))
    }

    @Test
    fun anUnplayableSongFailsAtOnce() {
        assertEquals(Decision.GiveUp("the song cannot be played"), policy.decide(Failure.UNPLAYABLE, 0, networkAvailable = true))
        assertTrue(policy.decide(Failure.UNPLAYABLE, 0, networkAvailable = false) is Decision.GiveUp)
    }

    @Test
    fun otherFailuresBackOffAndGiveUpAfterTheLastAttempt() {
        val delays = (0 until RetryPolicy.MAX_ATTEMPTS - 1).map {
            val d = policy.decide(Failure.OTHER, it, networkAvailable = true) as Decision.RetryAfter
            assertTrue(d.counted)
            d.delayMs
        }
        assertEquals(RetryPolicy.DELAYS_MS, delays)
        assertTrue(policy.decide(Failure.OTHER, RetryPolicy.MAX_ATTEMPTS - 1, true) is Decision.GiveUp)
        assertTrue(policy.decide(Failure.NETWORK, RetryPolicy.MAX_ATTEMPTS - 1, true) is Decision.GiveUp)
        assertTrue(policy.decide(Failure.STREAM_CHANGED, RetryPolicy.MAX_ATTEMPTS - 1, true) is Decision.GiveUp)
    }

    @Test
    fun networkFailuresWithoutANetworkAreNotCounted() {
        // However many times it happens offline, the download keeps waiting for the network.
        repeat(50) {
            assertEquals(Decision.RetryAfter(RetryPolicy.OFFLINE_DELAY_MS, counted = false), policy.decide(Failure.NETWORK, 3, networkAvailable = false))
        }
        assertEquals(Decision.RetryAfter(RetryPolicy.DELAYS_MS[0], counted = true), policy.decide(Failure.NETWORK, 0, networkAvailable = true))
    }

    @Test
    fun aChangedFileIsRetriedSoonOnAFreshDownloader() {
        assertEquals(Decision.RetryAfter(RetryPolicy.STREAM_CHANGED_DELAY_MS, counted = true), policy.decide(Failure.STREAM_CHANGED, 0, true))
    }

    @Test
    fun descriptionsNameTheCausesAndKeepTheMessageShort() {
        val text = RetryPolicy.describe(wrapped(UnplayableException("ERROR", "x".repeat(500))))
        assertTrue(text, text.startsWith("HttpDataSourceException < UnplayableException: Unplayable: ERROR"))
        assertTrue(text.length < 300)
        assertEquals("unknown", RetryPolicy.describe(null))
        assertFalse(RetryPolicy.describe(IOException()).contains("null"))
    }
}
