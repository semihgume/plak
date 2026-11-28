package app.plak.innertube

import app.plak.innertube.ServiceLink.AlbumLink
import app.plak.innertube.ServiceLink.ArtistLink
import app.plak.innertube.ServiceLink.PlaylistLink
import app.plak.innertube.ServiceLink.SongLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ServiceLinksTest {
    private val video = "dQw4w9WgXcQ"
    private val channel = "UCQm-Fc8TAF3c1hJffBPjxgw"
    private val album = "MPREb_tYc3r7GY2KB"
    private val olak = "OLAK5uy_mjQZVqXRnRdjC0H4RNbWffiMqpzZ125wE"
    private val list = "PLabcdefghijklmnopqrstuvwxyz012345"

    private fun parsesTo(expected: ServiceLink?, vararg urls: String) {
        for (url in urls) assertEquals(url, expected, ServiceLinks.parse(url))
    }

    // ------------------------------------------------------------------------------ songs

    @Test
    fun `watch links on every host are songs`() {
        parsesTo(
            SongLink(video),
            "https://music.youtube.com/watch?v=$video",
            "https://www.youtube.com/watch?v=$video",
            "https://m.youtube.com/watch?v=$video",
            "https://youtube.com/watch?v=$video",
            "http://music.youtube.com/watch?v=$video",
            "HTTPS://MUSIC.YOUTUBE.COM/watch?v=$video",
            "https://music.youtube.com:443/watch?v=$video",
            "  https://music.youtube.com/watch?v=$video\n",
        )
    }

    @Test
    fun `extra parameters are ignored, a list too`() {
        parsesTo(
            SongLink(video),
            "https://music.youtube.com/watch?v=$video&si=AbC-123_x",
            "https://music.youtube.com/watch?si=x&v=$video&feature=share",
            "https://music.youtube.com/watch?v=$video&list=$list",
            "https://music.youtube.com/watch?v=$video&list=RDAMVM$video#t=30",
            "https://www.youtube.com/watch?v=$video&t=42s",
            // The first v counts.
            "https://music.youtube.com/watch?v=$video&v=xxxxxxxxxxx",
        )
    }

    @Test
    fun `short links are songs`() {
        parsesTo(
            SongLink(video),
            "https://youtu.be/$video",
            "https://youtu.be/$video?si=Qw3rTy",
            "http://youtu.be/$video/",
            "youtu.be/$video",
        )
    }

    @Test
    fun `a link without a scheme is read when it starts with one of the hosts`() {
        parsesTo(SongLink(video), "music.youtube.com/watch?v=$video", "www.youtube.com/watch?v=$video")
        parsesTo(PlaylistLink(list), "youtube.com/playlist?list=$list")
    }

    @Test
    fun `malformed video ids are rejected`() {
        parsesTo(
            null,
            "https://music.youtube.com/watch?v=short",
            "https://music.youtube.com/watch?v=${video}X",
            "https://music.youtube.com/watch?v=dQw4w9WgXc%51",
            "https://music.youtube.com/watch?v=dQw4w9WgXc!",
            "https://music.youtube.com/watch?v=",
            "https://music.youtube.com/watch?list=$list",
            "https://music.youtube.com/watch",
            "https://music.youtube.com/watch/$video",
            "https://youtu.be/",
            "https://youtu.be/short",
            "https://youtu.be/$video/extra",
            "https://youtu.be/watch?v=$video",
        )
    }

    // -------------------------------------------------------------- albums, artists, lists

    @Test
    fun `album, artist and playlist pages`() {
        parsesTo(AlbumLink(album), "https://music.youtube.com/browse/$album", "https://music.youtube.com/browse/$album/")
        parsesTo(
            ArtistLink(channel),
            "https://music.youtube.com/channel/$channel",
            "https://www.youtube.com/channel/$channel",
            "https://music.youtube.com/browse/$channel",
        )
        parsesTo(
            PlaylistLink(list),
            "https://music.youtube.com/playlist?list=$list",
            "https://www.youtube.com/playlist?list=$list&si=abc",
            "https://music.youtube.com/playlist?list=VL$list",
            "https://music.youtube.com/browse/VL$list",
        )
        parsesTo(PlaylistLink(olak), "https://music.youtube.com/playlist?list=$olak")
        parsesTo(PlaylistLink("RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs"), "https://music.youtube.com/playlist?list=RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs")
    }

    @Test
    fun `an album's audio playlist is recognised as such`() {
        assertTrue(PlaylistLink(olak).isAlbumAudio)
        assertFalse(PlaylistLink(list).isAlbumAudio)
    }

    @Test
    fun `malformed or unknown page ids are rejected`() {
        parsesTo(
            null,
            "https://music.youtube.com/browse/MPREb_",
            "https://music.youtube.com/browse/FEmusic_home",
            "https://music.youtube.com/browse/MPADUCQm-Fc8TAF3c1hJffBPjxgw",
            "https://music.youtube.com/browse/VL",
            "https://music.youtube.com/browse/$album/extra",
            "https://music.youtube.com/browse",
            "https://music.youtube.com/channel/UCshort",
            "https://music.youtube.com/channel/${channel}X",
            "https://music.youtube.com/channel/$channel/videos",
            "https://music.youtube.com/channel/@someone",
            // Personal lists (liked music, watch later) are short and need an account.
            "https://music.youtube.com/playlist?list=LM",
            "https://www.youtube.com/playlist?list=WL",
            "https://music.youtube.com/playlist?list=PL%2Fabcdefghijklmn",
            "https://music.youtube.com/playlist?list=PL<script>abcdefgh",
            "https://music.youtube.com/playlist",
            "https://music.youtube.com/playlist/$list",
            "https://youtu.be/playlist?list=$list",
            "https://music.youtube.com/",
            "https://music.youtube.com",
            "https://music.youtube.com/search?q=tarkan",
            "https://www.youtube.com/shorts/$video",
            "https://www.youtube.com/@someone",
        )
    }

    // ---------------------------------------------------------------------- hostile input

    @Test
    fun `other and look-alike hosts are rejected`() {
        parsesTo(
            null,
            "https://music.youtube.com.evil.example/watch?v=$video",
            "https://evil.example/music.youtube.com/watch?v=$video",
            "https://evil.example/watch?v=$video",
            "https://music.youtube.co/watch?v=$video",
            "https://musicyoutube.com/watch?v=$video",
            "https://music-youtube.com/watch?v=$video",
            "https://notyoutube.com/watch?v=$video",
            "https://youtube.com.evil.example/playlist?list=$list",
            "https://evil.youtu.be/$video",
            "https://youtu.be.evil.example/$video",
            "https://www.youtu.be/$video",
            "https://music.youtube.com./watch?v=$video",
            "https://music.yоutube.com/watch?v=$video", // Cyrillic "о"
            "music.youtube.com.evil.example/watch?v=$video",
            "https://evil.example/?u=https://music.youtube.com/watch?v=$video",
        )
    }

    @Test
    fun `user info, odd ports and other schemes are rejected`() {
        parsesTo(
            null,
            "https://music.youtube.com@evil.example/watch?v=$video",
            "https://user:pass@music.youtube.com/watch?v=$video",
            "https://music.youtube.com:8443/watch?v=$video",
            "ftp://music.youtube.com/watch?v=$video",
            "javascript:alert(1)//music.youtube.com/watch?v=$video",
            "intent://music.youtube.com/watch?v=$video#Intent;scheme=https;end",
            "file:///music.youtube.com/watch?v=$video",
            "content://music.youtube.com/watch?v=$video",
            "vnd.youtube:$video",
            "https:music.youtube.com/watch?v=$video",
            "//music.youtube.com/watch?v=$video",
        )
    }

    @Test
    fun `garbage is rejected without throwing`() {
        parsesTo(
            null,
            "",
            "   ",
            "tarkan karma",
            "https://",
            "https://music.youtube.com/watch?v=$video with spaces",
            "https://music.youtube.com/wat ch?v=$video",
            "https://[::1/watch?v=$video",
            "https://music.youtube.com/watch?v=$video%",
            "https://music.youtube.com/watch?%%%",
            "https://music.youtube.com/watch?&&&=&v",
            "\u0000https://music.youtube.com/watch?v=$video",
            "https://music.youtube.com/" + "a/".repeat(5_000),
        )
    }

    // ---------------------------------------------------------------------- finding in text

    @Test
    fun `a link is found inside shared text`() {
        assertEquals(
            SongLink(video),
            ServiceLinks.find("Never Gonna Give You Up - Rick Astley https://music.youtube.com/watch?v=$video&si=x"),
        )
        assertEquals(SongLink(video), ServiceLinks.find("Listen to this: (https://youtu.be/$video)."))
        assertEquals(SongLink(video), ServiceLinks.find("“https://youtu.be/$video”"))
        assertEquals(SongLink(video), ServiceLinks.find("Şarkı https://youtu.be/$video"))
        assertEquals(PlaylistLink(list), ServiceLinks.find("My list\nhttps://music.youtube.com/playlist?list=$list\n"))
        assertEquals(AlbumLink(album), ServiceLinks.find("<https://music.youtube.com/browse/$album>"))
    }

    @Test
    fun `the first of our links wins and strangers are skipped`() {
        val text = "see https://evil.example/watch?v=$video or https://music.youtube.com.evil.example/x " +
            "then https://music.youtube.com/channel/$channel and https://youtu.be/$video"
        assertEquals(ArtistLink(channel), ServiceLinks.find(text))
    }

    @Test
    fun `text without a link of ours gives nothing`() {
        assertNull(ServiceLinks.find(""))
        assertNull(ServiceLinks.find("tarkan şımarık"))
        assertNull(ServiceLinks.find("youtube.com"))
        assertNull(ServiceLinks.find("https://example.com/watch?v=$video"))
        assertNull(ServiceLinks.find("x".repeat(100_000)))
    }

    // ---------------------------------------------------------------------------- building

    @Test
    fun `built links are canonical and read back`() {
        assertEquals("https://music.youtube.com/watch?v=$video", ServiceLinks.song(video))
        assertEquals("https://music.youtube.com/browse/$album", ServiceLinks.album(album))
        assertEquals("https://music.youtube.com/playlist?list=$olak", ServiceLinks.album(album, olak))
        assertEquals("https://music.youtube.com/channel/$channel", ServiceLinks.artist(channel))
        assertEquals("https://music.youtube.com/playlist?list=$list", ServiceLinks.playlist(list))
        assertEquals("https://music.youtube.com/playlist?list=$list", ServiceLinks.playlist("VL$list"))

        assertEquals(SongLink(video), ServiceLinks.parse(ServiceLinks.song(video)))
        assertEquals(AlbumLink(album), ServiceLinks.parse(ServiceLinks.album(album)))
        assertEquals(PlaylistLink(olak), ServiceLinks.parse(ServiceLinks.album(album, olak)))
        assertEquals(ArtistLink(channel), ServiceLinks.parse(ServiceLinks.artist(channel)))
        assertEquals(PlaylistLink(list), ServiceLinks.parse(ServiceLinks.playlist(list)))
    }

    @Test
    fun `an audio playlist that is not one falls back to the album page`() {
        assertEquals("https://music.youtube.com/browse/$album", ServiceLinks.album(album, list))
    }

    @Test
    fun `building from a malformed id throws`() {
        assertThrows(IllegalArgumentException::class.java) { ServiceLinks.song("x") }
        assertThrows(IllegalArgumentException::class.java) { ServiceLinks.song("$video&x=1") }
        assertThrows(IllegalArgumentException::class.java) { ServiceLinks.album("PL123") }
        assertThrows(IllegalArgumentException::class.java) { ServiceLinks.artist("MPREb_tYc3r7GY2KB") }
        assertThrows(IllegalArgumentException::class.java) { ServiceLinks.playlist("LM") }
        assertThrows(IllegalArgumentException::class.java) { ServiceLinks.playlist("PL/../../etc/passwd") }
    }
}
