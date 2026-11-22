package app.plak.sorting

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * [CollectionSortPrefs] in a SharedPreferences file, in the same form as [ListSortStore] (`TITLE:a`)
 * and meant for the same file: its keys (`albums`, `artists`) are ones [ListSortStore] does not
 * use. A list at its default has no entry; anything unreadable counts as the default.
 */
class CollectionSortStore(private val prefs: SharedPreferences) : CollectionSortPrefs {
    private val _albumSort = MutableStateFlow(read(ALBUMS_KEY, AlbumSort.DEFAULT) { name, d ->
        AlbumSortKey.entries.firstOrNull { it.name == name }?.let { AlbumSort(it, d) }
    })
    private val _artistSort = MutableStateFlow(read(ARTISTS_KEY, ArtistSort.DEFAULT) { name, d ->
        ArtistSortKey.entries.firstOrNull { it.name == name }?.let { ArtistSort(it, d) }
    })

    override val albumSort: StateFlow<AlbumSort> = _albumSort.asStateFlow()
    override val artistSort: StateFlow<ArtistSort> = _artistSort.asStateFlow()

    override fun setAlbumSort(sort: AlbumSort) {
        write(ALBUMS_KEY, sort.key.name, sort.descending, isDefault = sort == AlbumSort.DEFAULT)
        _albumSort.value = sort
    }

    override fun setArtistSort(sort: ArtistSort) {
        write(ARTISTS_KEY, sort.key.name, sort.descending, isDefault = sort == ArtistSort.DEFAULT)
        _artistSort.value = sort
    }

    private fun write(key: String, name: String, descending: Boolean, isDefault: Boolean) {
        prefs.edit { if (isDefault) remove(key) else putString(key, "$name:${if (descending) "d" else "a"}") }
    }

    private fun <T> read(key: String, default: T, parse: (String, Boolean) -> T?): T {
        val parts = (prefs.all[key] as? String)?.split(':') ?: return default
        if (parts.size != 2 || parts[1] !in setOf("a", "d")) return default
        return parse(parts[0], parts[1] == "d") ?: default
    }

    companion object {
        private const val ALBUMS_KEY = "albums"
        private const val ARTISTS_KEY = "artists"
    }
}
