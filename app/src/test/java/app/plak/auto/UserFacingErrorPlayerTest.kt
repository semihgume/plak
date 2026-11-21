package app.plak.auto

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.HttpDataSource.HttpDataSourceException
import androidx.media3.datasource.DataSpec
import app.plak.innertube.NetworkException
import app.plak.innertube.UnplayableException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.lang.reflect.Proxy
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
class UserFacingErrorPlayerTest {
    /** A player that only stores listeners and reports [error]. */
    private class FakePlayer {
        val listeners = mutableListOf<Player.Listener>()
        var error: PlaybackException? = null
        val player: Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "addListener" -> { listeners += args[0] as Player.Listener; null }
                "removeListener" -> { listeners.remove(args[0]); null }
                "getPlayerError" -> error
                "hashCode" -> 1
                "equals" -> false
                else -> null
            }
        } as Player
    }

    private val fake = FakePlayer()
    private val wrapper = UserFacingErrorPlayer(fake.player) { e -> "short ${UserFacingErrorPlayer.kindOf(e)}" }

    private fun error(cause: Throwable, code: Int = PlaybackException.ERROR_CODE_IO_UNSPECIFIED) =
        PlaybackException("raw text", cause, code)

    @Test
    fun errorsReadThroughTheWrapperAreShortButKeepCodeAndCause() {
        assertNull(wrapper.playerError)
        val cause = UnplayableException("LOGIN_REQUIRED", "Sign in")
        fake.error = error(cause)
        val shown = wrapper.playerError!!
        assertEquals("short SONG_UNPLAYABLE", shown.message)
        assertSame(cause, shown.cause)
        assertEquals(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, shown.errorCode)
        assertSame(shown, wrapper.playerError)
    }

    @Test
    fun listenersGetTheShortErrorAndEverythingElseUnchanged() {
        val seen = mutableListOf<String>()
        val listener = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { seen += "error ${error.message}" }
            override fun onPlayerErrorChanged(error: PlaybackException?) { seen += "changed ${error?.message}" }
            override fun onIsPlayingChanged(isPlaying: Boolean) { seen += "playing $isPlaying" }
        }
        wrapper.addListener(listener)
        wrapper.addListener(listener)
        assertEquals(2, fake.listeners.size)
        assertSame(fake.listeners[0], fake.listeners[1])
        fake.listeners.removeAt(1)
        val inner = fake.listeners[0]
        val original = error(NetworkException("offline", UnknownHostException("x")))
        inner.onPlayerError(original)
        inner.onPlayerErrorChanged(original)
        inner.onPlayerErrorChanged(null)
        inner.onIsPlayingChanged(true)
        assertEquals(
            listOf("error short NO_CONNECTION", "changed short NO_CONNECTION", "changed null", "playing true"),
            seen,
        )
        wrapper.removeListener(listener)
        assertTrue(fake.listeners.isEmpty())
    }

    /** Kotlin's `by` does not forward Java default methods; every callback must be written out. */
    @Test
    fun everyListenerCallbackIsForwarded() {
        val mapping = Class.forName("app.plak.auto.UserFacingErrorPlayer\$ErrorMappingListener")
        val missing = Player.Listener::class.java.methods.filter { m ->
            runCatching { mapping.getDeclaredMethod(m.name, *m.parameterTypes) }.isFailure
        }.map { m -> m.name + m.parameterTypes.joinToString(",", "(", ")") { it.simpleName } }
        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun kindFollowsTheRecoveryClassification() {
        assertEquals(UserFacingErrorPlayer.Kind.NO_CONNECTION, UserFacingErrorPlayer.kindOf(error(NetworkException("x"))))
        val transport = HttpDataSourceException(
            "read failed", UnknownHostException("x"), DataSpec.Builder().setUri("plak://song/x").build(),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSourceException.TYPE_READ,
        )
        assertEquals(
            UserFacingErrorPlayer.Kind.NO_CONNECTION,
            UserFacingErrorPlayer.kindOf(error(transport, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)),
        )
        assertEquals(UserFacingErrorPlayer.Kind.SONG_UNPLAYABLE, UserFacingErrorPlayer.kindOf(error(IllegalStateException("decoder"))))
    }
}
