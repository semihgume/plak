package app.plak.sorting

import app.plak.library.FollowedArtist
import app.plak.library.SavedAlbumSummary
import kotlinx.coroutines.flow.StateFlow

/*
 * Sorting of the saved albums and the followed artists. Like the other lists, a view only: it
 * never changes what is stored.
 */

enum class AlbumSortKey(val defaultDescending: Boolean) {
    /** When the album was saved. */
    ADDED(true),
    TITLE(false),
    ARTIST(false),
}

data class AlbumSort(val key: AlbumSortKey, val descending: Boolean = key.defaultDescending) {
    fun select(picked: AlbumSortKey): AlbumSort =
        if (picked == key) copy(descending = !descending) else AlbumSort(picked)

    companion object {
        val DEFAULT = AlbumSort(AlbumSortKey.ADDED)
    }
}

enum class ArtistSortKey(val defaultDescending: Boolean) {
    /** When the artist was followed. */
    FOLLOWED(true),
    NAME(false),
}

data class ArtistSort(val key: ArtistSortKey, val descending: Boolean = key.defaultDescending) {
    fun select(picked: ArtistSortKey): ArtistSort =
        if (picked == key) copy(descending = !descending) else ArtistSort(picked)

    companion object {
        val DEFAULT = ArtistSort(ArtistSortKey.FOLLOWED)
    }
}

/**
 * The saved albums in [sort] order; ties keep the receiver's order. Equal artists are ordered by
 * title, in the chosen direction too.
 */
fun List<SavedAlbumSummary>.sortedAlbums(
    sort: AlbumSort,
    collator: Comparator<String> = textOrder(),
): List<SavedAlbumSummary> {
    val comparator: Comparator<SavedAlbumSummary> = when (sort.key) {
        AlbumSortKey.ADDED -> compareBy { it.savedAt }
        AlbumSortKey.TITLE -> Comparator { a, b -> collator.compare(a.title, b.title) }
        AlbumSortKey.ARTIST -> Comparator<SavedAlbumSummary> { a, b -> collator.compare(a.artists, b.artists) }
            .thenComparing { a, b -> collator.compare(a.title, b.title) }
    }
    return sortedWith(if (sort.descending) comparator.reversed() else comparator)
}

/** The followed artists in [sort] order; ties keep the receiver's order. */
fun List<FollowedArtist>.sortedArtists(
    sort: ArtistSort,
    collator: Comparator<String> = textOrder(),
): List<FollowedArtist> {
    val comparator: Comparator<FollowedArtist> = when (sort.key) {
        ArtistSortKey.FOLLOWED -> compareBy { it.followedAt }
        ArtistSortKey.NAME -> Comparator { a, b -> collator.compare(a.name, b.name) }
    }
    return sortedWith(if (sort.descending) comparator.reversed() else comparator)
}

/** Where the order of the saved albums and of the followed artists is remembered; this phone only. */
interface CollectionSortPrefs {
    val albumSort: StateFlow<AlbumSort>

    fun setAlbumSort(sort: AlbumSort)

    val artistSort: StateFlow<ArtistSort>

    fun setArtistSort(sort: ArtistSort)
}
