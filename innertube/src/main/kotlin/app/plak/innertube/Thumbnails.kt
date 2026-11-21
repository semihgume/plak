package app.plak.innertube

/** Helpers for thumbnail URLs; meant for the UI, the parsers keep URLs as served. */
object Thumbnails {
    private const val MAX_SIZE = 1400
    private val HOSTS = listOf("googleusercontent.com", "ggpht.com")
    private val SIZE_OPTION = Regex("""^[whs]\d+$""")

    /**
     * Rewrites the size suffix (`=w120-h120-l90-rj`, `=s120`) of a `googleusercontent.com` or
     * `ggpht.com` image URL to [sizePx] (capped at 1400), keeping the other options. Any other
     * URL, such as a signed `i.ytimg.com` one, comes back unchanged; null stays null.
     */
    fun thumbnailUrl(url: String?, sizePx: Int): String? {
        if (url == null) return null
        val host = url.substringAfter("://", "").substringBefore('/')
        if (HOSTS.none { host == it || host.endsWith(".$it") }) return url
        val eq = url.lastIndexOf('=')
        if (eq < 0 || url.indexOf('/', url.indexOf("://") + 3) > eq) return url
        val options = url.substring(eq + 1).split('-')
        if (options.none { SIZE_OPTION.matches(it) }) return url
        val size = sizePx.coerceIn(1, MAX_SIZE)
        val rewritten = options.joinToString("-") { if (SIZE_OPTION.matches(it)) "${it[0]}$size" else it }
        return url.substring(0, eq + 1) + rewritten
    }
}

/** See [Thumbnails.thumbnailUrl]. */
fun thumbnailUrl(url: String?, sizePx: Int): String? = Thumbnails.thumbnailUrl(url, sizePx)
