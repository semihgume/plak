package app.plak.auto

import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

class CoroutineFuturesTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun valueAndFailureReachTheFuture() {
        assertEquals(42, scope.launchFuture { 42 }.get(5, TimeUnit.SECONDS))
        val failed = scope.launchFuture<Int> { throw IOException("x") }
        val e = assertThrows(ExecutionException::class.java) { failed.get(5, TimeUnit.SECONDS) }
        assertTrue(e.cause is IOException)
    }

    @Test
    fun cancelledScopeStillCompletesTheFuture() = runBlocking {
        val dead = CoroutineScope(SupervisorJob() + Dispatchers.Default).apply { cancel() }
        val future = dead.launchFuture { 1 }
        repeat(50) { if (!future.isDone) delay(20) }
        assertTrue(future.isCancelled)
    }

    @Test
    fun cancellingTheScopeCancelsTheFuture() = runBlocking {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val future = s.launchFuture { awaitCancellation() }
        s.cancel()
        repeat(50) { if (!future.isDone) delay(20) }
        assertTrue(future.isCancelled)
    }

    @Test
    fun awaitReturnsTheValueAndRethrowsTheCause() = runBlocking {
        val ok = SettableFuture.create<String>()
        scope.launchFuture { delay(50); ok.set("done") }
        assertEquals("done", ok.await())
        val bad = SettableFuture.create<String>().apply { setException(IOException("offline")) }
        try {
            bad.await()
            error("expected a failure")
        } catch (e: IOException) {
            assertEquals("offline", e.message)
        }
    }
}
