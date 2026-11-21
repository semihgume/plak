package app.plak.innertube

import kotlinx.coroutines.CancellationException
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
    private val visitorData = VisitorData(httpClient, events)
    private val searchApi = SearchApi(httpClient, visitorData, hl, gl)
    private val radioApi = RadioApi(httpClient, visitorData, hl, gl)
    private val resolver = StreamResolver(
        playerApi = HttpPlayerApi(httpClient, visitorData, hl, gl),
        verifier = HttpStreamVerifier(httpClient),
        events = events,
    )
    private val selfTest = SelfTest(
        probe = object : SelfTest.Probe {
            override suspend fun visitorData() = visitorData.refresh()
            override suspend fun search(query: String) = searchSongs(query)
            override suspend fun resolveFresh(videoId: String): AudioStream {
                invalidate(videoId)
                return resolveAudio(videoId)
            }
            override suspend fun fetchRange(stream: AudioStream, first: Long, last: Long) =
                httpClient.fetchRange(stream.url, stream.userAgent, first, last, readBody = true)
        },
        events = events,
    )

    /** Songs matching [query] from the "Songs" tab of YouTube Music search. */
    suspend fun searchSongs(query: String): List<Song> {
        val started = System.nanoTime()
        return try {
            searchApi.searchSongs(query).also {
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

    // The catalog requests below are declared in [CatalogApi]; their implementation is pending.

    override suspend fun search(query: String, filter: SearchFilter): SearchPage = TODO("catalog")

    override suspend fun searchContinuation(continuation: String): SearchPage = TODO("catalog")

    override suspend fun searchSuggestions(input: String): SearchSuggestions = TODO("catalog")

    override suspend fun album(browseId: String): AlbumPage = TODO("catalog")

    override suspend fun artist(browseId: String): ArtistPage = TODO("catalog")

    override suspend fun artistAlbums(more: ShelfMore.Albums): List<AlbumItem> = TODO("catalog")

    override suspend fun playlist(playlistId: String, params: String?): PlaylistPage = TODO("catalog")

    override suspend fun playlistContinuation(continuation: String): SongsPage = TODO("catalog")

    override suspend fun home(): HomePage = TODO("catalog")

    override suspend fun homeContinuation(continuation: String): HomePage = TODO("catalog")

    /** First page of the radio of [videoId]: similar songs, with the seed song itself first. */
    suspend fun radio(videoId: String): RadioPage = radioApi.radio(videoId)

    /** The page of a radio after the one that returned [continuation]. */
    suspend fun radioContinuation(continuation: String): RadioPage = radioApi.radioContinuation(continuation)

    /**
     * A directly fetchable audio stream for [videoId], trying playback profiles in order and
     * skipping those whose `clientName` is in [exclude]. Cached until shortly before expiry.
     */
    suspend fun resolveAudio(videoId: String, exclude: Set<String> = emptySet()): AudioStream =
        resolver.resolve(videoId, exclude)

    /** Forgets the cached stream of [videoId], e.g. after the CDN rejected its URL. */
    fun invalidate(videoId: String) = resolver.invalidate(videoId)

    /**
     * Runs the end-to-end check described in [SelfTest]; [onStep] sees each result as soon as
     * it is known. Never throws except on cancellation.
     */
    suspend fun runSelfTest(onStep: (SelfTest.Result) -> Unit = {}): List<SelfTest.Result> =
        selfTest.run(onStep)

    private companion object {
        const val TAG_SEARCH = "search"
    }
}
