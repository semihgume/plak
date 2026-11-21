package app.plak.innertube

import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/** Checks that a media URL actually serves bytes. Throws when it does not. */
fun interface StreamVerifier {
    suspend fun verify(url: String, userAgent: String)
}

/** One small ranged GET (`bytes=0-1023`); anything but 206 is a failure. */
internal class HttpStreamVerifier(private val httpClient: OkHttpClient) : StreamVerifier {
    override suspend fun verify(url: String, userAgent: String) {
        val code = try {
            httpClient.fetchRange(url, userAgent, 0, 1023, readBody = false).httpCode
        } catch (e: IOException) {
            throw NetworkException("Stream check failed: ${e.message}", e)
        }
        if (code != 206) {
            throw NetworkException("Stream check got HTTP $code instead of 206", httpCode = code)
        }
    }
}

/** Outcome of one ranged GET: the status code and, if the body was read, its size. */
data class RangeResult(val httpCode: Int, val bytesRead: Long)

/**
 * GETs the inclusive byte range [first]..[last] of [url]. With [readBody] the body is
 * downloaded and counted (only when the answer is 206); otherwise it is closed unread.
 * Transport failures surface as [IOException].
 */
internal suspend fun OkHttpClient.fetchRange(
    url: String,
    userAgent: String,
    first: Long,
    last: Long,
    readBody: Boolean,
): RangeResult {
    val request = Request.Builder()
        .url(url)
        .header("User-Agent", userAgent)
        .header("Range", "bytes=$first-$last")
        // Byte counts must refer to the file itself, so no transparent compression.
        .header("Accept-Encoding", "identity")
        .build()
    newCall(request).await().use {
        val bytes = if (readBody && it.code == 206) {
            val source = it.body.source()
            var total = 0L
            val sink = okio.Buffer()
            while (true) {
                val n = source.read(sink, 64 * 1024L)
                if (n == -1L) break
                total += n
                sink.clear()
            }
            total
        } else 0L
        return RangeResult(it.code, bytes)
    }
}
