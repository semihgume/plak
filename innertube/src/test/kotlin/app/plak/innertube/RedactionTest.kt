package app.plak.innertube

import org.junit.Assert.assertEquals
import org.junit.Test

class RedactionTest {

    @Test
    fun `host of a media url`() {
        assertEquals(
            "*.googlevideo.com",
            Redaction.host("https://rr3---sn-4g5e6nzl.googlevideo.com/videoplayback?expire=1&ip=198.51.100.4"),
        )
        assertEquals("<no host>", Redaction.host("plak://song/abc"))
    }

    @Test
    fun `scrub shortens urls to their host`() {
        assertEquals(
            "GET https://*.googlevideo.com/… failed",
            Redaction.scrub("GET https://rr3---sn-x.googlevideo.com/videoplayback?ip=198.51.100.4&sig=AB failed"),
        )
        assertEquals("see https://example.com/", Redaction.scrub("see https://example.com/"))
        assertEquals("http://h.example/… and http://g.example/…", Redaction.scrub("http://h.example?a=1 and http://g.example/p"))
    }

    @Test
    fun `scrub masks visitor data and leaves other text alone`() {
        assertEquals(
            "X-Goog-Visitor-Id: <visitor-data>",
            Redaction.scrub("X-Goog-Visitor-Id: CgtYb2tFcUhYV3l5NCiAqY3IBjIKCgJERRIEEgAgSg%3D%3D"),
        )
        assertEquals("host *.googlevideo.com, 5 ms", Redaction.scrub("host rr7---sn-u0g3uxax3-5qcl.googlevideo.com, 5 ms"))
        val plain = "HTTP 403 from www.youtube.com/youtubei/v1/player at byte 1048576 (plak://song/dQw4w9WgXcQ)"
        assertEquals(plain, Redaction.scrub(plain))
    }
}
