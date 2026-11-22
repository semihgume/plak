package app.plak.innertube

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

/**
 * Entry point of the YouTube Music client: catalog search and audio stream resolution.
 * Anonymous only; no account data is ever sent.
 *
 * [events] receives diagnostic events (outcomes, timings, chosen formats). They never contain
 * media URLs, search text or visitor data.
 */
class InnerTube(
    httpClient: OkHttpClient = OkHttpClient(),
    hl: String = "en",
    gl: String = "US",
    private val events: EventSink = EventSink.NONE,
) : CatalogApi {
    private val locale = ClientLocale(hl, gl)
    private val visitorData = VisitorData(httpClient, events)
    private val searchApi = SearchApi(httpClient, visitorData, locale)
    private val radioApi = RadioApi(httpClient, visitorData, locale)
    private val catalogRequests = CatalogRequests(httpClient, visitorData, locale)
    private val resolver = StreamResolver(
        playerApi = HttpPlayerApi(httpClient, visitorData, locale),
        verifier = HttpStreamVerifier(httpClient),
        events = events,
    )
    private val selfTest = SelfTest(
        probe = object : SelfTest.Probe {
            override suspend fun visitorData() = visitorData.refresh()
            override suspend fun search(query: String) = searchSongs(query)
            override suspend fun resolveFresh(videoId: String, quality: AudioQuality): AudioStream {
                invalidate(videoId)
                return resolveAudio(videoId, quality = quality)
            }
            override suspend fun fetchRange(stream: AudioStream, first: Long, last: Long) =
                httpClient.fetchRange(stream.url, stream.userAgent, first, last, readBody = true)
        },
        events = events,
    )

    /**
     * Changes the language ([hl]) and region ([gl]) of every request from now on, for when the
     * app's language changes while it runs. Answers already received keep their language.
     */
    fun setLocale(hl: String, gl: String) {
        locale.hl = hl
        locale.gl = gl
    }

    /** Songs matching [query] from the "Songs" tab of YouTube Music search. */
    suspend fun searchSongs(query: String): List<Song> {
        val started = System.nanoTime()
        return try {
            parsing { searchApi.searchSongs(query) }.also {
                events.log(
                    LogLevel.INFO, TAG_SEARCH,
                    "${it.size} songs for a ${query.length}-character query in ${elapsedMs(started)} ms",
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            events.log(
                LogLevel.ERROR, TAG_SEARCH,
                "failed for a ${query.length}-character query after ${elapsedMs(started)} ms: ${describe(e)}",
            )
            throw e
        }
    }

    // The catalog requests of [CatalogApi]. Each is logged with its kind, item count and time,
    // never with the query, ids or tokens, and parsed off the caller's thread ([parsing]).

    override suspend fun search(query: String, filter: SearchFilter): SearchPage =
        catalog("search ${filter.name.lowercase()}", { "${it.items.size} items for a ${query.length}-character query" }) {
            CatalogParser.searchPage(catalogRequests.search(query, filter), filter)
        }

    override suspend fun searchContinuation(continuation: String): SearchPage =
        catalog("search continuation", { "${it.items.size} items" }) {
            CatalogParser.searchPage(catalogRequests.searchContinuation(continuation))
        }

    override suspend fun searchSuggestions(input: String): SearchSuggestions =
        catalog("suggestions", { "${it.queries.size} queries, ${it.items.size} items for ${input.length} characters" }) {
            CatalogParser.searchSuggestions(catalogRequests.searchSuggestions(input))
        }

    override suspend fun album(browseId: String): AlbumPage =
        catalog("album", { "${it.songs.size} songs" }) {
            CatalogParser.album(catalogRequests.browse(browseId), browseId)
        }

    override suspend fun artist(browseId: String): ArtistPage =
        catalog("artist", { "${it.shelves.size} shelves, ${it.shelves.sumOf { s -> s.items.size }} items" }) {
            CatalogParser.artist(catalogRequests.browse(browseId), browseId)
        }

    override suspend fun artistAlbums(more: ShelfMore.Albums): List<AlbumItem> =
        catalog("artist albums", { "${it.size} albums" }) {
            CatalogParser.artistAlbums(catalogRequests.browse(more.browseId, more.params))
        }

    override suspend fun playlist(playlistId: String, params: String?): PlaylistPage =
        catalog("playlist", { "${it.songs.size} songs, ${it.unavailableCount} unavailable, more: ${it.continuation != null}" }) {
            val id = playlistId.removePrefix("VL")
            CatalogParser.playlist(catalogRequests.browse("VL$id", params), id)
        }

    override suspend fun playlistContinuation(continuation: String): SongsPage =
        catalog("playlist continuation", { "${it.songs.size} songs, ${it.unavailableCount} unavailable, more: ${it.continuation != null}" }) {
            CatalogParser.playlistContinuation(catalogRequests.browseContinuation(continuation))
        }

    override suspend fun home(): HomePage =
        catalog("home", { "${it.shelves.size} shelves, more: ${it.continuation != null}" }) {
            CatalogParser.home(catalogRequests.browse(HOME_BROWSE_ID))
        }

    override suspend fun homeContinuation(continuation: String): HomePage =
        catalog("home continuation", { "${it.shelves.size} shelves, more: ${it.continuation != null}" }) {
            CatalogParser.homeContinuation(catalogRequests.browseContinuation(continuation))
        }

    // The discovery pages.

    override suspend fun moodsAndGenres(): MoodsPage =
        catalog("moods", { "${it.sections.size} sections, ${it.sections.sumOf { s -> s.categories.size }} categories" }) {
            CatalogParser.moodsAndGenres(catalogRequests.browse(MOODS_BROWSE_ID))
        }

    override suspend fun moodCategory(params: String): ShelvesPage =
        catalog("mood category", ::describeShelves) {
            CatalogParser.shelvesPage(catalogRequests.browse(CatalogItemParser.MOOD_CATEGORY_BROWSE_ID, params))
        }

    override suspend fun charts(): ShelvesPage =
        catalog("charts", ::describeShelves) {
            CatalogParser.shelvesPage(catalogRequests.browse(CHARTS_BROWSE_ID))
        }

    override suspend fun newReleases(): ShelvesPage =
        catalog("new releases", ::describeShelves) {
            CatalogParser.shelvesPage(catalogRequests.browse(NEW_RELEASES_BROWSE_ID))
        }

    override suspend fun cardGrid(more: ShelfMore.Grid): List<CatalogItem> =
        catalog("card grid", { "${it.size} items" }) {
            CatalogParser.cardGrid(catalogRequests.browse(more.browseId, more.params))
        }

    private fun describeShelves(page: ShelvesPage) =
        "${page.shelves.size} shelves, ${page.shelves.sumOf { it.items.size }} items"

    private suspend fun <T> catalog(kind: String, summary: (T) -> String, block: suspend () -> T): T {
        val started = System.nanoTime()
        return try {
            parsing(block).also { events.log(LogLevel.INFO, TAG_CATALOG, "$kind: ${summary(it)} in ${elapsedMs(started)} ms") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            events.log(LogLevel.ERROR, TAG_CATALOG, "$kind failed after ${elapsedMs(started)} ms: ${describe(e)}")
            throw e
        }
    }

    /** First page of the radio of [videoId]: similar songs, with the seed song itself first. */
    suspend fun radio(videoId: String): RadioPage = parsing { radioApi.radio(videoId) }

    /** The page of a radio after the one that returned [continuation]. */
    suspend fun radioContinuation(continuation: String): RadioPage =
        parsing { radioApi.radioContinuation(continuation) }

    /**
     * A directly fetchable audio stream for [videoId] in [quality], trying playback profiles in
     * order and skipping those whose `clientName` is in [exclude]. Cached per quality until
     * shortly before expiry.
     */
    suspend fun resolveAudio(
        videoId: String,
        exclude: Set<String> = emptySet(),
        quality: AudioQuality = AudioQuality.HIGH,
    ): AudioStream = resolver.resolve(videoId, exclude, quality)

    /** Forgets the cached streams of [videoId] (every quality), e.g. after the CDN rejected a URL. */
    fun invalidate(videoId: String) = resolver.invalidate(videoId)

    /**
     * Runs the end-to-end check described in [SelfTest], resolving the audio in [quality] (the
     * one playback would use now); [onStep] sees each result as soon as it is known. Never
     * throws except on cancellation.
     */
    suspend fun runSelfTest(
        quality: AudioQuality = AudioQuality.HIGH,
        onStep: (SelfTest.Result) -> Unit = {},
    ): List<SelfTest.Result> = selfTest.run(quality, onStep)

    /**
     * Runs [block], a request and the parsing of its answer, on [Dispatchers.Default]. Responses
     * can be megabytes and turning them into a JSON tree and then into models is CPU work, while
     * callers are often on the main thread (view models). The blocking read of the body itself
     * already runs on [Dispatchers.IO] ([fetchText]). Exceptions reach the caller unchanged.
     */
    private suspend fun <T> parsing(block: suspend () -> T): T = withContext(Dispatchers.Default) { block() }

    private companion object {
        const val TAG_SEARCH = "search"
        const val TAG_CATALOG = "catalog"
        const val HOME_BROWSE_ID = "FEmusic_home"
        const val MOODS_BROWSE_ID = "FEmusic_moods_and_genres"
        const val CHARTS_BROWSE_ID = "FEmusic_charts"
        const val NEW_RELEASES_BROWSE_ID = "FEmusic_new_releases"
    }
}
