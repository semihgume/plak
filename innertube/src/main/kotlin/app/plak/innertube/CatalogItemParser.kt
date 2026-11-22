package app.plak.innertube

import kotlinx.serialization.json.JsonObject

/**
 * Turns the two item renderers of YouTube Music into [CatalogItem]s, and carousels and list
 * shelves into [Shelf]s.
 *
 * - `musicResponsiveListItemRenderer` ("row"): `flexColumns[0]` is the title, `flexColumns[1..]`
 *   the details. Rows that open a page carry `navigationEndpoint.browseEndpoint`; song rows do not.
 * - `musicTwoRowItemRenderer` ("card"): `title`, `subtitle`, and a `navigationEndpoint` that is a
 *   `browseEndpoint` (album, artist, playlist) or a `watchEndpoint` (song or video card).
 *
 * Kinds are told apart by `pageType`, browse id prefix and renderer key, never by label text: the
 * labels ("Album", "Song", "Single", shelf titles) are translated into the request language.
 *
 * Detail texts are `runs` in which a run reading `" • "` separates fields; a field can hold several
 * runs (artists joined by `", "` and `" & "`). Each item that cannot be understood becomes null so
 * that the caller can skip it.
 */
internal object CatalogItemParser {
    private val DURATION = Regex("""^\d+(:\d\d)+$""")
    private val YEAR = Regex("""^\d{4}$""")
    private const val GREY_OUT = "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT"
    /**
     * "YouTube Music" is the same in every language; the charts owner is translated, and
     * "YouTube Listeleri" is its Turkish name (measured 2026-11-22). Other languages' names of
     * it are not known and still show.
     */
    private val SERVICE_NAMES = setOf("YouTube Music", "YouTube Charts", "YouTube Listeleri")

    /** The browse id of every mood and genre category page; the category itself is in `params`. */
    const val MOOD_CATEGORY_BROWSE_ID = "FEmusic_moods_and_genres_category"

    /** `FEmusic_new_releases_albums` and `FEmusic_new_releases_videos`, the grids behind the new releases page. */
    private const val NEW_RELEASES_GRID_PREFIX = "FEmusic_new_releases_"

    private enum class Kind { ALBUM, ARTIST, PLAYLIST }

    /** Whether the service shows this row or card greyed out, i.e. as not playable. */
    fun isGreyedOut(item: JsonObject): Boolean = item.str("musicItemRendererDisplayPolicy") == GREY_OUT

    /**
     * A list row of any kind. [typePrefixed] says that the first detail field is a type word
     * ("Song • Tarkan • 240M plays"), as in search suggestions; it is then not taken for the artist.
     */
    fun row(item: JsonObject, typePrefixed: Boolean = false): CatalogItem? {
        if (isGreyedOut(item)) return null
        val browse = item.obj("navigationEndpoint")?.obj("browseEndpoint")
            ?: return songRow(item, typePrefixed)
        val columns = columns(item)
        val title = columns.getOrNull(0).orEmpty().joinText().trim().nonBlank() ?: return null
        val details = fields(columns.getOrNull(1).orEmpty())
        val thumbnail = bestThumbnail(item.obj("thumbnail"))
        return browseItem(browse, title, details, thumbnail)
    }

    /** A list row that plays a song or video; null when it has no video id or title, or is greyed out. */
    fun songRow(item: JsonObject, typePrefixed: Boolean = false): Song? {
        if (isGreyedOut(item)) return null
        val columns = columns(item)
        val titleRuns = columns.getOrNull(0).orEmpty()
        val videoId = item.obj("playlistItemData")?.str("videoId").nonBlank()
            ?: titleRuns.firstNotNullOfOrNull { it.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId").nonBlank() }
            ?: item.obj("navigationEndpoint")?.obj("watchEndpoint")?.str("videoId").nonBlank()
            ?: return null
        val title = titleRuns.joinText().trim().nonBlank() ?: return null
        var first = fields(columns.getOrNull(1).orEmpty())
        if (typePrefixed && first.size >= 2 && first[0].none { it.browseEndpoint() != null }) first = first.drop(1)
        val details = first + columns.drop(2).flatMap { fields(it) }
        val fixed = item.arr("fixedColumns").objs().flatMap {
            it.obj("musicResponsiveListItemFixedColumnRenderer")?.obj("text").runList()
        }
        return song(videoId, title, details, first.firstOrNull(), fields(fixed), bestThumbnail(item.obj("thumbnail")))
    }

    /** A carousel or grid card of any kind. */
    fun card(card: JsonObject): CatalogItem? {
        if (isGreyedOut(card)) return null
        val titleRuns = card.obj("title").runList()
        val title = titleRuns.joinText().trim().nonBlank() ?: return null
        val subtitleRuns = card.obj("subtitle").runList()
        val details = fields(subtitleRuns)
        val thumbnail = bestThumbnail(card.obj("thumbnailRenderer"))
        val navigation = card.obj("navigationEndpoint")
        navigation?.obj("watchEndpoint")?.str("videoId").nonBlank()?.let { videoId ->
            return song(videoId, title, details, details.firstOrNull(), emptyList(), thumbnail)
        }
        val browse = navigation?.obj("browseEndpoint")
            ?: titleRuns.firstNotNullOfOrNull { it.browseEndpoint() }
            ?: return null
        return browseItem(browse, title, details, thumbnail)
    }

    /**
     * A shelf of an artist or home page, or null when it is of a kind we do not model or holds
     * no item we understand.
     */
    fun shelf(section: JsonObject): Shelf? {
        section.obj("musicShelfRenderer")?.let { list ->
            val items = list.arr("contents").objs().mapNotNull { entry ->
                entry.obj("musicResponsiveListItemRenderer")?.let { row(it) }
            }
            if (items.isEmpty()) return null
            return Shelf(list.obj("title").text().orEmpty(), items, shelfMore(list.obj("bottomEndpoint")))
        }
        section.obj("musicCarouselShelfRenderer")?.let { carousel ->
            val header = carousel.obj("header")?.obj("musicCarouselShelfBasicHeaderRenderer")
            val items = carousel.arr("contents").objs().mapNotNull { entry ->
                entry.obj("musicTwoRowItemRenderer")?.let(::card)
                    ?: entry.obj("musicResponsiveListItemRenderer")?.let { row(it) }
            }
            if (items.isEmpty()) return null
            val more = shelfMore(header?.obj("moreContentButton")?.obj("buttonRenderer")?.obj("navigationEndpoint"))
                ?: shelfMore(header?.obj("title").runList().firstOrNull()?.obj("navigationEndpoint"))
            return Shelf(header?.obj("title").text().orEmpty(), items, more)
        }
        return null
    }

    /**
     * A `gridRenderer` of cards as a shelf (on mood, genre and new-release pages), or null when
     * it is something else or holds no card we understand. Its title is empty when it has none.
     */
    fun gridShelf(section: JsonObject): Shelf? {
        val grid = section.obj("gridRenderer") ?: return null
        val items = grid.arr("items").objs().mapNotNull { it.obj("musicTwoRowItemRenderer")?.let(::card) }
        if (items.isEmpty()) return null
        return Shelf(grid.obj("header")?.obj("gridHeaderRenderer")?.obj("title").text().orEmpty(), items)
    }

    /**
     * The full list behind a shelf: a playlist, an album grid, another mood or genre category,
     * or a grid of new releases; null for anything else.
     */
    fun shelfMore(navigation: JsonObject?): ShelfMore? {
        val browse = navigation?.obj("browseEndpoint") ?: return null
        val id = browse.str("browseId").nonBlank() ?: return null
        val params = browse.str("params").nonBlank()
        return when (pageType(browse)) {
            "MUSIC_PAGE_TYPE_PLAYLIST" -> ShelfMore.Playlist(id.removePrefix("VL"), params)
            "MUSIC_PAGE_TYPE_ARTIST_DISCOGRAPHY" -> ShelfMore.Albums(id, params)
            null -> when {
                id.startsWith("VL") -> ShelfMore.Playlist(id.removePrefix("VL"), params)
                id.startsWith("MPAD") -> ShelfMore.Albums(id, params)
                id == MOOD_CATEGORY_BROWSE_ID -> params?.let { ShelfMore.Category(it) }
                id.startsWith(NEW_RELEASES_GRID_PREFIX) -> ShelfMore.Grid(id, params)
                else -> null
            }
            else -> null
        }
    }

    /** URL of the largest image under [holder] (`{musicThumbnailRenderer:{thumbnail:{thumbnails}}}` or `{thumbnails}`). */
    fun bestThumbnail(holder: JsonObject?): String? {
        val list = holder?.obj("musicThumbnailRenderer")?.obj("thumbnail")?.arr("thumbnails")
            ?: holder?.arr("thumbnails")
        return list.objs()
            .maxByOrNull { (it.int("width") ?: 0).toLong() * (it.int("height") ?: 0) }
            ?.str("url").nonBlank()
    }

    /**
     * True for the service's own names where they stand as the owner of an editorial playlist or
     * chart. The app shows no branding of the service, so that owner is left out. Exact names
     * only: a title that merely mentions the service is shown as it comes.
     */
    fun isServiceName(text: String?): Boolean = text?.trim() in SERVICE_NAMES

    /** Splits runs into fields at the `" • "` separator runs, dropping fields without text. */
    fun fields(runs: List<JsonObject>): List<List<JsonObject>> {
        val out = mutableListOf<List<JsonObject>>()
        var current = mutableListOf<JsonObject>()
        for (run in runs) {
            if (run.str("text")?.trim() == "•") {
                out += current
                current = mutableListOf()
            } else {
                current += run
            }
        }
        out += current
        return out.filter { it.joinText().isNotBlank() }
    }

    fun isArtistRun(run: JsonObject): Boolean =
        run.browseEndpoint()?.let { pageType(it) } == "MUSIC_PAGE_TYPE_ARTIST"

    fun isAlbumRun(run: JsonObject): Boolean {
        val browse = run.browseEndpoint() ?: return false
        val type = pageType(browse)
        return type == "MUSIC_PAGE_TYPE_ALBUM" ||
            (type == null && browse.str("browseId")?.startsWith("MPREb_") == true)
    }

    /** Year and type ("Album", "Single", "EP" as worded) out of the fields of an album subtitle. */
    fun yearAndType(fields: List<List<JsonObject>>): Pair<String?, String?> {
        val texts = fields.map { it.joinText().trim() }
        val yearIndex = texts.indexOfLast { YEAR.matches(it) }
        val typeIndex = typeIndex(fields, yearIndex)
        return texts.getOrNull(yearIndex) to texts.getOrNull(typeIndex)
    }

    private fun typeIndex(fields: List<List<JsonObject>>, yearIndex: Int): Int =
        if (fields.size >= 2 && yearIndex != 0 && fields[0].none { it.browseEndpoint() != null }) 0 else -1

    private fun song(
        videoId: String,
        title: String,
        details: List<List<JsonObject>>,
        primary: List<JsonObject>?,
        fixed: List<List<JsonObject>>,
        thumbnail: String?,
    ): Song {
        // The artists are the field that links to an artist; without links, the first detail
        // field, unless that is the album or a duration.
        val artistField = details.firstOrNull { field -> field.any(::isArtistRun) }
            ?: primary?.takeIf { field -> field.none(::isAlbumRun) && !DURATION.matches(field.joinText().trim()) }
        val albumRun = details.flatten().firstOrNull(::isAlbumRun)
        val duration = (details + fixed).map { it.joinText().trim() }.firstOrNull { DURATION.matches(it) }
        return Song(
            videoId = videoId,
            title = title,
            artists = artistField?.joinText()?.trim().orEmpty(),
            album = albumRun?.str("text")?.trim().nonBlank(),
            durationText = duration,
            thumbnailUrl = thumbnail,
            artistId = artistField?.firstOrNull(::isArtistRun)?.browseEndpoint()?.str("browseId").nonBlank(),
            albumId = albumRun?.browseEndpoint()?.str("browseId").nonBlank(),
        )
    }

    private fun browseItem(
        browse: JsonObject,
        title: String,
        details: List<List<JsonObject>>,
        thumbnail: String?,
    ): CatalogItem? {
        val id = browse.str("browseId").nonBlank() ?: return null
        return when (kindOf(browse, id)) {
            Kind.ALBUM -> album(id, title, details, thumbnail)
            Kind.ARTIST -> ArtistItem(
                browseId = id,
                name = title,
                // Search rows put a type word first ("Artist • 65.2M monthly audience").
                subtitle = details.lastOrNull()?.joinText()?.trim().nonBlank(),
                thumbnailUrl = thumbnail,
            )
            Kind.PLAYLIST -> PlaylistItem(
                playlistId = id.removePrefix("VL"),
                title = title,
                subtitle = details.map { it.joinText().trim() }.filterNot(::isServiceName)
                    .joinToString(" • ").nonBlank(),
                thumbnailUrl = thumbnail,
            )
            null -> null
        }
    }

    /**
     * Album subtitles come as `type • artists • year` (search), `type • artists` (home),
     * `type • year` or just `year` (artist pages). Artists are the linked field, else the
     * remaining unlinked one ("Various Artists").
     */
    private fun album(browseId: String, title: String, fields: List<List<JsonObject>>, thumbnail: String?): AlbumItem {
        val texts = fields.map { it.joinText().trim() }
        val yearIndex = texts.indexOfLast { YEAR.matches(it) }
        val typeIndex = typeIndex(fields, yearIndex)
        val artistIndex = fields.indexOfFirst { field -> field.any(::isArtistRun) }.takeIf { it >= 0 }
            ?: texts.indices.firstOrNull { it != yearIndex && it != typeIndex }
        return AlbumItem(
            browseId = browseId,
            title = title,
            artists = artistIndex?.let { texts[it] }.orEmpty(),
            year = texts.getOrNull(yearIndex),
            type = texts.getOrNull(typeIndex),
            thumbnailUrl = thumbnail,
        )
    }

    private fun kindOf(browse: JsonObject, id: String): Kind? = when (pageType(browse)) {
        "MUSIC_PAGE_TYPE_ALBUM" -> Kind.ALBUM
        "MUSIC_PAGE_TYPE_ARTIST" -> Kind.ARTIST
        "MUSIC_PAGE_TYPE_PLAYLIST" -> Kind.PLAYLIST
        null -> when {
            id.startsWith("MPREb_") -> Kind.ALBUM
            id.startsWith("VL") -> Kind.PLAYLIST
            else -> null
        }
        else -> null
    }

    private fun pageType(browse: JsonObject): String? =
        browse.obj("browseEndpointContextSupportedConfigs")
            ?.obj("browseEndpointContextMusicConfig")?.str("pageType")

    private fun columns(item: JsonObject): List<List<JsonObject>> =
        item.arr("flexColumns").objs().map {
            it.obj("musicResponsiveListItemFlexColumnRenderer")?.obj("text").runList()
        }
}
