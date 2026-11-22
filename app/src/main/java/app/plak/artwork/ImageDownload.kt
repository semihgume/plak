package app.plak.artwork

import app.plak.auto.ArtworkUris
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Downloads one image from the service's image hosts, for the car's artwork and the kept artwork. */
object ImageDownload {
    /** Larger answers are refused; a 1400 px cover is well under this. */
    const val MAX_IMAGE_BYTES = 2 * 1024 * 1024

    /**
     * The bytes of the image at [url]. Throws [IOException] if the URL is not on the allowed
     * image hosts ([ArtworkUris.isAllowed]), the answer is not a success, empty or too large.
     */
    fun fetch(client: OkHttpClient, url: String): ByteArray {
        if (!ArtworkUris.isAllowed(url)) throw IOException("not an allowed image URL")
        val request = Request.Builder().url(url).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val body = response.body
            val declared = body.contentLength()
            if (declared > MAX_IMAGE_BYTES) throw IOException("image too large ($declared bytes)")
            val bytes = body.byteStream().use { it.readAtMost(MAX_IMAGE_BYTES + 1) }
            if (bytes.size > MAX_IMAGE_BYTES) throw IOException("image too large")
            if (bytes.isEmpty()) throw IOException("empty image")
            return bytes
        }
    }

    private fun InputStream.readAtMost(limit: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        while (out.size() < limit) {
            val n = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }
}
