package app.plak.auto

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Base64

/**
 * Android Auto loads browse artwork only from local URIs (`content://` or
 * `android.resource://`), see https://developer.android.com/training/cars/media/create-media-browser/media-artwork.
 * Thumbnail URLs are therefore handed out as `content://<authority>/img/<url, Base64>` and
 * served by [ArtworkProvider], which downloads and caches them.
 *
 * Only HTTPS URLs on YouTube's image hosts are accepted, so the provider (which must be
 * exported for the car to read it) cannot be used to fetch arbitrary addresses. The music site
 * itself is accepted for its image path only: generated mix covers come from
 * `music.youtube.com/image/mixart` (seen on the home page, 2026-11-28).
 */
object ArtworkUris {
    const val PATH = "img"

    private val HOSTS = listOf("ytimg.com", "googleusercontent.com", "ggpht.com")
    private const val MUSIC_HOST = "music.youtube.com"
    private const val MUSIC_IMAGE_PATH = "/image/"

    /** The content URI serving [url], or null if [url] is null or not an allowed image URL. */
    fun contentUri(authority: String, url: String?): String? {
        if (url == null || !isAllowed(url)) return null
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(url.toByteArray(Charsets.UTF_8))
        return "content://$authority/$PATH/$encoded"
    }

    /** The image URL behind the path segments of a content URI, or null if they are not ours. */
    fun sourceUrl(pathSegments: List<String>): String? {
        if (pathSegments.size != 2 || pathSegments[0] != PATH) return null
        val url = try {
            String(Base64.getUrlDecoder().decode(pathSegments[1]), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return url.takeIf { isAllowed(it) }
    }

    /**
     * Decided on the URL as OkHttp parses it, because that is what the provider then fetches: a
     * string check on the text can be fooled (`https://evil.example#.ytimg.com`, backslashes).
     */
    fun isAllowed(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        if (!parsed.isHttps || parsed.port != 443) return false
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
        val host = parsed.host
        if (host == MUSIC_HOST) return parsed.encodedPath.startsWith(MUSIC_IMAGE_PATH)
        return HOSTS.any { host == it || host.endsWith(".$it") }
    }
}
