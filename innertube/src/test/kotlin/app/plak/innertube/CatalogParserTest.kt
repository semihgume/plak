package app.plak.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The catalog parsers against the responses recorded on 2026-11-21. */
class CatalogParserTest {
    private fun fixture(name: String): JsonObject {
        val text = javaClass.getResourceAsStream("/$name.json")!!.bufferedReader().use { it.readText() }
        return Json.parseToJsonElement(text).jsonObject
    }

    private fun search(name: String, filter: SearchFilter? = null) = CatalogParser.searchPage(fixture(name), filter)

    private inline fun <reified T> List<CatalogItem>.only(): List<T> {
        assertTrue("expected only ${T::class.simpleName}: $this", all { it is T })
        return map { it as T }
    }

    private fun List<Shelf>.titled(title: String) = single { it.title == title }

    // ------------------------------------------------------------------------------ search

    @Test
    fun `songs search has 20 songs with ids, album and duration, and a continuation`() {
        val page = search("search_songs_tarkan", SearchFilter.SONGS)
        val songs = page.items.only<Song>()
        assertEquals(20, songs.size)
        assertTrue(page.continuation!!.startsWith("Ep8DEgZ0YXJrYW4alANFZ1dLQVFJSU"))
        assertNull(page.correctedQuery)
        with(songs.first()) {
            assertEquals("hZRmshe7JLI", videoId)
            assertEquals("Kimdi", title)
            assertEquals("Tarkan", artists)
            assertEquals("UCQm-Fc8TAF3c1hJffBPjxgw", artistId)
            assertEquals("Yine Sensiz", album)
            assertEquals("MPREb_odrJFeaXYQc", albumId)
            assertEquals("4:24", durationText)
            assertTrue(thumbnailUrl!!.endsWith("=w120-h120-l90-rj"))
        }
        assertEquals("WDXCis_BY7k", songs.last().videoId)
    }

    @Test
    fun `songs search continuation page repeats earlier songs and carries a further token`() {
        val first = search("search_songs_tarkan").items.only<Song>().map { it.videoId }.toSet()
        val page = search("search_songs_tarkan_continuation")
        val songs = page.items.only<Song>()
        assertEquals(20, songs.size)
        assertEquals("LM-kmUefBcE", songs.first().videoId)
        assertTrue(page.continuation!!.startsWith("Ep8DEgZ0YXJrYW4alANFZ1dLQVFJSU"))
        assertEquals(listOf("HcBasv6yWlY"), songs.map { it.videoId }.filter { it in first })
        with(songs.single { it.videoId == "kMEkfZX6VVo" }) {
            assertEquals("Bülent Ersoy", artists)
            assertEquals("UCiWCcPf9tKRfu3GK7ZlQBeQ", artistId)
        }
    }

    @Test
    fun `misspelled query reports the corrected query and still finds the shelf`() {
        val page = search("search_songs_tarkn_did_you_mean", SearchFilter.SONGS)
        assertEquals("tarkan", page.correctedQuery)
        assertEquals(20, page.items.size)
        assertEquals("VMn4mN7TeAk", (page.items.first() as Song).videoId)
        assertNotNull(page.continuation)
    }

    @Test
    fun `albums search parses type, artists and year without a continuation`() {
        val page = search("search_albums_watch_the_throne", SearchFilter.ALBUMS)
        val albums = page.items.only<AlbumItem>()
        assertEquals(19, albums.size)
        assertNull(page.continuation)
        assertEquals(
            AlbumItem(
                browseId = "MPREb_GIfNGta2miN",
                title = "Watch The Throne (Deluxe)",
                artists = "JAŸ-Z & Kanye West",
                year = "2011",
                type = "Album",
                thumbnailUrl = albums[0].thumbnailUrl,
            ),
            albums[0],
        )
        assertTrue(albums[0].thumbnailUrl!!.endsWith("=w544-h544-l90-rj"))
        // Compilation: unlinked "Various Artists" between type and year.
        with(albums[2]) {
            assertEquals("MPREb_TcbdiAttbvP", browseId)
            assertEquals("Various Artists", artists)
            assertEquals("2012", year)
            assertEquals("Album", type)
        }
        with(albums[3]) {
            assertEquals("Single", type)
            assertEquals("Warface", artists)
            assertEquals("2024", year)
        }
        assertEquals("Block Architect & Block Truth", albums[7].artists)
    }

    @Test
    fun `artists search takes the audience text without the type word`() {
        val page = search("search_artists_daft_punk", SearchFilter.ARTISTS)
        val artists = page.items.only<ArtistItem>()
        assertEquals(12, artists.size)
        assertNull(page.continuation)
        assertEquals("UCRr1xG_2WIDs18a6cIiCxeA", artists[0].browseId)
        assertEquals("Daft Punk", artists[0].name)
        assertEquals("65.2M monthly audience", artists[0].subtitle)
        assertEquals("3 subscribers", artists[6].subtitle)
        assertNotNull(artists[0].thumbnailUrl)
    }

    @Test
    fun `community playlists search strips the VL prefix and keeps owner and views`() {
        val page = search("search_community_playlists_tarkan", SearchFilter.COMMUNITY_PLAYLISTS)
        val playlists = page.items.only<PlaylistItem>()
        assertEquals(20, playlists.size)
        assertTrue(page.continuation!!.startsWith("Er0HEgZ0YXJrYW4asgdFZ2VLQVFRb0"))
        with(playlists[0]) {
            assertEquals("PLbITJT-3jGnZ7KyIeEcVzK6EI3diis_6f", playlistId)
            assertEquals("Tarkan - En iyiler", title)
            assertEquals("Mert Tunca • 21K views", subtitle)
            assertTrue(thumbnailUrl!!.endsWith("=s1200"))
        }
    }

    @Test
    fun `featured playlists search has 15 RDCLAK playlists`() {
        val page = search("search_featured_playlists_tarkan", SearchFilter.FEATURED_PLAYLISTS)
        val playlists = page.items.only<PlaylistItem>()
        assertEquals(15, playlists.size)
        assertNull(page.continuation)
        assertTrue(playlists.all { it.playlistId.startsWith("RDCLAK5uy_") })
        assertEquals("RDCLAK5uy_mhLCwdOhIfhWnBCZnN-B22eC2TbgXooqM", playlists[0].playlistId)
        assertEquals("The Turkish Hits: 90s", playlists[0].title)
        // The service's own name as owner is left out.
        assertEquals("108 songs", playlists[0].subtitle)
    }

    @Test
    fun `a filter drops items of another kind`() {
        assertTrue(search("search_albums_watch_the_throne", SearchFilter.SONGS).items.isEmpty())
    }

    // ------------------------------------------------------------------------- suggestions

    @Test
    fun `suggestions give six queries and direct hits without the type word`() {
        val suggestions = CatalogParser.searchSuggestions(fixture("search_suggestions_tark"))
        assertEquals(
            listOf("tarkan", "tarkan kuzu kuzu", "tarkan şımarık", "tarkan ay", "tarkan dönmüyor giden", "tarkan kış güneşi"),
            suggestions.queries,
        )
        assertEquals(5, suggestions.items.size)
        with(suggestions.items[0] as ArtistItem) {
            assertEquals("UCQm-Fc8TAF3c1hJffBPjxgw", browseId)
            assertEquals("Tarkan", name)
            assertEquals("30.9M monthly audience", subtitle)
        }
        with(suggestions.items[1] as Song) {
            assertEquals("_CgHTNuEUHc", videoId)
            assertEquals("Kuzu Kuzu Orijinal Versiyon", title)
            assertEquals("Tarkan", artists)
            assertEquals("UCQm-Fc8TAF3c1hJffBPjxgw", artistId)
            assertEquals("Kuzu Kuzu Single", album)
            assertEquals("MPREb_HOXHZIvqVFW", albumId)
            assertNull(durationText)
        }
    }

    @Test
    fun `suggestion songs join several artists as the service words them`() {
        val items = CatalogParser.searchSuggestions(fixture("search_suggestions_daft_p")).items
        assertEquals(5, items.size)
        val getLucky = items.filterIsInstance<Song>().single { it.videoId == "4D7u5KF7SP8" }
        assertEquals("Daft Punk, Pharrell Williams & Nile Rodgers", getLucky.artists)
        assertEquals("UCRr1xG_2WIDs18a6cIiCxeA", getLucky.artistId)
        assertEquals("Random Access Memories", getLucky.album)
    }

    // ------------------------------------------------------------------------------- album

    @Test
    fun `album page header and songs filled from the header`() {
        val album = CatalogParser.album(fixture("browse_album_karma"), "MPREb_tYc3r7GY2KB")
        assertEquals("MPREb_tYc3r7GY2KB", album.browseId)
        assertEquals("Karma", album.title)
        assertEquals("Tarkan", album.artists)
        assertEquals("UCQm-Fc8TAF3c1hJffBPjxgw", album.artistId)
        assertEquals("Album", album.type)
        assertEquals("2001", album.year)
        assertEquals("12 songs • 49 minutes", album.summary)
        assertNull(album.description)
        assertTrue(album.thumbnailUrl!!.endsWith("=w544-h544-l90-rj"))
        assertEquals(12, album.songs.size)
        assertEquals(
            Song(
                videoId = "uvGdRurg-ck",
                title = "Aşk",
                artists = "Tarkan",
                album = "Karma",
                durationText = "4:23",
                thumbnailUrl = album.thumbnailUrl,
                artistId = "UCQm-Fc8TAF3c1hJffBPjxgw",
                albumId = "MPREb_tYc3r7GY2KB",
            ),
            album.songs[0],
        )
        assertEquals("UCUm7TZ5odo", album.songs.last().videoId)
        // From the play button; the "more albums" carousel carries other albums' ids.
        assertEquals("OLAK5uy_mjQZVqXRnRdjC0H4RNbWffiMqpzZ125wE", album.audioPlaylistId)
    }

    @Test
    fun `album with two artists, explicit tracks and a description`() {
        val album = CatalogParser.album(fixture("browse_album_watch_the_throne"), "MPREb_GIfNGta2miN")
        assertEquals("Watch The Throne (Deluxe)", album.title)
        assertEquals("JAŸ-Z & Kanye West", album.artists)
        assertEquals("UCbJG1HvzgzaMe_15xfiUyWw", album.artistId)
        assertEquals("16 songs • 1 hour, 4 minutes", album.summary)
        assertTrue(album.description!!.startsWith("Watch the Throne is a collaborative studio album"))
        assertEquals(16, album.songs.size)
        assertTrue(album.songs.all { it.artists == "JAŸ-Z & Kanye West" && it.albumId == "MPREb_GIfNGta2miN" })
        // A separator character inside a title is not a field separator.
        assertEquals("H•A•M", album.songs[13].title)
    }

    @Test
    fun `single has two songs`() {
        val album = CatalogParser.album(fixture("browse_album_single_bir_oluruz_yolunda"), "MPREb_GBdrMsfyEMC")
        assertEquals("Single", album.type)
        assertEquals("2002", album.year)
        assertEquals(listOf("MpDsZbTa4F0", "EBwjmeDoE6A"), album.songs.map { it.videoId })
        assertEquals(listOf("4:17", "4:21"), album.songs.map { it.durationText })
    }

    @Test
    fun `compilation keeps per-track artists and has no artist id`() {
        val page = CatalogParser.album(fixture("browse_album_awesome_mix_vol_2"), "MPREb_x")
        assertEquals("Various Artists", page.artists)
        assertNull(page.artistId)
        assertEquals(24, page.songs.size)
        with(page.songs[0]) {
            assertEquals("Detroit Soul Sensation", artists)
            assertEquals("UC0KzbNg6dyLSgjgloC4NdsA", artistId)
            assertEquals("Awesome Mix, Vol. 2", album)
        }
        assertEquals("Jay B. Clay & Southern Soul Society", page.songs[12].artists)
        assertTrue(page.songs.none { it.artists == "Various Artists" })
    }

    // ------------------------------------------------------------------------------ artist

    @Test
    fun `artist page header and shelves in page order`() {
        val artist = CatalogParser.artist(fixture("browse_artist_tarkan"), "UCQm-Fc8TAF3c1hJffBPjxgw")
        assertEquals("UCQm-Fc8TAF3c1hJffBPjxgw", artist.browseId)
        assertEquals("Tarkan", artist.name)
        assertEquals("30.9M monthly audience", artist.subtitle)
        assertTrue(artist.description!!.startsWith("Tarkan Tevetoğlu is a German-born Turkish singer-songwriter."))
        assertNotNull(artist.thumbnailUrl)
        // The description shelf at the end is not modelled.
        assertEquals(
            listOf("Top songs", "Albums", "Singles & EPs", "Videos", "Featured on", "Playlists by Tarkan", "Fans might also like"),
            artist.shelves.map { it.title },
        )
        assertTrue(artist.shelves.none { it.items.isEmpty() })
    }

    @Test
    fun `artist top songs link to the full list`() {
        val shelves = CatalogParser.artist(fixture("browse_artist_tarkan"), "UCQm-Fc8TAF3c1hJffBPjxgw").shelves
        val top = shelves.titled("Top songs")
        assertEquals(ShelfMore.Playlist("OLAK5uy_nwXmQXaqc8nPl9_p8vZSk6_D1XkeR5VrM", "ggMCCAI%3D"), top.more)
        val songs = top.items.only<Song>()
        assertEquals(5, songs.size)
        with(songs[0]) {
            assertEquals("zfkzSJHKdhg", videoId)
            assertEquals("Dudu", title)
            assertEquals("Tarkan", artists)
            assertEquals("UCQm-Fc8TAF3c1hJffBPjxgw", artistId)
            assertEquals("Dudu", album)
            assertEquals("MPREb_wUAoFuycNbU", albumId)
            assertNull(durationText)
        }
    }

    @Test
    fun `artist album and single shelves open the discography grid`() {
        val shelves = CatalogParser.artist(fixture("browse_artist_tarkan"), "UCQm-Fc8TAF3c1hJffBPjxgw").shelves
        val albums = shelves.titled("Albums")
        assertEquals(ShelfMore.Albums("MPADUCQm-Fc8TAF3c1hJffBPjxgw", "ggMIegYIARoCAQI%3D"), albums.more)
        with(albums.items.only<AlbumItem>()[0]) {
            assertEquals("MPREb_a3divRAbgY8", browseId)
            assertEquals("Kuantum 51", title)
            assertEquals("", artists)
            assertEquals("2024", year)
            assertNull(type)
        }
        val singles = shelves.titled("Singles & EPs")
        assertEquals(ShelfMore.Albums("MPADUCQm-Fc8TAF3c1hJffBPjxgw", "ggMIegYIAhoCAQI%3D"), singles.more)
        with(singles.items.only<AlbumItem>()[0]) {
            assertEquals("Wake Up", title)
            assertEquals("Single", type)
            assertEquals("2026", year)
        }
    }

    @Test
    fun `artist video cards become songs, playlists and similar artists have no more link`() {
        val shelves = CatalogParser.artist(fixture("browse_artist_tarkan"), "UCQm-Fc8TAF3c1hJffBPjxgw").shelves
        val videos = shelves.titled("Videos")
        assertEquals(ShelfMore.Playlist("OLAK5uy_lUD4TpT1Jd6jEhYPtbCOAuOvcXoYQEHxU", "ggMCCAI%3D"), videos.more)
        with(videos.items.only<Song>()[0]) {
            assertEquals("NtAuVCJOMtE", videoId)
            assertEquals("Wake Up", title)
            assertEquals("Tarkan", artists)
            assertNull(album)
            assertTrue(thumbnailUrl!!.startsWith("https://i.ytimg.com/vi/NtAuVCJOMtE/"))
        }
        val featured = shelves.titled("Featured on")
        assertNull(featured.more)
        assertEquals("RDCLAK5uy_nd-EeKkaNaajGKQSdacTFGy2M9tnjlMK0", featured.items.only<PlaylistItem>()[0].playlistId)
        // "Playlists by" opens a channel page we do not model.
        assertNull(shelves.titled("Playlists by Tarkan").more)
        val similar = shelves.titled("Fans might also like")
        assertNull(similar.more)
        with(similar.items.only<ArtistItem>()[0]) {
            assertEquals("UCMbEi9Y4NpOFVjn_tXNg7Cg", browseId)
            assertEquals("Buray", name)
            assertEquals("11.7M monthly audience", subtitle)
        }
    }

    @Test
    fun `artist with live performances and several artists on top songs`() {
        val artist = CatalogParser.artist(fixture("browse_artist_daft_punk"), "UCRr1xG_2WIDs18a6cIiCxeA")
        assertEquals("65.2M monthly audience", artist.subtitle)
        assertEquals(8, artist.shelves.size)
        val live = artist.shelves.titled("Live performances")
        assertNull(live.more)
        assertEquals(10, live.items.only<Song>().size)
        val top = artist.shelves.titled("Top songs").items.only<Song>()
        assertEquals("Daft Punk & Julian Casablancas", top[0].artists)
        assertEquals("Daft Punk, Pharrell Williams & Nile Rodgers", top[1].artists)
    }

    @Test
    fun `discography grid lists every album`() {
        val albums = CatalogParser.artistAlbums(fixture("browse_artist_albums_tarkan"))
        assertEquals(15, albums.size)
        with(albums[0]) {
            assertEquals("MPREb_a3divRAbgY8", browseId)
            assertEquals("Kuantum 51", title)
            assertEquals("Album", type)
            assertEquals("2024", year)
            assertEquals("", artists)
        }
        assertEquals("Aacayipsin", albums[12].title)
        assertEquals("1994", albums[12].year)
    }

    // ---------------------------------------------------------------------------- playlist

    @Test
    fun `featured playlist page with header, 100 songs and a track continuation`() {
        val page = CatalogParser.playlist(fixture("browse_playlist_turkish_hits_90s"), "RDCLAK5uy_mhLCwdOhIfhWnBCZnN-B22eC2TbgXooqM")
        assertEquals("RDCLAK5uy_mhLCwdOhIfhWnBCZnN-B22eC2TbgXooqM", page.playlistId)
        assertEquals("The Turkish Hits: 90s", page.title)
        // Owned by the service itself, which the app does not name.
        assertNull(page.owner)
        assertEquals("106 songs • 7+ hours", page.summary)
        assertEquals("Unforgettable 1990s Turkish hits.", page.description)
        assertEquals(100, page.songs.size)
        assertEquals(0, page.unavailableCount)
        assertTrue(page.continuation!!.startsWith("4qmFsgKNARItVkxSRENMQUs1dXlfbWhMQ3dk"))
        // A video entry has no album.
        with(page.songs[0]) {
            assertEquals("cpp69ghR1IM", videoId)
            assertEquals("Sımarık", title)
            assertEquals("Tarkan", artists)
            assertNull(album)
            assertEquals("3:12", durationText)
        }
        with(page.songs[1]) {
            assertEquals("Divane", album)
            assertNotNull(albumId)
        }
    }

    @Test
    fun `last page of a playlist has no further continuation`() {
        val page = CatalogParser.playlistContinuation(fixture("browse_playlist_turkish_hits_90s_continuation"))
        assertEquals(6, page.songs.size)
        assertEquals(0, page.unavailableCount)
        assertNull(page.continuation)
        with(page.songs[0]) {
            assertEquals("TtOMd_ZQd6A", videoId)
            assertEquals("Haluk Levent", artists)
            assertEquals("Bu Ateş Sönmez", album)
            assertEquals("4:11", durationText)
        }
    }

    @Test
    fun `greyed out rows are counted, not returned`() {
        val page = CatalogParser.playlist(fixture("browse_playlist_classic_rock_500"), "PL0GvsLQil0MmYC96KEs_7dTNsLm1PS6JX")
        assertEquals("Top 500 Classic Rock songs", page.title)
        assertEquals("1503 Recording", page.owner)
        assertEquals("8.7M views • 248 tracks • 19 hours", page.summary)
        assertEquals(98, page.songs.size)
        assertEquals(2, page.unavailableCount)
        assertTrue(page.songs.none { it.videoId == "ybmEK64OkjA" || it.videoId == "Xgcxd9wtXUE" })
        assertTrue(page.continuation!!.startsWith("4qmFsgKHARIkVkxQTDBHdnNMUWlsME1tWUM5"))
    }

    @Test
    fun `middle page of a playlist carries the next token, channel uploads have no artist id`() {
        val page = CatalogParser.playlistContinuation(fixture("browse_playlist_classic_rock_500_continuation"))
        assertEquals(100, page.songs.size)
        assertTrue(page.continuation!!.startsWith("4qmFsgKFARIkVkxQTDBHdnNMUWlsME1tWUM5"))
        with(page.songs.single { it.videoId == "jNo3zmhXE9Y" }) {
            assertEquals("thedarkknightofsteel", artists)
            assertNull(artistId)
        }
    }

    @Test
    fun `related playlists continuation is not taken for tracks`() {
        val page = CatalogParser.playlist(fixture("browse_playlist_tarkan_en_iyiler"), "PLbITJT-3jGnZ7KyIeEcVzK6EI3diis_6f")
        assertEquals("Tarkan - En iyiler", page.title)
        assertEquals("Mert Tunca", page.owner)
        assertEquals("21K views • 60 tracks • 4 hours, 26 minutes", page.summary)
        assertEquals(59, page.songs.size)
        assertEquals(1, page.unavailableCount)
        assertTrue(page.songs.none { it.videoId == "EZnARUHxrRQ" })
        assertNull(page.continuation)
        assertEquals("2E4fmDNvEbQ", page.songs.last().videoId)
    }

    @Test
    fun `single-column artist songs list`() {
        val page = CatalogParser.playlist(fixture("browse_artist_songs_tarkan"), "OLAK5uy_nwXmQXaqc8nPl9_p8vZSk6_D1XkeR5VrM")
        assertEquals("Top songs", page.title)
        assertNull(page.owner)
        assertNull(page.summary)
        assertNotNull(page.thumbnailUrl)
        assertEquals(100, page.songs.size)
        assertTrue(page.continuation!!.startsWith("4qmFsgKVARIrVkxPTEFLNXV5X253WG1RWGFx"))
        with(page.songs[0]) {
            assertEquals("zfkzSJHKdhg", videoId)
            assertEquals("Tarkan", artists)
            assertEquals("Dudu", album)
            assertEquals("MPREb_wUAoFuycNbU", albumId)
            assertEquals("4:38", durationText)
        }
    }

    @Test
    fun `album audio playlist has no header`() {
        val page = CatalogParser.playlist(fixture("browse_playlist_olak_headerless"), "OLAK5uy_mjQZVqXRnRdjC0H4RNbWffiMqpzZ125wE")
        assertEquals("", page.title)
        assertNull(page.owner)
        assertNull(page.summary)
        assertNull(page.thumbnailUrl)
        assertNull(page.continuation)
        assertEquals(listOf("uvGdRurg-ck", "AWmTT9-1DJg", "_xgryOIbJj4"), page.songs.map { it.videoId })
        // The rows lead back to the album.
        assertTrue(page.songs.all { it.albumId == "MPREb_tYc3r7GY2KB" && it.album == "Karma" })
    }

    // -------------------------------------------------------------------------------- home

    @Test
    fun `home page skips the artist picker and keeps song and playlist shelves`() {
        val home = CatalogParser.home(fixture("browse_home"))
        assertEquals(listOf("Song mixes", "Turkish melancholy"), home.shelves.map { it.title })
        assertTrue(home.continuation!!.startsWith("4qmFsgKhAhIMRkVtdXNpY19ob21lGp"))
        val mixes = home.shelves[0]
        // "Play all" is a watch endpoint, not a page.
        assertNull(mixes.more)
        val songs = mixes.items.only<Song>()
        assertEquals(20, songs.size)
        with(songs[0]) {
            assertEquals("WQvqf1lLQws", videoId)
            assertEquals("Sebebi Yar", title)
            assertEquals("BLOK3", artists)
            assertEquals("UCZpmeLoLLb3vmxgscRyLPgw", artistId)
            assertEquals("KAYIP PERSONA", album)
            assertEquals("MPREb_jaQYKnBAjG4", albumId)
        }
        // Linked and unlinked artists mixed in one field.
        assertEquals("KAROL G, Judeline & rusowsky", songs[16].artists)
        val playlists = home.shelves[1].items.only<PlaylistItem>()
        assertEquals(10, playlists.size)
        assertEquals("Ekin Uzunlar, Neşet Ertaş, Resul Dindar, Selçuk Balcı", playlists[0].subtitle)
    }

    @Test
    fun `the service's own name never shows as a playlist owner`() {
        val playlists = search("search_featured_playlists_tarkan", SearchFilter.FEATURED_PLAYLISTS).items.only<PlaylistItem>()
        assertTrue(playlists.all { !it.subtitle.isNullOrBlank() })
        assertTrue(playlists.none { it.subtitle.orEmpty().contains("YouTube Music") })
        assertTrue(playlists.none { it.subtitle.orEmpty().trim().let { s -> s.startsWith("•") || s.endsWith("•") } })
    }

    @Test
    fun `home continuation brings more shelves`() {
        val home = CatalogParser.homeContinuation(fixture("browse_home_continuation"))
        assertEquals(
            listOf("Trending community playlists", "What's Left of Summer 2026", "Take it easy"),
            home.shelves.map { it.title },
        )
        assertEquals(listOf(10, 10, 5), home.shelves.map { it.items.size })
        assertTrue(home.continuation!!.startsWith("4qmFsgKhAhIMRkVtdXNpY19ob21lGp"))
        assertEquals("Külüstür Hafıza • 2.6M views", (home.shelves[0].items[0] as PlaylistItem).subtitle)
        assertFalse(home.shelves.any { it.more != null })
    }
}
