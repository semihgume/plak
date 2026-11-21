package app.plak.diagnostics

import app.plak.innertube.EventSink
import app.plak.innertube.LogLevel
import app.plak.innertube.Redaction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class LogEntry(
    /** Increasing within one process; usable as a list key. */
    val id: Long,
    val timeMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
)

/** Where an [EventLog] keeps its entries across process restarts. */
interface LogStore {
    /** Entries saved by earlier processes, oldest first. */
    fun load(): List<LogEntry>

    /** Saves one entry; returns true when the store has grown past its cap and wants [replaceAll]. */
    fun append(entry: LogEntry): Boolean

    /** Replaces everything stored with [entries] (oldest first). */
    fun replaceAll(entries: List<LogEntry>)
}

/**
 * Thread-safe ring buffer of the most recent [capacity] events, observable through [entries].
 * Every message is passed through [Redaction.scrub] and capped at [MAX_MESSAGE_CHARS] before
 * it is stored, so nothing private reaches the screen, the file or a copied report.
 *
 * Without a [LogStore] it is memory only; [attach] loads what an earlier process saved and
 * persists from then on.
 */
class EventLog(
    private val capacity: Int = DEFAULT_CAPACITY,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Called (outside any lock) with each new entry, e.g. to mirror it to logcat. */
    private val mirror: ((LogEntry) -> Unit)? = null,
) : EventSink {
    private val lock = Any()
    private val buffer = ArrayDeque<LogEntry>(capacity)
    private var nextId = 0L
    private var store: LogStore? = null

    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())

    /** Oldest first. */
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    private val _lastError = MutableStateFlow<LogEntry?>(null)

    /** The most recent [LogLevel.ERROR] entry, including one loaded from an earlier process. */
    val lastError: StateFlow<LogEntry?> = _lastError.asStateFlow()

    override fun log(level: LogLevel, tag: String, message: String) {
        val entry: LogEntry
        synchronized(lock) {
            entry = LogEntry(nextId++, clock(), level, tag, clean(message))
            push(entry)
            persist(entry)
            publish()
        }
        mirror?.invoke(entry)
    }

    fun d(tag: String, message: String) = log(LogLevel.DEBUG, tag, message)
    fun i(tag: String, message: String) = log(LogLevel.INFO, tag, message)
    fun w(tag: String, message: String) = log(LogLevel.WARN, tag, message)

    /** Logs [message], followed by the cause chain of [error] when given. */
    fun e(tag: String, message: String, error: Throwable? = null) =
        log(LogLevel.ERROR, tag, if (error == null) message else "$message: ${causeChain(error)}")

    /**
     * Starts persisting to [store]. Entries it already holds come first (they are older), then
     * whatever was logged in memory before this call. Only the first call has an effect.
     */
    fun attach(store: LogStore) {
        synchronized(lock) {
            if (this.store != null) return
            val previous = runCatching { store.load() }.getOrDefault(emptyList())
            val current = buffer.toList()
            buffer.clear()
            // Ids are re-issued so they stay unique and increasing across both parts.
            (previous + current).forEach { push(it.copy(id = nextId++)) }
            this.store = store
            runCatching { store.replaceAll(buffer.toList()) }
            publish()
        }
    }

    /** Forgets every entry, in memory and in the store. */
    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _lastError.value = null
            store?.let { s -> runCatching { s.replaceAll(emptyList()) } }
            publish()
        }
    }

    private fun push(entry: LogEntry) {
        if (buffer.size == capacity) buffer.removeFirst()
        buffer.addLast(entry)
        if (entry.level == LogLevel.ERROR) _lastError.value = entry
    }

    private fun persist(entry: LogEntry) {
        val s = store ?: return
        // A failing disk must never break the caller (often the player or a network thread).
        runCatching { if (s.append(entry)) s.replaceAll(buffer.toList()) }
    }

    private fun publish() {
        _entries.value = buffer.toList()
    }

    companion object {
        const val DEFAULT_CAPACITY = 500
        const val MAX_MESSAGE_CHARS = 8_000

        private fun clean(message: String): String {
            val scrubbed = Redaction.scrub(message)
            return if (scrubbed.length <= MAX_MESSAGE_CHARS) scrubbed
            else scrubbed.take(MAX_MESSAGE_CHARS) + "… (truncated)"
        }

        /** `Type: message <- Type: message <- …` from [error] down to its root cause. */
        fun causeChain(error: Throwable): String {
            val seen = HashSet<Throwable>()
            return generateSequence(error) { it.cause }
                .takeWhile { seen.add(it) }
                .take(8)
                .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message ?: "(no message)"}" }
        }
    }
}
