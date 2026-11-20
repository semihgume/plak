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
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .header("Range", "bytes=0-1023")
            .build()
        val response = try {
            httpClient.newCall(request).await()
        } catch (e: IOException) {
            throw NetworkException("Stream check failed: ${e.message}", e)
        }
        response.use {
            if (it.code != 206) {
                throw NetworkException("Stream check got HTTP ${it.code} instead of 206", httpCode = it.code)
            }
        }
    }
}
