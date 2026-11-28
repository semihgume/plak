package app.plak.diagnostics

import app.plak.innertube.LogLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.concurrent.thread

class EventLogTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private var now = 1_000L
    private fun log(capacity: Int = 5, mirror: ((LogEntry) -> Unit)? = null) =
        EventLog(capacity, clock = { now++ }, mirror = mirror)

    @Test
    fun `keeps only the newest entries`() {
        val log = log(capacity = 3)
        (1..5).forEach { log.i("t", "m$it") }
        assertEquals(listOf("m3", "m4", "m5"), log.entries.value.map { it.message })
        assertEquals(listOf(2L, 3L, 4L), log.entries.value.map { it.id })
    }

    @Test
    fun `scrubs urls and visitor data before storing`() {
        val mirrored = mutableListOf<LogEntry>()
        val log = log(mirror = { mirrored += it })
        log.w("source", "GET https://rr1---sn-x.googlevideo.com/videoplayback?ip=198.51.100.4 for CgtBQkNEZUZHaElqayiAgYCABjIK")
        val message = log.entries.value.single().message
        assertEquals("GET https://*.googlevideo.com/… for <visitor-data>", message)
        assertEquals(message, mirrored.single().message)
    }

    @Test
    fun `long messages are truncated`() {
        val log = log()
        log.i("t", "x".repeat(EventLog.MAX_MESSAGE_CHARS + 10))
        assertTrue(log.entries.value.single().message.endsWith("… (truncated)"))
    }

    @Test
    fun `error with cause chain and last error`() {
        val log = log()
        assertNull(log.lastError.value)
        log.e("player", "failed", IllegalStateException("outer", java.io.IOException("inner")))
        log.i("player", "later")
        val last = log.lastError.value!!
        assertEquals(LogLevel.ERROR, last.level)
        assertEquals("failed: IllegalStateException: outer <- IOException: inner", last.message)
    }

    @Test
    fun `clear empties memory, last error and store`() {
        val file = File(tmp.root, "events.log")
        val log = log()
        log.attach(LogFileStore(file))
        log.e("t", "boom")
        log.clear()
        assertTrue(log.entries.value.isEmpty())
        assertNull(log.lastError.value)
        assertTrue(LogFileStore(file).load().isEmpty())
    }

    @Test
    fun `previous process entries come first and survive a restart`() {
        val file = File(tmp.root, "d/events.log")
        val first = log()
        first.attach(LogFileStore(file))
        first.i("app", "one")
        first.e("crash", "uncaught:\n\tat Foo.bar(Foo.kt:1)")

        val second = log()
        second.i("app", "logged before attach")
        second.attach(LogFileStore(file))
        second.i("app", "after attach")
        assertEquals(
            listOf("one", "uncaught:\n\tat Foo.bar(Foo.kt:1)", "logged before attach", "after attach"),
            second.entries.value.map { it.message },
        )
        assertEquals("crash", second.lastError.value?.tag)
        val ids = second.entries.value.map { it.id }
        assertEquals(ids.sorted().distinct(), ids)
    }

    @Test
    fun `file is compacted to the buffer once it passes its cap`() {
        val file = File(tmp.root, "events.log")
        val log = log(capacity = 10)
        log.attach(LogFileStore(file, maxBytes = 2_000))
        repeat(200) { log.i("t", "message number $it with some padding") }
        assertTrue("file is ${file.length()} bytes", file.length() <= 2_000 + 100)
        val stored = LogFileStore(file).load()
        assertFalse(stored.isEmpty())
        assertEquals("message number 199 with some padding", stored.last().message)
        assertTrue(stored.size <= 10 + 50)
    }

    @Test
    fun `concurrent logging loses nothing`() {
        val log = log(capacity = 10_000)
        val threads = (1..8).map { t -> thread { repeat(500) { log.d("t$t", "$it") } } }
        threads.forEach { it.join() }
        assertEquals(4_000, log.entries.value.size)
        assertEquals(4_000, log.entries.value.map { it.id }.toSet().size)
    }

    @Test
    fun `line codec round-trips tabs, newlines and backslashes`() {
        val entry = LogEntry(0, 42, LogLevel.WARN, "ta\tg", "a\\b\tc\nd\r\\n")
        assertEquals(entry, LogLine.decode(LogLine.encode(entry)))
        assertFalse(LogLine.encode(entry).contains('\n'))
        assertNull(LogLine.decode("garbage"))
        assertNull(LogLine.decode("12\tNOPE\tt\tm"))
    }
}
