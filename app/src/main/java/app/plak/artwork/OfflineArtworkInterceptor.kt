package app.plak.artwork

import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.ImageResult

/**
 * Makes the app's image loader show the kept artwork of downloaded songs: a request for any size
 * of a kept image loads the file on the phone instead of the network, online or not. Other
 * requests are untouched. If the file cannot be read (deleted meanwhile), the original request
 * runs as before.
 */
class OfflineArtworkInterceptor(private val artwork: () -> OfflineArtwork) : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val url = when (val data = request.data) {
            is String -> data
            is coil3.Uri -> data.toString()
            is android.net.Uri -> data.toString()
            else -> null
        }
        val file = artwork().fileFor(url) ?: return chain.proceed()
        val local = chain.withRequest(request.newBuilder().data(file).build()).proceed()
        return if (local is ErrorResult) chain.proceed() else local
    }
}
