package app.plak.ui

/**
 * The discovery pages (moods & genres, a category, charts, new releases, a card grid) kept in
 * memory for [maxAgeMs], so leaving a page and opening it again is instant and costs no data.
 * View models die with their screen, so one instance lives for the whole app.
 *
 * Only successful loads are kept; a failure goes to the caller and the next call asks again.
 * The titles come in the app's language: [clear] drops everything when the language changes, and
 * a load that was started before the clear is not stored when it ends, so a page in the old
 * language cannot come back. At most [maxEntries] pages are kept; the oldest goes first.
 *
 * Main thread only (the thread of the callers' coroutines); the loads themselves run off it.
 * Two screens opening the same page at once each load it; the later one replaces the earlier.
 */
class DiscoveryCache(
    private val clock: () -> Long,
    private val maxAgeMs: Long = MAX_AGE_MS,
    private val maxEntries: Int = MAX_ENTRIES,
    /** Told the page kind (nothing else) when a page is served from memory. */
    private val onServed: (kind: String) -> Unit = {},
) {
    private data class Key(val kind: String, val params: String?)

    private class Entry(val page: Any, val loadedAt: Long)

    // Insertion order is load order, which is what eviction goes by.
    private val entries = LinkedHashMap<Key, Entry>()
    private var generation = 0

    /** The page of [kind] with [params] from memory when loaded less than [maxAgeMs] ago, else [load]ed. */
    @Suppress("UNCHECKED_CAST")
    suspend fun <T : Any> get(kind: String, params: String? = null, load: suspend () -> T): T {
        val key = Key(kind, params)
        val now = clock()
        entries.values.removeAll { now - it.loadedAt >= maxAgeMs }
        entries[key]?.let {
            onServed(kind)
            return it.page as T
        }
        val startedIn = generation
        val page = load()
        if (startedIn == generation) {
            entries.remove(key)
            entries[key] = Entry(page, clock())
            while (entries.size > maxEntries) entries.remove(entries.keys.first())
        }
        return page
    }

    /** Forgets every page; call when the request language changes. */
    fun clear() {
        generation++
        entries.clear()
    }

    companion object {
        const val MAX_AGE_MS = 10 * 60_000L
        const val MAX_ENTRIES = 12
    }
}
