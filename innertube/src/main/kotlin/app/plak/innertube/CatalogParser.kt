package app.plak.innertube

import app.plak.innertube.CatalogItemParser.bestThumbnail
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * Turns `search`, `music/get_search_suggestions` and `browse` responses into the pages of
 * [CatalogApi]. Strict about the page structure (an unrecognised shape is a [ParseException]),
 * tolerant about items (one that cannot be understood is skipped, a missing field becomes null).
 * Containers are found by renderer key, not by their position in an array.
 *
 * Exception messages never include ids, titles or tokens: they end up in diagnostics.
 */
internal object CatalogParser {

    // ----------------------------------------------------------------------------- search

    /**
     * A first search page (`contents.tabbedSearchResultsRenderer`) or a continuation page
     * (`continuationContents.musicShelfContinuation`). With a [filter], items of another kind are
     * dropped. A first page without a results shelf (nothing found) is an empty page.
     */
    fun searchPage(root: JsonObject, filter: SearchFilter? = null): SearchPage {
        root.obj("continuationContents")?.obj("musicShelfContinuation")?.let { shelf ->
            return shelfPage(shelf, filter, correctedQuery = null)
        }
        val tabs = root.obj("contents")?.obj("tabbedSearchResultsRenderer")?.arr("tabs")
            ?: throw ParseException("Search response has neither a result list nor a continuation")
        val sections = tabs.objs().firstNotNullOfOrNull {
            it.obj("tabRenderer")?.obj("content")?.obj("sectionListRenderer")?.arr("contents")
        }?.objs() ?: throw ParseException("Search response has no section list")
        // A misspelled query puts a did-you-mean section before the shelf; the results are
        // already for the corrected query.
        val corrected = sections.flatMap { it.obj("itemSectionRenderer")?.arr("contents").objs() }
            .firstNotNullOfOrNull { it.obj("didYouMeanRenderer") }
            ?.let {
                it.obj("correctedQueryEndpoint")?.obj("searchEndpoint")?.str("query").nonBlank()
                    ?: it.obj("correctedQuery").text()
            }
        val shelf = sections.firstNotNullOfOrNull { it.obj("musicShelfRenderer") }
            ?: return SearchPage(emptyList(), null, corrected)
        return shelfPage(shelf, filter, corrected)
    }

    private fun shelfPage(shelf: JsonObject, filter: SearchFilter?, correctedQuery: String?): SearchPage {
        val items = shelf.arr("contents").objs()
            .mapNotNull { it.obj("musicResponsiveListItemRenderer")?.let { row -> CatalogItemParser.row(row) } }
            .filter { filter == null || it.matches(filter) }
        // A page without items ends the list even if it carries a token.
        val continuation = if (items.isEmpty()) null else nextContinuation(shelf.arr("continuations"))
        return SearchPage(items, continuation, correctedQuery)
    }

    private fun CatalogItem.matches(filter: SearchFilter): Boolean = when (filter) {
        SearchFilter.SONGS -> this is Song
        SearchFilter.ALBUMS -> this is AlbumItem
        SearchFilter.ARTISTS -> this is ArtistItem
        SearchFilter.FEATURED_PLAYLISTS, SearchFilter.COMMUNITY_PLAYLISTS -> this is PlaylistItem
    }

    /**
     * `contents[]` holds sections of `searchSuggestionRenderer`s (queries) and of list rows
     * (direct hits). A response without `contents` means there is nothing to suggest.
     */
    fun searchSuggestions(root: JsonObject): SearchSuggestions {
        val contents = root["contents"] ?: return SearchSuggestions(emptyList(), emptyList())
        val sections = (contents as? JsonArray)?.objs()
            ?: throw ParseException("Suggestion response contents is not a list")
        val entries = sections.flatMap { it.obj("searchSuggestionsSectionRenderer")?.arr("contents").objs() }
        val queries = entries.mapNotNull { entry ->
            entry.obj("searchSuggestionRenderer")?.let {
                it.obj("navigationEndpoint")?.obj("searchEndpoint")?.str("query").nonBlank()
                    ?: it.obj("suggestion").text()
            }
        }.distinct()
        val items = entries.mapNotNull { entry ->
            entry.obj("musicResponsiveListItemRenderer")?.let { CatalogItemParser.row(it, typePrefixed = true) }
        }
        return SearchSuggestions(queries, items)
    }

    // ------------------------------------------------------------------------------ album

    fun album(root: JsonObject, browseId: String): AlbumPage {
        val layout = root.obj("contents")?.obj("twoColumnBrowseResultsRenderer")
            ?: throw ParseException("Album response has no two-column layout")
        val header = tabSections(layout.arr("tabs")).firstNotNullOfOrNull { it.obj("musicResponsiveHeaderRenderer") }
            ?: throw ParseException("Album response has no header")
        val shelf = secondarySections(layout).firstNotNullOfOrNull { it.obj("musicShelfRenderer") }
            ?: throw ParseException("Album response has no track list")

        val title = header.obj("title").text().orEmpty()
        val artistRuns = header.obj("straplineTextOne").runList()
        val artists = artistRuns.joinText().trim()
        val artistId = artistRuns.firstOrNull(CatalogItemParser::isArtistRun)
            ?.browseEndpoint()?.str("browseId").nonBlank()
        val (year, type) = CatalogItemParser.yearAndType(CatalogItemParser.fields(header.obj("subtitle").runList()))
        val thumbnail = bestThumbnail(header.obj("thumbnail"))

        // Track rows have no cover and leave the artist column empty when it is the album's.
        val songs = shelf.arr("contents").objs()
            .mapNotNull { it.obj("musicResponsiveListItemRenderer")?.let(CatalogItemParser::songRow) }
            .map { song ->
                val ownArtists = song.artists.isNotBlank()
                song.copy(
                    album = title.nonBlank() ?: song.album,
                    albumId = browseId,
                    thumbnailUrl = thumbnail ?: song.thumbnailUrl,
                    artists = if (ownArtists) song.artists else artists,
                    artistId = if (ownArtists) song.artistId else artistId,
                )
            }
        return AlbumPage(
            browseId = browseId,
            title = title,
            artists = artists,
            artistId = artistId,
            type = type,
            year = year,
            summary = header.obj("secondSubtitle").text(),
            description = description(header),
            thumbnailUrl = thumbnail,
            songs = songs,
            audioPlaylistId = header.arr("buttons").objs().firstNotNullOfOrNull {
                it.obj("musicPlayButtonRenderer")?.obj("playNavigationEndpoint")
                    ?.obj("watchPlaylistEndpoint")?.str("playlistId").nonBlank()
            },
        )
    }

    // ----------------------------------------------------------------------------- artist

    fun artist(root: JsonObject, browseId: String): ArtistPage {
        val sections = singleColumnSections(root)
            ?: throw ParseException("Artist response has no section list")
        val headers = root.obj("header")
        // Every artist measured used the immersive header; the visual one is said to exist too.
        val header = headers?.obj("musicImmersiveHeaderRenderer") ?: headers?.obj("musicVisualHeaderRenderer")
            ?: throw ParseException("Artist response has no header")
        return ArtistPage(
            browseId = browseId,
            name = header.obj("title").text().orEmpty(),
            subtitle = header.obj("monthlyListenerCount").text()
                ?: header.obj("subscriptionButton")?.obj("subscribeButtonRenderer")
                    ?.obj("longSubscriberCountText").text(),
            description = header.obj("description").text(),
            thumbnailUrl = bestThumbnail(header.obj("thumbnail")),
            shelves = sections.mapNotNull(CatalogItemParser::shelf),
        )
    }

    /** The grid behind an artist's "Albums" or "Singles & EPs" shelf. */
    fun artistAlbums(root: JsonObject): List<AlbumItem> {
        val sections = singleColumnSections(root)
            ?: throw ParseException("Discography response has no section list")
        return sections.flatMap { it.obj("gridRenderer")?.arr("items").objs() }
            .mapNotNull { it.obj("musicTwoRowItemRenderer")?.let(CatalogItemParser::card) as? AlbumItem }
    }

    // --------------------------------------------------------------------------- playlist

    /**
     * Two shapes: the usual two-column page (header in the tab, tracks in `secondaryContents`;
     * the header is missing altogether on `VLOLAK5uy_…` pages), and the single-column page of an
     * artist's "all songs" list opened with `params` (title in `header.musicHeaderRenderer`).
     * Tracks are paged by the `continuationItemRenderer` at the end of the track list; the
     * section list's own continuation leads to related playlists and is ignored.
     */
    fun playlist(root: JsonObject, playlistId: String): PlaylistPage {
        val contents = root.obj("contents")
        val twoColumn = contents?.obj("twoColumnBrowseResultsRenderer")
        val header: JsonObject?
        val sections: List<JsonObject>
        if (twoColumn != null) {
            header = tabSections(twoColumn.arr("tabs")).firstNotNullOfOrNull { it.obj("musicResponsiveHeaderRenderer") }
            sections = secondarySections(twoColumn)
        } else {
            header = null
            sections = singleColumnSections(root) ?: throw ParseException("Playlist response has no known layout")
        }
        val shelf = sections.firstNotNullOfOrNull { it.obj("musicPlaylistShelfRenderer") }
            ?: throw ParseException("Playlist response has no track list")
        val rows = rows(shelf.arr("contents"))
        return PlaylistPage(
            playlistId = playlistId,
            title = header?.obj("title").text()
                ?: root.obj("header")?.obj("musicHeaderRenderer")?.obj("title").text()
                ?: "",
            owner = (
                header?.obj("facepile")?.obj("avatarStackViewModel")?.obj("text")?.str("content").nonBlank()
                    ?: header?.obj("straplineTextOne").text()
                ).takeUnless(CatalogItemParser::isServiceName),
            summary = header?.obj("secondSubtitle").text(),
            description = header?.let(::description),
            thumbnailUrl = bestThumbnail(header?.obj("thumbnail"))
                ?: bestThumbnail(root.obj("microformat")?.obj("microformatDataRenderer")?.obj("thumbnail")),
            songs = rows.songs,
            unavailableCount = rows.unavailable,
            continuation = rows.continuation,
        )
    }

    /** `onResponseReceivedActions[].appendContinuationItemsAction.continuationItems`. */
    fun playlistContinuation(root: JsonObject): SongsPage {
        val actions = root.arr("onResponseReceivedActions").objs()
            .mapNotNull { it.obj("appendContinuationItemsAction") }
        if (actions.isEmpty()) throw ParseException("Playlist continuation has no items to append")
        val rows = actions.map { rows(it.arr("continuationItems")) }
        return SongsPage(
            songs = rows.flatMap { it.songs },
            unavailableCount = rows.sumOf { it.unavailable },
            continuation = rows.firstNotNullOfOrNull { it.continuation },
        )
    }

    private class Rows(val songs: List<Song>, val unavailable: Int, val continuation: String?)

    private fun rows(items: JsonArray?): Rows {
        val songs = mutableListOf<Song>()
        var unavailable = 0
        var continuation: String? = null
        for (entry in items.objs()) {
            entry.obj("musicResponsiveListItemRenderer")?.let { row ->
                if (CatalogItemParser.isGreyedOut(row)) unavailable++
                else CatalogItemParser.songRow(row)?.let(songs::add)
            }
            entry.obj("continuationItemRenderer")?.let {
                continuation = it.obj("continuationEndpoint")?.obj("continuationCommand")?.str("token").nonBlank()
                    ?: continuation
            }
        }
        // A page that brought nothing ends the list even if it carries a token.
        if (songs.isEmpty() && unavailable == 0) continuation = null
        return Rows(songs, unavailable, continuation)
    }

    // ------------------------------------------------------------------------------- home

    fun home(root: JsonObject): HomePage {
        val list = singleColumnSectionList(root) ?: throw ParseException("Home response has no section list")
        return homePage(list)
    }

    /**
     * `continuationContents.sectionListContinuation`. Without a visitor id the service answers
     * a continuation with only the empty tab shell (measured 2026-11-21); that is the end.
     */
    fun homeContinuation(root: JsonObject): HomePage {
        root.obj("continuationContents")?.obj("sectionListContinuation")?.let { return homePage(it) }
        if (root.obj("contents")?.obj("singleColumnBrowseResultsRenderer") != null) return HomePage(emptyList(), null)
        throw ParseException("Home continuation has no section list")
    }

    private fun homePage(list: JsonObject): HomePage {
        val shelves = list.arr("contents").objs().mapNotNull(CatalogItemParser::shelf)
        return HomePage(shelves, nextContinuation(list.arr("continuations")))
    }

    // -------------------------------------------------------- moods, charts, new releases

    /**
     * The moods & genres index: `gridRenderer`s of `musicNavigationButtonRenderer`s, each a
     * category with its label, stripe colour and `params`. A button that leads anywhere else is
     * skipped, as is a section without buttons.
     */
    fun moodsAndGenres(root: JsonObject): MoodsPage {
        val sections = singleColumnSections(root)
            ?: throw ParseException("Moods response has no section list")
        val groups = sections.mapNotNull { section ->
            val grid = section.obj("gridRenderer") ?: return@mapNotNull null
            val categories = grid.arr("items").objs().mapNotNull { it.obj("musicNavigationButtonRenderer")?.let(::moodButton) }
            if (categories.isEmpty()) return@mapNotNull null
            MoodSection(grid.obj("header")?.obj("gridHeaderRenderer")?.obj("title").text().orEmpty(), categories)
        }
        return MoodsPage(pageTitle(root).orEmpty(), groups)
    }

    private fun moodButton(button: JsonObject): MoodCategory? {
        val browse = button.obj("clickCommand")?.obj("browseEndpoint") ?: return null
        if (browse.str("browseId") != CatalogItemParser.MOOD_CATEGORY_BROWSE_ID) return null
        val params = browse.str("params").nonBlank() ?: return null
        val title = button.obj("buttonText").text() ?: return null
        // An unsigned 32-bit ARGB value written as a decimal number.
        val color = (button.obj("solid")?.get("leftStripeColor") as? JsonPrimitive)?.longOrNull
            ?.takeIf { it in 0..0xFFFFFFFFL }?.toInt()
        return MoodCategory(title, params, color)
    }

    /**
     * A page of carousels and card grids under a `musicHeaderRenderer` title: a mood or genre
     * category, the charts, the new releases. Shelves of kinds we do not model (the charts'
     * country menu, podcasts) are left out; a page can end up without shelves.
     */
    fun shelvesPage(root: JsonObject): ShelvesPage {
        val sections = singleColumnSections(root)
            ?: throw ParseException("Shelves response has no section list")
        val shelves = sections.mapNotNull { CatalogItemParser.shelf(it) ?: CatalogItemParser.gridShelf(it) }
        return ShelvesPage(pageTitle(root).orEmpty(), shelves)
    }

    /** All cards of the grids of a page (the new albums or new music videos), any kind, in order. */
    fun cardGrid(root: JsonObject): List<CatalogItem> {
        val sections = singleColumnSections(root)
            ?: throw ParseException("Grid response has no section list")
        return sections.flatMap { CatalogItemParser.gridShelf(it)?.items.orEmpty() }
    }

    private fun pageTitle(root: JsonObject): String? =
        root.obj("header")?.obj("musicHeaderRenderer")?.obj("title").text()

    // ---------------------------------------------------------------------------- helpers

    private fun nextContinuation(continuations: JsonArray?): String? =
        continuations.objs().firstNotNullOfOrNull { it.obj("nextContinuationData")?.str("continuation").nonBlank() }

    private fun description(header: JsonObject): String? =
        header.obj("description")?.obj("musicDescriptionShelfRenderer")?.obj("description").text()

    /** `tabs[].tabRenderer.content.sectionListRenderer.contents[]` of every tab. */
    private fun tabSections(tabs: JsonArray?): List<JsonObject> =
        tabs.objs().flatMap { it.obj("tabRenderer")?.obj("content")?.obj("sectionListRenderer")?.arr("contents").objs() }

    private fun secondarySections(layout: JsonObject): List<JsonObject> =
        layout.obj("secondaryContents")?.obj("sectionListRenderer")?.arr("contents").objs()

    private fun singleColumnSectionList(root: JsonObject): JsonObject? =
        root.obj("contents")?.obj("singleColumnBrowseResultsRenderer")?.arr("tabs").objs()
            .firstNotNullOfOrNull { it.obj("tabRenderer")?.obj("content")?.obj("sectionListRenderer") }

    private fun singleColumnSections(root: JsonObject): List<JsonObject>? =
        singleColumnSectionList(root)?.let { list -> list.arr("contents")?.objs() }
}
