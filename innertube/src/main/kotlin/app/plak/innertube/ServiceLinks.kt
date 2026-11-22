package app.plak.innertube

import java.net.URI
import java.net.URISyntaxException

/** What a public link of the service points at; see [ServiceLinks]. */
sealed interface ServiceLink {
    /** A song (any video id); `watch?v=…` or `youtu.be/…`. */
    data class SongLink(val videoId: String) : ServiceLink

    /** An album page, by its `MPREb_…` browse id. */
    data class AlbumLink(val browseId: String) : ServiceLink

    /** An artist page, by its `UC…` channel id. */
    data class ArtistLink(val channelId: String) : ServiceLink

    /**
     * A playlist, without the `VL` prefix. An album's audio playlist (`OLAK5uy_…`, see
     * [isAlbumAudio]) is what the service's own "share album" gives.
     */
    data class PlaylistLink(val playlistId: String) : ServiceLink {
        val isAlbumAudio: Boolean get() = playlistId.startsWith(ALBUM_AUDIO_PREFIX)
    }
}

/**
 * Reads and writes the service's public links. Pure; no request is made.
 *
 * Read: `https://` (or `http://`, or no scheme at all) on `music.youtube.com`, `youtube.com`,
 * `www.youtube.com`, `m.youtube.com` or `youtu.be`; the paths `watch?v=<id>` (other parameters,
 * `list=` too, are ignored: it is still a song), `youtu.be/<id>`, `playlist?list=<id>`,
 * `browse/<MPREb_…|VL…|UC…>` and `channel/<UC…>`. Anything else is not a link of ours: other
 * hosts (also look-alikes such as `music.youtube.com.example`), a user or a port in the address,
 * other schemes, other paths, and ids of the wrong shape.
 *
 * Written: always `https://music.youtube.com/…`.
 */
object ServiceLinks {
    /** The link [url] (one address, nothing around it) points at, or null if it is not one of ours. */
    fun parse(url: String): ServiceLink? {
        val text = url.trim()
        if (text.isEmpty() || text.length > MAX_URL_LENGTH) return null
        val withScheme = if (SCHEME.containsMatchIn(text)) text else if (startsWithKnownHost(text)) "https://$text" else return null
        val uri = try {
            URI(withScheme)
        } catch (_: URISyntaxException) {
            return null
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") return null
        if (uri.rawUserInfo != null || uri.port !in ALLOWED_PORTS) return null
        val host = uri.host?.lowercase() ?: return null
        val segments = uri.rawPath.orEmpty().split('/').filter { it.isNotEmpty() }
        val query = queryParameters(uri.rawQuery)
        return when (host) {
            SHORT_HOST -> segments.singleOrNull()?.takeIf(VIDEO_ID::matches)?.let(ServiceLink::SongLink)
            in FULL_HOSTS -> parsePath(segments, query)
            else -> null
        }
    }

    /**
     * The first of our links found in [text], such as "Song name - Artist https://…" from a share
     * sheet; null when it holds none. Words are taken apart at whitespace, and quotes, brackets
     * and sentence punctuation around a word are ignored.
     */
    fun find(text: String): ServiceLink? =
        WORD.findAll(text.take(MAX_TEXT_LENGTH)).firstNotNullOfOrNull { parse(it.value.trim(*SURROUNDING)) }

    /** The link of the song [videoId]. */
    fun song(videoId: String): String {
        require(VIDEO_ID.matches(videoId)) { "not a video id" }
        return "$BASE/watch?v=$videoId"
    }

    /**
     * The link of an album. With its audio playlist ([AlbumPage.audioPlaylistId]) it is the
     * service's own share link (`playlist?list=OLAK5uy_…`), which every client of the service
     * opens; without it, the album page (`browse/MPREb_…`), which the web player opens as well.
     */
    fun album(browseId: String, audioPlaylistId: String? = null): String {
        if (audioPlaylistId != null && audioPlaylistId.startsWith(ALBUM_AUDIO_PREFIX)) return playlist(audioPlaylistId)
        require(ALBUM_ID.matches(browseId)) { "not an album browse id" }
        return "$BASE/browse/$browseId"
    }

    /** The link of the artist [channelId] (`UC…`). */
    fun artist(channelId: String): String {
        require(CHANNEL_ID.matches(channelId)) { "not a channel id" }
        return "$BASE/channel/$channelId"
    }

    /** The link of the playlist [playlistId], with or without its `VL` prefix. */
    fun playlist(playlistId: String): String {
        val id = withoutBrowsePrefix(playlistId)
        require(PLAYLIST_ID.matches(id)) { "not a playlist id" }
        return "$BASE/playlist?list=$id"
    }

    private fun parsePath(segments: List<String>, query: Map<String, String>): ServiceLink? =
        when (segments.firstOrNull()) {
            "watch" -> query["v"]?.takeIf { segments.size == 1 && VIDEO_ID.matches(it) }?.let(ServiceLink::SongLink)
            "playlist" -> query["list"]?.takeIf { segments.size == 1 }?.let(::playlistLink)
            "channel" -> segments.getOrNull(1)?.takeIf { segments.size == 2 && CHANNEL_ID.matches(it) }
                ?.let(ServiceLink::ArtistLink)
            "browse" -> segments.getOrNull(1)?.takeIf { segments.size == 2 }?.let(::browseLink)
            else -> null
        }

    private fun browseLink(id: String): ServiceLink? = when {
        ALBUM_ID.matches(id) -> ServiceLink.AlbumLink(id)
        CHANNEL_ID.matches(id) -> ServiceLink.ArtistLink(id)
        id.startsWith("VL") -> playlistLink(id.removePrefix("VL"))
        else -> null
    }

    private fun playlistLink(id: String): ServiceLink? =
        withoutBrowsePrefix(id).takeIf(PLAYLIST_ID::matches)?.let(ServiceLink::PlaylistLink)

    /** `VLPL…` → `PL…`; an id that is only "VL" plus too little stays as it is (and fails the shape check). */
    private fun withoutBrowsePrefix(id: String) = if (id.startsWith("VL") && PLAYLIST_ID.matches(id.drop(2))) id.drop(2) else id

    /** The first value of each parameter; values are kept encoded, so an id with `%` fails its check. */
    private fun queryParameters(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            val key = pair.substringBefore('=')
            if (pair.contains('=') && key !in result) result[key] = pair.substringAfter('=')
        }
        return result
    }

    private fun startsWithKnownHost(text: String): Boolean {
        val lower = text.lowercase()
        return (FULL_HOSTS + SHORT_HOST).any { lower.startsWith("$it/") }
    }

    private const val BASE = "https://music.youtube.com"
    private const val SHORT_HOST = "youtu.be"
    private val FULL_HOSTS = setOf("music.youtube.com", "youtube.com", "www.youtube.com", "m.youtube.com")
    private val ALLOWED_PORTS = setOf(-1, 80, 443)
    private const val MAX_URL_LENGTH = 2_000
    private const val MAX_TEXT_LENGTH = 10_000

    private val SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    /** Runs of anything but whitespace, counting the Unicode spaces (no-break and the like) as whitespace. */
    private val WORD = Regex("[^\\s\\u00A0\\u1680\\u2000-\\u200B\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF]+")
    private val SURROUNDING = charArrayOf(
        '"', '\'', '(', ')', '[', ']', '{', '}', '<', '>', '.', ',', ';', ':', '!', '?',
        '«', '»', '“', '”', '‘', '’', '…',
    )

    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{11}")
    private val CHANNEL_ID = Regex("UC[A-Za-z0-9_-]{22}")
    private val ALBUM_ID = Regex("MPREb_[A-Za-z0-9_-]{5,40}")
    private val PLAYLIST_ID = Regex("[A-Za-z0-9_-]{13,100}")
}

private const val ALBUM_AUDIO_PREFIX = "OLAK5uy_"
