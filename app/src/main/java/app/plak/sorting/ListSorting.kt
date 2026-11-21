package app.plak.sorting

import app.plak.innertube.Song
import app.plak.library.PlayStats
import app.plak.library.PlaylistSummary
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/*
 * Sorting and filtering of the library's lists. Everything here is a view: it never changes what
 * is stored, and the order a playlist was arranged in by hand comes back with SongSortKey.CUSTOM.
 */

enum class SongSortKey(
    /** The direction a key starts with when it is picked: newest, most played and largest first. */
    val defaultDescending: Boolean,
) {
    /** The list's own order (a playlist as arranged by hand). Has no direction. */
    CUSTOM(false),

    /** When the song was added to this list (liked, downloaded, put into the playlist). */
    ADDED(true),
    TITLE(false),
    ARTIST(false),
    ALBUM(false),
    DURATION(false),
    PLAY_COUNT(true),
    LAST_PLAYED(true),

    /** Size on disk; only lists that know it offer this. */
    SIZE(true),
}

data class SongSort(val key: SongSortKey, val descending: Boolean = key.defaultDescending) {
    /** Picking the current key again flips its direction; picking another starts with that key's default. */
    fun select(picked: SongSortKey): SongSort =
        if (picked == key && picked != SongSortKey.CUSTOM) copy(descending = !descending) else SongSort(picked)
}

/** A list of songs that can be sorted: which keys it offers and how it comes when nothing was chosen. */
sealed class SongListId(val storageKey: String, val keys: List<SongSortKey>, val default: SongSort) {
    data object Liked : SongListId(
        "liked",
        listOf(
            SongSortKey.ADDED, SongSortKey.TITLE, SongSortKey.ARTIST, SongSortKey.ALBUM, SongSortKey.DURATION,
            SongSortKey.PLAY_COUNT, SongSortKey.LAST_PLAYED,
        ),
        SongSort(SongSortKey.ADDED),
    )

    data object Downloads : SongListId(
        "downloads",
        listOf(
            SongSortKey.ADDED, SongSortKey.TITLE, SongSortKey.ARTIST, SongSortKey.ALBUM, SongSortKey.DURATION,
            SongSortKey.SIZE, SongSortKey.PLAY_COUNT, SongSortKey.LAST_PLAYED,
        ),
        SongSort(SongSortKey.ADDED),
    )

    data object Recent : SongListId(
        "recent",
        listOf(
            SongSortKey.LAST_PLAYED, SongSortKey.PLAY_COUNT, SongSortKey.TITLE, SongSortKey.ARTIST,
            SongSortKey.ALBUM, SongSortKey.DURATION,
        ),
        SongSort(SongSortKey.LAST_PLAYED),
    )

    data class Playlist(val id: Long) : SongListId(
        "playlist:$id",
        listOf(
            SongSortKey.CUSTOM, SongSortKey.ADDED, SongSortKey.TITLE, SongSortKey.ARTIST, SongSortKey.ALBUM,
            SongSortKey.DURATION, SongSortKey.PLAY_COUNT, SongSortKey.LAST_PLAYED,
        ),
        SongSort(SongSortKey.CUSTOM),
    )
}

/**
 * Sorts a list whose elements are, or wrap, songs. The receiver must be in the list's own order;
 * that order is what [SongSortKey.CUSTOM] returns and what breaks every tie, so the result is
 * the same each time.
 *
 * - A value that is missing (no album, no readable duration, no size, never played for
 *   [SongSortKey.LAST_PLAYED]) puts the song at the end in both directions. A song that was
 *   never played has a play count of zero, which is a value like any other.
 * - Text is compared with [collator]; equal artists are ordered by title.
 *
 * @param added a number that is larger the later the element was added; it gets the element's
 *   index in the receiver, for lists that only know their order (see [newestFirst]).
 * @param bytes size on disk, for [SongSortKey.SIZE].
 */
fun <T> List<T>.sortedSongs(
    sort: SongSort,
    song: (T) -> Song,
    added: (index: Int, item: T) -> Long,
    stats: Map<String, PlayStats> = emptyMap(),
    bytes: (T) -> Long? = { null },
    collator: Comparator<String> = textOrder(),
): List<T> {
    if (sort.key == SongSortKey.CUSTOM || size < 2) return this
    val rows = mapIndexed { index, item -> Row(index, item, song(item)) }
    val sign = if (sort.descending) -1 else 1
    fun <K : Any> by(order: Comparator<K>, key: (Row<T>) -> K?): Comparator<Row<T>> = Comparator { a, b ->
        val x = key(a)
        val y = key(b)
        when {
            x == null && y == null -> 0
            x == null -> 1
            y == null -> -1
            else -> sign * order.compare(x, y)
        }
    }
    val numbers = naturalOrder<Long>()
    val comparator: Comparator<Row<T>> = when (sort.key) {
        SongSortKey.CUSTOM -> return this
        SongSortKey.ADDED -> by(numbers) { added(it.index, it.item) }
        SongSortKey.TITLE -> by(collator) { it.song.title }
        SongSortKey.ARTIST -> by(collator) { it.song.artists.ifBlank { null } }
            .thenComparing(by(collator) { it.song.title })
        SongSortKey.ALBUM -> by(collator) { it.song.album?.ifBlank { null } }
        SongSortKey.DURATION -> by(numbers) { parseDurationSeconds(it.song.durationText) }
        SongSortKey.PLAY_COUNT -> by(numbers) { (stats[it.song.videoId]?.plays ?: 0).toLong() }
        SongSortKey.LAST_PLAYED -> by(numbers) { stats[it.song.videoId]?.lastPlayedAt }
        SongSortKey.SIZE -> by(numbers) { bytes(it.item) }
    }
    // sortedWith is stable, so ties stay in the list's own order in both directions.
    return rows.sortedWith(comparator).map { it.item }
}

private class Row<T>(val index: Int, val item: T, val song: Song)

/** For [sortedSongs]' `added` when the list comes newest first and has no dates of its own. */
fun newestFirst(size: Int): (Int, Any?) -> Long = { index, _ -> (size - index).toLong() }

/** Seconds of a duration written as `m:ss` or `h:mm:ss`; null when [text] is not one. */
fun parseDurationSeconds(text: String?): Long? {
    val parts = text?.trim()?.split(':') ?: return null
    if (parts.size !in 2..3) return null
    var total = 0L
    for (part in parts) {
        if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return null
        total = total * 60 + part.toLong()
    }
    return total
}

/**
 * Text order for [locale]: letters sort the way that language's alphabet has them (in Turkish
 * "ç" follows "c" and "ı" comes before "i"), ignoring case.
 */
fun textOrder(locale: Locale = Locale.getDefault()): Comparator<String> {
    val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
    return Comparator { a, b -> collator.compare(a, b) }
}

/**
 * [text] reduced to what a search should compare: lower case, without accents, and with the
 * Turkish dotless and dotted i folded into "i", so "simarik" finds "Şımarık".
 */
fun foldForSearch(text: String): String {
    val plain = Normalizer.normalize(text.replace('ı', 'i'), Normalizer.Form.NFD)
    return buildString(plain.length) {
        for (c in plain) if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) append(c)
    }.lowercase(Locale.ROOT)
}

/**
 * The elements whose song matches [query]: every word of the query must occur in the title,
 * the artists or the album (see [foldForSearch]). A blank query keeps everything. Order is kept.
 */
fun <T> List<T>.filterSongs(query: String, song: (T) -> Song): List<T> {
    val words = foldForSearch(query).split(' ', '\t', '\n').filter { it.isNotEmpty() }
    if (words.isEmpty()) return this
    return filter { item ->
        val s = song(item)
        val haystack = foldForSearch(listOfNotNull(s.title, s.artists, s.album).joinToString("\n"))
        words.all { it in haystack }
    }
}

enum class PlaylistSortKey(val defaultDescending: Boolean) {
    /** Last changed (renamed, songs added, removed or moved). */
    UPDATED(true),
    CREATED(true),
    NAME(false),
    SONG_COUNT(true),
}

data class PlaylistSort(val key: PlaylistSortKey, val descending: Boolean = key.defaultDescending) {
    fun select(picked: PlaylistSortKey): PlaylistSort =
        if (picked == key) copy(descending = !descending) else PlaylistSort(picked)

    companion object {
        val DEFAULT = PlaylistSort(PlaylistSortKey.UPDATED)
    }
}

/** The user's playlists in [sort] order; ties keep the receiver's order. */
fun List<PlaylistSummary>.sortedPlaylists(
    sort: PlaylistSort,
    collator: Comparator<String> = textOrder(),
): List<PlaylistSummary> {
    val comparator: Comparator<PlaylistSummary> = when (sort.key) {
        PlaylistSortKey.UPDATED -> compareBy { it.updatedAt }
        PlaylistSortKey.CREATED -> compareBy { it.createdAt }
        PlaylistSortKey.NAME -> Comparator { a, b -> collator.compare(a.name, b.name) }
        PlaylistSortKey.SONG_COUNT -> compareBy { it.songCount }
    }
    return sortedWith(if (sort.descending) comparator.reversed() else comparator)
}

/**
 * Where the chosen order of each list is remembered. Only on this phone: it is not part of the
 * library backup. A list nothing was chosen for has its [SongListId.default].
 */
interface ListSortPrefs {
    fun songSort(list: SongListId): kotlinx.coroutines.flow.Flow<SongSort>

    /** The current value, for callers that cannot collect (Android Auto browsing). */
    fun currentSongSort(list: SongListId): SongSort

    fun setSongSort(list: SongListId, sort: SongSort)

    /** The order of the list of playlists itself. */
    val playlistSort: kotlinx.coroutines.flow.StateFlow<PlaylistSort>

    fun setPlaylistSort(sort: PlaylistSort)

    /** Drops what was remembered for a playlist that no longer exists. */
    fun forgetPlaylist(id: Long)
}
