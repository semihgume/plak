package app.plak.innertube

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Anonymous visitor token from `sw.js_data`, fetched once and kept in memory. Concurrent
 * callers share a single in-flight fetch.
 */
internal class VisitorData(private val httpClient: OkHttpClient) {
    private val mutex = Mutex()
    private var cached: String? = null

    suspend fun get(): String = mutex.withLock {
        cached ?: fetch().also { cached = it }
    }

    private suspend fun fetch(): String {
        val request = Request.Builder()
            .url("https://www.youtube.com/sw.js_data")
            .header("User-Agent", ClientProfile.WEB_USER_AGENT)
            .header("Accept-Language", "en-US")
            .build()
        val text = httpClient.fetchText(request)
        return extract(text) ?: throw ParseException("No visitor token in sw.js_data response")
    }

    companion object {
        private val TOKEN = Regex("\"(Cg[A-Za-z0-9_%-]{20,})\"")

        fun extract(text: String): String? = TOKEN.find(text)?.groupValues?.get(1)
    }
}
