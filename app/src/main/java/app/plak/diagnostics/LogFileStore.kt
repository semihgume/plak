package app.plak.diagnostics

import app.plak.innertube.LogLevel
import java.io.File
import java.io.FileOutputStream
import java.io.Writer

/**
 * [LogStore] backed by one text file, one entry per line. Each entry is written and flushed
 * immediately, so the lines logged right before a crash are on disk. When the file grows past
 * [maxBytes] the log rewrites it from its in-memory buffer, which keeps it small.
 *
 * Not thread-safe on its own; [EventLog] calls it under its lock.
 */
class LogFileStore(
    private val file: File,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) : LogStore {
    private var writer: Writer? = null
    private var size = 0L

    override fun load(): List<LogEntry> {
        if (!file.exists()) return emptyList()
        return file.readLines(Charsets.UTF_8).mapNotNull(LogLine::decode)
    }

    override fun append(entry: LogEntry): Boolean {
        val line = LogLine.encode(entry) + "\n"
        val w = writer ?: openAppending().also { writer = it }
        w.write(line)
        w.flush()
        size += line.toByteArray(Charsets.UTF_8).size
        return size > maxBytes
    }

    override fun replaceAll(entries: List<LogEntry>) {
        writer?.close()
        writer = null
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(entries.joinToString("") { LogLine.encode(it) + "\n" }, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
        size = file.length()
    }

    private fun openAppending(): Writer {
        file.parentFile?.mkdirs()
        size = file.length()
        return FileOutputStream(file, true).writer(Charsets.UTF_8)
    }

    companion object {
        const val DEFAULT_MAX_BYTES = 256L * 1024
    }
}

/**
 * One entry per line: `timeMs<TAB>level<TAB>tag<TAB>message`, with backslash, tab and line
 * breaks escaped so multi-line messages (stack traces) stay on one line.
 */
object LogLine {
    fun encode(entry: LogEntry): String =
        "${entry.timeMs}\t${entry.level.name}\t${escape(entry.tag)}\t${escape(entry.message)}"

    /** The entry of [line], or null if it is not one (e.g. a line cut short by a crash). */
    fun decode(line: String): LogEntry? {
        val parts = line.split('\t', limit = 4)
        if (parts.size != 4) return null
        val time = parts[0].toLongOrNull() ?: return null
        val level = LogLevel.entries.firstOrNull { it.name == parts[1] } ?: return null
        return LogEntry(id = 0, timeMs = time, level = level, tag = unescape(parts[2]), message = unescape(parts[3]))
    }

    private fun escape(s: String): String = buildString(s.length) {
        for (c in s) when (c) {
            '\\' -> append("\\\\")
            '\t' -> append("\\t")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            else -> append(c)
        }
    }

    private fun unescape(s: String): String = buildString(s.length) {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    't' -> append('\t')
                    'n' -> append('\n')
                    'r' -> append('\r')
                    else -> append(s[i + 1])
                }
                i += 2
            } else {
                append(c)
                i++
            }
        }
    }
}
