package app.plak.innertube

import okhttp3.OkHttpClient

/**
 * Entry point of the YouTube Music client: catalog search and audio stream resolution.
 * Anonymous only; no account data is ever sent.
 */
class InnerTube(
    httpClient: OkHttpClient = OkHttpClient(),
    hl: String = "en",
    gl: String = "US",
) {
    private val visitorData = VisitorData(httpClient)
    private val searchApi = SearchApi(httpClient, visitorData, hl, gl)
    private val radioApi = RadioApi(httpClient, visitorData, hl, gl)
    private val resolver = StreamResolver(
        playerApi = HttpPlayerApi(httpClient, visitorData, hl, gl),
        verifier = HttpStreamVerifier(httpClient),
    )

    /** Songs matching [query] from the "Songs" tab of YouTube Music search. */
    suspend fun searchSongs(query: String): List<Song> = searchApi.searchSongs(query)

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
}
