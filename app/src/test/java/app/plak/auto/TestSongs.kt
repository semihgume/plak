package app.plak.auto

import app.plak.innertube.Song
import app.plak.library.PlaylistEntry
import app.plak.library.PlaylistSummary
import app.plak.library.PlaylistWithSongs

/** An 11-character video id made from [n]. */
internal fun vid(n: Int) = "vid${n.toString().padStart(8, '0')}"

internal fun testSong(n: Int) = Song(vid(n), "Song $n", "Artist $n", "Album $n", "3:0$n", "https://i.ytimg.com/vi/${vid(n)}/hq.jpg")

internal class FakeLibrary(
    var recent: List<Song> = emptyList(),
    var liked: List<Song> = emptyList(),
    var lists: Map<Long, Pair<String, List<Song>>> = emptyMap(),
    var downloads: List<Song> = emptyList(),
) : CarLibrary {
    override suspend fun downloaded() = downloads
    override suspend fun recentlyPlayed() = recent
    override suspend fun liked() = liked
    override suspend fun playlists() = lists.map { (id, p) ->
        PlaylistSummary(id, p.first, p.second.size, p.second.mapNotNull { it.thumbnailUrl }.take(4), 1L, 2L)
    }
    override suspend fun playlist(id: Long) = lists[id]?.let { (name, songs) ->
        PlaylistWithSongs(id, name, 1L, 2L, songs.mapIndexed { i, s -> PlaylistEntry(100L + i, i, s, 3L) })
    }
}
