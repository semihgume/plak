package app.plak.innertube

/*
 * The browsable catalog: what search tabs, album, artist and playlist pages and the home page
 * return. Everything here is anonymous; nothing depends on an account.
 *
 * Texts such as "Album", "65.2M monthly audience" or "12 songs • 49 minutes" come from the
 * service in the request language and are for display only. Never branch on them.
 */

/** Anything a catalog list can hold: a [Song], an [AlbumItem], an [ArtistItem] or a [PlaylistItem]. */
sealed interface CatalogItem

data class AlbumItem(
    /** `MPREb_…`; opens the album with [CatalogApi.album]. */
    val browseId: String,
    val title: String,
    /** Display text such as "JAY-Z & Kanye West"; empty where the context implies it (an artist's own page). */
    val artists: String,
    val year: String?,
    /** "Album", "Single" or "EP" as the service words it. */
    val type: String?,
    val thumbnailUrl: String?,
) : CatalogItem

data class ArtistItem(
    /** `UC…`; opens the artist with [CatalogApi.artist]. */
    val browseId: String,
    val name: String,
    /** Audience or subscriber text, when given. */
    val subtitle: String?,
    val thumbnailUrl: String?,
) : CatalogItem

/** A playlist of the service (not one of the user's own, which live in the app's library). */
data class PlaylistItem(
    /** Without the `VL` prefix (`PL…`, `RDCLAK5uy_…`, `OLAK5uy_…`); opens with [CatalogApi.playlist]. */
    val playlistId: String,
    val title: String,
    /** Owner, views or song count as one display text, when given; the service's own name is left out. */
    val subtitle: String?,
    val thumbnailUrl: String?,
) : CatalogItem

enum class SearchFilter { SONGS, ALBUMS, ARTISTS, FEATURED_PLAYLISTS, COMMUNITY_PLAYLISTS }

/**
 * One page of search results. All [items] are of the kind the filter asked for.
 * [continuation] is null when there is nothing more. Later pages can repeat items of earlier
 * ones; the caller removes duplicates.
 */
data class SearchPage(
    val items: List<CatalogItem>,
    val continuation: String?,
    /** Set when the service searched for a corrected spelling instead of the query as typed. */
    val correctedQuery: String? = null,
)

/** What to show while the user types: completed [queries] to run, and direct hits to open or play. */
data class SearchSuggestions(val queries: List<String>, val items: List<CatalogItem>)

data class AlbumPage(
    val browseId: String,
    val title: String,
    val artists: String,
    /** Browse id of the first linked artist; null for compilations ("Various Artists"). */
    val artistId: String?,
    val type: String?,
    val year: String?,
    /** Song count and total length as one display text, e.g. "12 songs • 49 minutes". */
    val summary: String?,
    val description: String?,
    val thumbnailUrl: String?,
    /**
     * Every song is complete on its own: it carries the album title, the album cover as its
     * thumbnail, [Song.albumId], and the album's artists where its row names none.
     */
    val songs: List<Song>,
    /**
     * The album's audio playlist (`OLAK5uy_…`), from the header's play button; null when the
     * page did not carry one. The service's own share link for an album points at it.
     */
    val audioPlaylistId: String? = null,
)

/** Where the full list behind a shortened [Shelf] is. */
sealed interface ShelfMore {
    /** A playlist page: open with [CatalogApi.playlist], passing [params] along. */
    data class Playlist(val playlistId: String, val params: String?) : ShelfMore

    /** A grid of albums: load with [CatalogApi.artistAlbums]. */
    data class Albums(val browseId: String, val params: String?) : ShelfMore

    /** Another mood or genre category (a mood page's sub-category): open with [CatalogApi.moodCategory]. */
    data class Category(val params: String) : ShelfMore

    /**
     * A page of cards of any kind, such as all new albums or all new music videos: load with
     * [CatalogApi.cardGrid].
     */
    data class Grid(val browseId: String, val params: String?) : ShelfMore
}

/**
 * A titled group of items on an artist page, the home page or a [ShelvesPage]. [items] is never
 * empty and can mix kinds. [title] is empty only for the untitled grids of a [ShelvesPage]. [more] is null when the shelf is complete or its full list is not one we can open.
 */
data class Shelf(val title: String, val items: List<CatalogItem>, val more: ShelfMore? = null)

data class ArtistPage(
    val browseId: String,
    val name: String,
    /** Audience or subscriber text, when given. */
    val subtitle: String?,
    val description: String?,
    /** A wide banner (about 2.4:1), not a square. */
    val thumbnailUrl: String?,
    /** In page order: usually top songs first, then albums, singles, videos, playlists, similar artists. */
    val shelves: List<Shelf>,
)

data class PlaylistPage(
    val playlistId: String,
    /**
     * Empty when the page has no header: the `OLAK5uy_…` audio playlist of an album comes
     * without title, owner, summary or cover; the caller supplies its own (e.g. the album's).
     */
    val title: String,
    /** Null when there is none or the playlist is the service's own. */
    val owner: String?,
    /** Song count, views and length as one display text; its count can disagree with what is served. */
    val summary: String?,
    val description: String?,
    val thumbnailUrl: String?,
    /** Playable songs only, in playlist order. */
    val songs: List<Song>,
    /** Rows of this page that the service marks as unavailable; they are left out of [songs]. */
    val unavailableCount: Int,
    /** For [CatalogApi.playlistContinuation]; null when [songs] is the whole playlist. */
    val continuation: String?,
)

/** A later page of a playlist; see [PlaylistPage]. */
data class SongsPage(val songs: List<Song>, val unavailableCount: Int, val continuation: String?)

/** Recommendations for an anonymous listener. The shelves differ from one request to the next. */
data class HomePage(val shelves: List<Shelf>, val continuation: String?)

/**
 * A page that is only a list of shelves, with its own title: a mood or genre category, the
 * charts, the new releases. Some of its shelves can have an empty title (an untitled grid).
 */
data class ShelvesPage(val title: String, val shelves: List<Shelf>)

/**
 * One button of the moods & genres index. The list is regional and seasonal (it follows where
 * the request comes from, not the request's region), so it is never hard-coded.
 */
data class MoodCategory(
    val title: String,
    /** Opens the category with [CatalogApi.moodCategory]; the same in every language. */
    val params: String,
    /** The colour of the button's stripe as ARGB, when given. */
    val stripeColor: Int?,
)

/** A titled group of the index, such as "Moods & moments" or "Genres". [categories] is never empty. */
data class MoodSection(val title: String, val categories: List<MoodCategory>)

data class MoodsPage(val title: String, val sections: List<MoodSection>)

/**
 * The catalog requests of [InnerTube], as an interface so that callers can be tested with a fake.
 * Every function throws an [InnerTubeException] on failure ([NetworkException] when the service
 * could not be reached, [ParseException] when its answer was not understood).
 */
interface CatalogApi {
    suspend fun search(query: String, filter: SearchFilter): SearchPage

    /** The page after the one that returned [continuation]; its items are of the same kind. */
    suspend fun searchContinuation(continuation: String): SearchPage

    /** Suggestions for the text typed so far. */
    suspend fun searchSuggestions(input: String): SearchSuggestions

    suspend fun album(browseId: String): AlbumPage

    suspend fun artist(browseId: String): ArtistPage

    /** The full album or singles list behind a shelf of an artist page. */
    suspend fun artistAlbums(more: ShelfMore.Albums): List<AlbumItem>

    /** First page (up to 100 songs) of a playlist. [params] comes from [ShelfMore.Playlist] when opened from a shelf. */
    suspend fun playlist(playlistId: String, params: String? = null): PlaylistPage

    suspend fun playlistContinuation(continuation: String): SongsPage

    suspend fun home(): HomePage

    /** More shelves of the home page; its `continuation` is null on the last page. */
    suspend fun homeContinuation(continuation: String): HomePage

    /** The index of moods and genres. */
    suspend fun moodsAndGenres(): MoodsPage

    /** The shelves of one mood or genre, from [MoodCategory.params] or [ShelfMore.Category.params]. */
    suspend fun moodCategory(params: String): ShelvesPage

    /** The charts of the country the service picks for the listener (it goes by where the request comes from). */
    suspend fun charts(): ShelvesPage

    suspend fun newReleases(): ShelvesPage

    /** Every card behind a [ShelfMore.Grid]: items of any kind, in page order. */
    suspend fun cardGrid(more: ShelfMore.Grid): List<CatalogItem>
}
