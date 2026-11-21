package app.plak.search

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/** Where [SearchHistory] keeps its entries; replaced by an in-memory one in tests. */
interface SearchHistoryStorage {
    fun read(): List<String>
    fun write(entries: List<String>)
}

/**
 * The searches the user submitted, newest first: at most [MAX_ENTRIES], each text once whatever
 * its case. Kept only on the phone, in a preferences file of its own; it is never logged and
 * never part of the diagnostics report or the library backup. While [enabled] says no, nothing
 * is recorded (turning the setting off also clears the history; see AppContainer).
 */
class SearchHistory(private val storage: SearchHistoryStorage, private val enabled: () -> Boolean) {
    private val state = MutableStateFlow(normalize(storage.read()))

    val entries: StateFlow<List<String>> = state.asStateFlow()

    fun add(query: String) {
        val text = query.trim()
        if (text.isEmpty() || !enabled()) return
        change { listOf(text) + it.filterNot { e -> e.equals(text, ignoreCase = true) } }
    }

    fun remove(query: String) = change { list -> list.filterNot { it == query } }

    fun clear() = change { emptyList() }

    // Synchronized so that the stored list is always the last one set (clear() can come from a
    // background thread when the setting is turned off).
    @Synchronized
    private fun change(transform: (List<String>) -> List<String>) {
        val next = transform(state.value).take(MAX_ENTRIES)
        state.value = next
        storage.write(next)
    }

    companion object {
        const val MAX_ENTRIES = 20

        /** Drops blanks and case-insensitive repeats (the first, newest, wins) and caps the list. */
        internal fun normalize(entries: List<String>): List<String> {
            val result = ArrayList<String>()
            for (raw in entries) {
                val text = raw.trim()
                if (text.isEmpty() || result.any { it.equals(text, ignoreCase = true) }) continue
                result += text
                if (result.size == MAX_ENTRIES) break
            }
            return result
        }
    }
}

/** [SearchHistoryStorage] in its own SharedPreferences file, as one JSON array. */
class PrefsSearchHistoryStorage(context: Context) : SearchHistoryStorage {
    private val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun read(): List<String> {
        val raw = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            Json.decodeFromString<List<String>>(raw)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    override fun write(entries: List<String>) {
        prefs.edit {
            if (entries.isEmpty()) remove(KEY) else putString(KEY, Json.encodeToString(entries))
        }
    }

    private companion object {
        const val FILE = "search_history"
        const val KEY = "entries"
    }
}
