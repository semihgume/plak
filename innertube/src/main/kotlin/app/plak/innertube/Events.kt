package app.plak.innertube

/** Severity of a diagnostic event. */
enum class LogLevel(val letter: Char) {
    DEBUG('D'),
    INFO('I'),
    WARN('W'),
    ERROR('E'),
}

/**
 * Receiver of diagnostic events emitted by this library (and by the app, which logs through
 * the same interface). Implementations must be thread-safe and must not block for long: events
 * are emitted from network and player threads.
 *
 * Emitters never pass full media URLs, search text or visitor data; see [Redaction].
 */
fun interface EventSink {
    fun log(level: LogLevel, tag: String, message: String)

    companion object {
        /** Discards everything; the default when no sink is given. */
        val NONE: EventSink = EventSink { _, _, _ -> }
    }
}

/**
 * Removes personal data from diagnostic text, which is meant to be pasted into public bug
 * reports. Media URLs embed the client's IP address, so URLs are cut down to their host; the
 * media host itself names a cache node near the user (often inside their ISP), so its node
 * part is masked too.
 */
object Redaction {
    private val URL = Regex("""\b(https?)://([^/\s?#"'<>]+)([^\s"'<>]*)""")
    private val VISITOR_DATA = Regex("""Cg[A-Za-z0-9_%-]{20,}""")
    private val MEDIA_HOST = Regex("""\b[A-Za-z0-9-]+\.googlevideo\.com\b""")
    private const val MASKED_MEDIA_HOST = "*.googlevideo.com"

    /** The host of [url], or a placeholder when it does not look like an http(s) URL. */
    fun host(url: String): String =
        URL.find(url)?.groupValues?.get(2)?.replace(MEDIA_HOST, MASKED_MEDIA_HOST) ?: "<no host>"

    /** [text] with every http(s) URL shortened to `scheme://host/…`, media hosts and visitor tokens masked. */
    fun scrub(text: String): String =
        text.replace(URL) { m ->
            val (scheme, host, rest) = m.destructured
            if (rest.isEmpty() || rest == "/") "$scheme://$host$rest" else "$scheme://$host/…"
        }.replace(MEDIA_HOST, MASKED_MEDIA_HOST).replace(VISITOR_DATA, "<visitor-data>")
}

/** `name: message` of [e] for event text, scrubbed. */
internal fun describe(e: Throwable): String =
    Redaction.scrub("${e.javaClass.simpleName}: ${e.message ?: "(no message)"}")

internal fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / 1_000_000
