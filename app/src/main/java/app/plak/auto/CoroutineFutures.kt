package app.plak.auto

import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.concurrent.ExecutionException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Runs [block] in this scope and exposes its outcome as a [ListenableFuture] (what Media3
 * callbacks return). The future always completes: with the value, with the exception, or
 * cancelled when the coroutine is cancelled (also when the scope was already cancelled and
 * the block never ran). Cancelling the future cancels the coroutine.
 */
/** Suspends until this future completes; cancelling the caller cancels the future. */
internal suspend fun <T> ListenableFuture<T>.await(): T {
    if (isDone) return getDone(this)
    return suspendCancellableCoroutine { continuation ->
        addListener({
            if (isCancelled) {
                continuation.cancel()
            } else {
                try {
                    continuation.resume(getDone(this))
                } catch (e: Throwable) {
                    continuation.resumeWithException(e)
                }
            }
        }, MoreExecutors.directExecutor())
        continuation.invokeOnCancellation { cancel(false) }
    }
}

/** The value of a completed future; its failure is rethrown unwrapped. */
private fun <T> getDone(future: ListenableFuture<T>): T = try {
    Futures.getDone(future)
} catch (e: ExecutionException) {
    throw e.cause ?: e
}

internal fun <T> CoroutineScope.launchFuture(block: suspend CoroutineScope.() -> T): ListenableFuture<T> {
    val future = SettableFuture.create<T>()
    val job = launch {
        try {
            future.set(block())
        } catch (e: CancellationException) {
            future.cancel(false)
            throw e
        } catch (e: Throwable) {
            future.setException(e)
        }
    }
    job.invokeOnCompletion { if (!future.isDone) future.cancel(false) }
    future.addListener({ if (future.isCancelled) job.cancel() }, MoreExecutors.directExecutor())
    return future
}
