package app.plak.innertube

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runners.MethodSorters
import java.util.concurrent.TimeUnit

/**
 * Talks to YouTube. Runs only with `./gradlew :innertube:test -Dplak.live=true`;
 * otherwise every test here is skipped.
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class LiveTest {
    companion object {
        private val live = System.getProperty("plak.live").toBoolean()
        private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
        private val hl = System.getProperty("plak.hl") ?: "en"
        private val gl = System.getProperty("plak.gl") ?: "US"
        private val innerTube = InnerTube(http, hl, gl)
        private lateinit var firstSong: Song

        @BeforeClass
        @JvmStatic
        fun searchOnce() {
            if (!live) return
            firstSong = runBlocking { innerTube.searchSongs("daft punk get lucky") }.first()
        }
    }

    @Test
    fun a_searchReturnsSongs() {
        assumeTrue("live tests disabled", live)
        val songs = runBlocking { innerTube.searchSongs("daft punk get lucky") }
        println("search: ${songs.size} songs; first: $firstSong")
        assertTrue("expected >= 5 songs, got ${songs.size}", songs.size >= 5)
        songs.forEach {
            assertTrue("blank videoId in $it", it.videoId.isNotBlank())
            assertTrue("blank title in $it", it.title.isNotBlank())
            assertTrue("blank artists in $it", it.artists.isNotBlank())
        }
    }

    @Test
    fun b_resolvedStreamServesARange() {
        assumeTrue("live tests disabled", live)
        val stream = runBlocking { innerTube.resolveAudio(firstSong.videoId) }
        println("resolved: ${stream.clientName} itag=${stream.itag} ${stream.mimeType} bitrate=${stream.bitrate} size=${stream.contentLength}")
        val code = get(stream, 0, 65_535).use { it.code }
        assertEquals(206, code)
    }

    @Test
    fun d_radioReturnsSimilarSongsWithPaging() {
        assumeTrue("live tests disabled", live)
        val first = runBlocking { innerTube.radio("J7p4bzqLvCw") }
        println("radio: ${first.songs.size} songs; seed: ${first.songs.first()}")
        assertTrue("expected >= 20 songs, got ${first.songs.size}", first.songs.size >= 20)
        assertEquals("J7p4bzqLvCw", first.songs.first().videoId)
        val token = first.continuation
        assertTrue("no continuation", token != null)
        val second = runBlocking { innerTube.radioContinuation(token!!) }
        println("radio continuation: ${second.songs.size} songs")
        assertTrue("continuation returned no songs", second.songs.isNotEmpty())
        // The server reshuffles the radio between calls, so a continuation page sometimes repeats
        // songs of the first page (about 30 of 49 in 2 of 6 runs on 2026-11-21); callers must
        // drop repeats themselves. It must still bring a fair number of new songs.
        val known = first.songs.map { it.videoId }.toSet()
        val fresh = second.songs.map { it.videoId }.toSet() - known
        println("radio continuation: ${fresh.size} new songs")
        assertTrue("continuation brought only ${fresh.size} new songs", fresh.size >= 10)
    }

    /** Every profile used for playback must serve the whole file, not just its beginning. */
    @Test
    fun c_everyPlaybackProfileServesTheWholeFile() {
        assumeTrue("live tests disabled", live)
        val names = ClientProfile.PLAYBACK.map { it.clientName }
        assertTrue("no playback profiles configured", names.isNotEmpty())
        for (name in names) {
            innerTube.invalidate(firstSong.videoId)
            val stream = runBlocking { innerTube.resolveAudio(firstSong.videoId, exclude = names.toSet() - name) }
            assertEquals(name, stream.clientName)
            downloadAll(stream)
        }
    }

    /** Low quality picks one of the low formats on every playback profile, and it serves the whole file. */
    @Test
    fun c_lowQualityResolvesALowFormatThatServesTheWholeFile() {
        assumeTrue("live tests disabled", live)
        val names = ClientProfile.PLAYBACK.map { it.clientName }
        for (name in names) {
            innerTube.invalidate(firstSong.videoId)
            val stream = runBlocking {
                innerTube.resolveAudio(firstSong.videoId, exclude = names.toSet() - name, quality = AudioQuality.LOW)
            }
            println("low: ${stream.clientName} itag=${stream.itag} ${stream.mimeType} bitrate=${stream.bitrate} size=${stream.contentLength}")
            assertEquals(name, stream.clientName)
            assertTrue("itag ${stream.itag} is not a low format", stream.itag in AudioQuality.LOW_ITAGS)
            downloadAll(stream)
        }
        innerTube.invalidate(firstSong.videoId)
    }

    /** The in-app self-test, including its fixed query and video id, passes against YouTube today. */
    @Test
    fun d_selfTestPasses() {
        assumeTrue("live tests disabled", live)
        val results = runBlocking { innerTube.runSelfTest() }
        results.forEach { println("self-test: ${it.step.title} ${it.outcome} ${it.durationMs} ms — ${it.detail}") }
        assertTrue(results.toString(), results.all { it.outcome == SelfTest.Outcome.PASSED })
    }

    // ----------------------------------------------------------------------- catalog
    // Written against what varies (see the M6 measurements): result counts, shelf sets and
    // titles, home contents. They check kinds, ids and paging, not specific titles.

    private val catalogEvents = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val catalog: CatalogApi = InnerTube(http, hl, gl, events = { level, tag, message -> catalogEvents += "$level $tag $message" })

    private fun <T> live(block: suspend () -> T): T {
        assumeTrue("live tests disabled", live)
        return runBlocking { block() }
    }

    @Test
    fun e_searchEveryFilterAndPage() {
        val query = "tarkan"
        for (filter in SearchFilter.entries) {
            val page = live { catalog.search(query, filter) }
            println("search $filter: ${page.items.size} items, more=${page.continuation != null}; first: ${page.items.firstOrNull()}")
            assertTrue("$filter returned nothing", page.items.isNotEmpty())
            val expected = when (filter) {
                SearchFilter.SONGS -> Song::class
                SearchFilter.ALBUMS -> AlbumItem::class
                SearchFilter.ARTISTS -> ArtistItem::class
                SearchFilter.FEATURED_PLAYLISTS, SearchFilter.COMMUNITY_PLAYLISTS -> PlaylistItem::class
            }
            assertTrue("$filter: wrong kinds", page.items.all { expected.isInstance(it) })
            if (filter == SearchFilter.SONGS) {
                val songs = page.items.filterIsInstance<Song>()
                assertTrue("songs without artist id", songs.count { it.artistId != null } >= songs.size / 2)
                assertTrue("songs without album id", songs.count { it.albumId != null } >= songs.size / 2)
                val next = live { catalog.searchContinuation(page.continuation ?: error("no songs continuation")) }
                println("search continuation: ${next.items.size} items")
                assertTrue(next.items.isNotEmpty() && next.items.all { it is Song })
            }
        }
        val corrected = live { catalog.search("tarkn", SearchFilter.SONGS) }
        println("misspelled: corrected=${corrected.correctedQuery}, ${corrected.items.size} items")
        assertTrue(corrected.items.isNotEmpty())
        val nothing = live { catalog.search("zqxjvkwpzqxjvkwp", SearchFilter.ALBUMS) }
        println("nonsense query: ${nothing.items.size} items, corrected=${nothing.correctedQuery}")
        assertTrue("diagnostics leaked the query", catalogEvents.none { it.contains(query) || it.contains("zqxj") })
    }

    @Test
    fun f_searchSuggestions() {
        val suggestions = live { catalog.searchSuggestions("tark") }
        println("suggestions: ${suggestions.queries}; items: ${suggestions.items}")
        assertTrue(suggestions.queries.isNotEmpty())
        assertTrue(suggestions.queries.all { it.isNotBlank() })
        val none = live { catalog.searchSuggestions("zqxjvkwpzqxjvkwp") }
        println("nonsense suggestions: $none")
    }

    @Test
    fun g_albumFromSearch() {
        val item = live { catalog.search("tarkan karma", SearchFilter.ALBUMS) }.items.first() as AlbumItem
        val album = live { catalog.album(item.browseId) }
        println("album: ${album.copy(songs = emptyList())}; ${album.songs.size} songs; first: ${album.songs.firstOrNull()}")
        assertTrue(album.title.isNotBlank())
        assertTrue(album.songs.isNotEmpty())
        album.songs.forEach {
            assertEquals(item.browseId, it.albumId)
            assertTrue("no artists on $it", it.artists.isNotBlank())
            assertTrue("no duration on $it", !it.durationText.isNullOrBlank())
        }
    }

    @Test
    fun h_artistWithShowAllPages() {
        val item = live { catalog.search("tarkan", SearchFilter.ARTISTS) }.items.first() as ArtistItem
        val artist = live { catalog.artist(item.browseId) }
        artist.shelves.forEach { println("artist shelf: ${it.title} (${it.items.size}) more=${it.more}") }
        assertTrue(artist.name.isNotBlank())
        assertTrue(artist.shelves.isNotEmpty())
        assertTrue(artist.shelves.none { it.items.isEmpty() })
        val songs = artist.shelves.firstNotNullOfOrNull { it.more as? ShelfMore.Playlist }
            ?: error("no shelf links to a playlist")
        val page = live { catalog.playlist(songs.playlistId, songs.params) }
        println("show all songs: '${page.title}' ${page.songs.size} songs, more=${page.continuation != null}")
        assertTrue(page.songs.isNotEmpty())
        val albums = artist.shelves.firstNotNullOfOrNull { it.more as? ShelfMore.Albums } ?: error("no album grid link")
        val grid = live { catalog.artistAlbums(albums) }
        println("discography: ${grid.size} albums; first: ${grid.firstOrNull()}")
        assertTrue(grid.isNotEmpty())
    }

    @Test
    fun i_playlistPaging() {
        val item = live { catalog.search("turkish hits 90s", SearchFilter.FEATURED_PLAYLISTS) }.items.first() as PlaylistItem
        val page = live { catalog.playlist(item.playlistId) }
        println("playlist: '${page.title}' by ${page.owner}, ${page.summary}; ${page.songs.size} songs, ${page.unavailableCount} unavailable, more=${page.continuation != null}")
        assertTrue(page.title.isNotBlank())
        assertTrue(page.songs.isNotEmpty())
        page.continuation?.let { token ->
            val next = live { catalog.playlistContinuation(token) }
            println("playlist continuation: ${next.songs.size} songs, more=${next.continuation != null}")
            assertTrue(next.songs.isNotEmpty())
            assertTrue((next.songs.map { it.videoId } - page.songs.map { it.videoId }.toSet()).isNotEmpty())
        }
        // An album's audio playlist (Tarkan, Karma) comes without a header.
        val olak = live { catalog.playlist("OLAK5uy_mjQZVqXRnRdjC0H4RNbWffiMqpzZ125wE") }
        println("album playlist: title='${olak.title}', ${olak.songs.size} songs, albumId=${olak.songs.firstOrNull()?.albumId}")
        assertTrue(olak.songs.isNotEmpty())
    }

    @Test
    fun j_homeAndContinuation() {
        val home = live { catalog.home() }
        home.shelves.forEach { println("home shelf: ${it.title} (${it.items.size} ${it.items.first()::class.simpleName}) more=${it.more}") }
        assertTrue(home.shelves.isNotEmpty())
        assertTrue(home.shelves.none { it.items.isEmpty() })
        val next = live { catalog.homeContinuation(home.continuation ?: error("no home continuation")) }
        next.shelves.forEach { println("home continuation shelf: ${it.title} (${it.items.size})") }
        assertTrue(next.shelves.isNotEmpty())
        catalogEvents.forEach { println("event: $it") }
    }

    // ------------------------------------------------------------------------ links

    /**
     * What opening a shared link relies on: a song link carries only a video id, and the first
     * entry of that song's radio is the song itself, with its title, artist and album ids; an
     * unknown id brings no such entry. An album is shared as its audio playlist (`OLAK5uy_…`),
     * whose songs lead back to the album page.
     */
    @Test
    fun k_linkTargets() {
        val seed = "J7p4bzqLvCw"
        val radio = live { innerTube.radio(seed) }
        val song = radio.songs.first()
        println("link seed: $song")
        assertEquals(seed, song.videoId)
        assertTrue(song.title.isNotBlank() && song.artists.isNotBlank())
        assertTrue("no artist id on the seed", song.artistId?.startsWith("UC") == true)
        assertTrue("no album id on the seed", song.albumId?.startsWith("MPREb_") == true)
        assertTrue(ServiceLinks.parse(ServiceLinks.song(seed)) == ServiceLink.SongLink(seed))

        val unknown = live {
            try {
                innerTube.radio("AAAAAAAAAAA").songs
            } catch (e: ParseException) {
                println("unknown id: ${e.message}")
                emptyList()
            }
        }
        println("unknown id: ${unknown.size} songs, first: ${unknown.firstOrNull()?.videoId}")
        assertTrue(unknown.firstOrNull()?.videoId != "AAAAAAAAAAA")

        val item = live { catalog.search("tarkan karma", SearchFilter.ALBUMS) }.items.first() as AlbumItem
        val album = live { catalog.album(item.browseId) }
        val audio = album.audioPlaylistId ?: error("album page has no audio playlist")
        println("album ${item.browseId}: audio playlist $audio; link ${ServiceLinks.album(item.browseId, audio)}")
        assertTrue(audio.startsWith("OLAK5uy_"))
        val back = live { catalog.playlist(audio) }
        println("audio playlist: ${back.songs.size} songs, albumId=${back.songs.firstOrNull()?.albumId}")
        assertEquals(item.browseId, back.songs.first().albumId)
    }

    @Test
    fun k_moodsAndCategories() {
        val index = live { catalog.moodsAndGenres() }
        index.sections.forEach { s -> println("moods section: ${s.title} (${s.categories.size}): ${s.categories.joinToString { it.title }}") }
        assertTrue("expected the moods and the genres sections", index.sections.size >= 2)
        val categories = index.sections.flatMap { it.categories }
        assertTrue(categories.all { it.params.isNotBlank() && it.title.isNotBlank() })
        assertTrue("no stripe colours", categories.any { it.stripeColor != null })
        // Every mood and genre category opens with shelves; mood pages link to sub-categories.
        val withMore = index.sections.first().categories.firstNotNullOf { category ->
            val page = live { catalog.moodCategory(category.params) }
            println("category ${page.title}: ${page.shelves.map { "${it.title} (${it.items.size}) more=${it.more}" }}")
            assertTrue("empty category ${category.title}", page.shelves.isNotEmpty())
            page.shelves.firstNotNullOfOrNull { it.more as? ShelfMore.Category }
        }
        val sub = live { catalog.moodCategory(withMore.params) }
        println("sub-category ${sub.title}: ${sub.shelves.map { "${it.title} (${it.items.size})" }}")
        assertTrue(sub.shelves.isNotEmpty())
        val genre = live { catalog.moodCategory(index.sections.last().categories.first().params) }
        println("genre ${genre.title}: ${genre.shelves.map { "${it.title} (${it.items.size})" }}")
        assertTrue(genre.shelves.isNotEmpty())
    }

    @Test
    fun l_charts() {
        val page = live { catalog.charts() }
        page.shelves.forEach { println("charts shelf: ${it.title} (${it.items.size} ${it.items.first()::class.simpleName}); first: ${it.items.first()}") }
        assertTrue(page.title.isNotBlank())
        assertTrue("no chart playlists", page.shelves.any { s -> s.items.any { it is PlaylistItem } })
        assertTrue("no top artists", page.shelves.any { s -> s.items.any { it is ArtistItem } })
        val chart = page.shelves.flatMap { it.items }.filterIsInstance<PlaylistItem>().first()
        val playlist = live { catalog.playlist(chart.playlistId) }
        println("chart playlist: ${playlist.title}, owner=${playlist.owner}, ${playlist.songs.size} songs")
        assertTrue(playlist.songs.isNotEmpty())
    }

    @Test
    fun m_newReleasesAndGrids() {
        val page = live { catalog.newReleases() }
        page.shelves.forEach { println("new releases shelf: '${it.title}' (${it.items.size}) more=${it.more}") }
        val grids = page.shelves.mapNotNull { it.more as? ShelfMore.Grid }
        assertEquals("expected the albums and the videos grids", 2, grids.size)
        for (grid in grids) {
            val items = live { catalog.cardGrid(grid) }
            println("grid ${grid.browseId}: ${items.size} items, ${items.groupingBy { it::class.simpleName }.eachCount()}")
            assertTrue("grid ${grid.browseId} is short", items.size >= 20)
        }
        catalogEvents.forEach { println("event: $it") }
    }

    private fun get(stream: AudioStream, start: Long, end: Long) = http.newCall(
        Request.Builder().url(stream.url)
            .header("User-Agent", stream.userAgent)
            .header("Range", "bytes=$start-$end")
            .build(),
    ).execute()

    private fun downloadAll(stream: AudioStream) {
        val started = System.nanoTime()
        var got = 0L
        var requests = 0
        while (got < stream.contentLength) {
            val end = minOf(got + stream.maxRangeBytes, stream.contentLength) - 1
            get(stream, got, end).use { response ->
                assertEquals("range $got-$end", 206, response.code)
                val bytes = response.body.bytes().size
                assertTrue("empty body at $got", bytes > 0)
                got += bytes
            }
            requests++
        }
        val secs = (System.nanoTime() - started) / 1e9
        println(
            "downloaded ${stream.clientName} itag=${stream.itag}: $got/${stream.contentLength} bytes " +
                "in $requests requests of <= ${stream.maxRangeBytes}, %.1fs".format(secs),
        )
        assertEquals(stream.contentLength, got)
    }
}
