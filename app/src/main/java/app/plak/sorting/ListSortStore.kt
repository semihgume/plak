package app.plak.sorting

import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * [ListSortPrefs] in a SharedPreferences file. A value is the key's name and a direction
 * (`TITLE:a`, `ADDED:d`); a list at its default has no entry. Anything unreadable, and a key the
 * list does not offer, counts as "nothing chosen".
 */
class ListSortStore(private val prefs: SharedPreferences) : ListSortPrefs {
    private val songSorts = MutableStateFlow(readSongSorts())
    private val _playlistSort = MutableStateFlow(readPlaylistSort())

    override val playlistSort: StateFlow<PlaylistSort> = _playlistSort.asStateFlow()

    override fun songSort(list: SongListId): Flow<SongSort> =
        songSorts.map { it.sortOf(list) }.distinctUntilChanged()

    override fun currentSongSort(list: SongListId): SongSort = songSorts.value.sortOf(list)

    override fun setSongSort(list: SongListId, sort: SongSort) {
        require(sort.key in list.keys) { "${sort.key} is not offered by ${list.storageKey}" }
        // CUSTOM has no direction; store one form of it so equal choices compare equal.
        val normalized = if (sort.key == SongSortKey.CUSTOM) SongSort(SongSortKey.CUSTOM) else sort
        val key = SONG_PREFIX + list.storageKey
        if (normalized == list.default) {
            prefs.edit { remove(key) }
            songSorts.value = songSorts.value - list.storageKey
        } else {
            prefs.edit { putString(key, encode(normalized.key.name, normalized.descending)) }
            songSorts.value = songSorts.value + (list.storageKey to normalized)
        }
    }

    override fun setPlaylistSort(sort: PlaylistSort) {
        if (sort == PlaylistSort.DEFAULT) {
            prefs.edit { remove(PLAYLISTS_KEY) }
        } else {
            prefs.edit { putString(PLAYLISTS_KEY, encode(sort.key.name, sort.descending)) }
        }
        _playlistSort.value = sort
    }

    override fun forgetPlaylist(id: Long) {
        val list = SongListId.Playlist(id)
        prefs.edit { remove(SONG_PREFIX + list.storageKey) }
        songSorts.value = songSorts.value - list.storageKey
    }

    private fun Map<String, SongSort>.sortOf(list: SongListId): SongSort =
        this[list.storageKey]?.takeIf { it.key in list.keys } ?: list.default

    private fun readSongSorts(): Map<String, SongSort> = buildMap {
        for ((key, value) in prefs.all) {
            if (!key.startsWith(SONG_PREFIX) || value !is String) continue
            val (name, descending) = decode(value) ?: continue
            val sortKey = SongSortKey.entries.firstOrNull { it.name == name } ?: continue
            put(key.removePrefix(SONG_PREFIX), SongSort(sortKey, descending))
        }
    }

    private fun readPlaylistSort(): PlaylistSort {
        val (name, descending) = decode(prefs.all[PLAYLISTS_KEY] as? String) ?: return PlaylistSort.DEFAULT
        val key = PlaylistSortKey.entries.firstOrNull { it.name == name } ?: return PlaylistSort.DEFAULT
        return PlaylistSort(key, descending)
    }

    private fun encode(name: String, descending: Boolean) = "$name:${if (descending) "d" else "a"}"

    private fun decode(value: String?): Pair<String, Boolean>? {
        val parts = value?.split(':') ?: return null
        if (parts.size != 2 || parts[1] !in setOf("a", "d")) return null
        return parts[0] to (parts[1] == "d")
    }

    companion object {
        const val FILE = "list_sort"
        private const val SONG_PREFIX = "songs/"
        private const val PLAYLISTS_KEY = "playlists"
    }
}
