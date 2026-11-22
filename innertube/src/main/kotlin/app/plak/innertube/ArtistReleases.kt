package app.plak.innertube

/**
 * The artist's own albums, singles and EPs as its page shows them: the items of its discography
 * shelves ("Albums", "Singles & EPs"), in page order, each once.
 *
 * A shelf counts when its full list is a discography grid ([ShelfMore.Albums]), or, for a shelf
 * without one (a short discography), when it holds only albums that name no artist: on an artist
 * page the artist's own releases leave the artist out, while albums of others ("Appears on") name
 * theirs. Shelf titles are translated, so they are not looked at.
 *
 * What the page carries (measured 2026-11-22): at most 10 items per shelf, with a year but no
 * date. The "Albums" shelf's items have no [AlbumItem.type] (the shelf says what they are); the
 * "Singles & EPs" shelf's say "Single" or "EP". The service orders a shelf newest first within a
 * group but can put older studio albums before newer live or remix albums, so callers that want
 * the newest sort by year themselves.
 */
fun ArtistPage.releases(): List<AlbumItem> =
    shelves.filter(::isDiscographyShelf)
        .flatMap { shelf -> shelf.items.filterIsInstance<AlbumItem>() }
        .distinctBy { it.browseId }

private fun isDiscographyShelf(shelf: Shelf): Boolean =
    shelf.more is ShelfMore.Albums ||
        shelf.items.all { it is AlbumItem && it.artists.isBlank() }
