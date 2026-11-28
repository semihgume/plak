package app.plak.ui

import app.plak.innertube.ServiceLink
import app.plak.innertube.ServiceLinks
import app.plak.innertube.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareContentTest {
    @Test
    fun `a song is shared as title and artist, then its link`() {
        val content = ShareContent.song(Song("dQw4w9WgXcQ", " Never Gonna Give You Up ", "Rick Astley", null, null, null))!!
        assertEquals("Never Gonna Give You Up – Rick Astley", content.label)
        assertEquals("Never Gonna Give You Up – Rick Astley\nhttps://music.youtube.com/watch?v=dQw4w9WgXcQ", content.text)
        // Shared back to the app, the text opens the same song.
        assertEquals(ServiceLink.SongLink("dQw4w9WgXcQ"), ServiceLinks.find(content.text))
    }

    @Test
    fun `labels leave out what is blank`() {
        assertEquals("Title", ShareContent.label("Title", " "))
        assertEquals("Artist", ShareContent.label("", "Artist"))
        assertEquals("", ShareContent.label(" ", null))
        val bare = ShareContent.song(Song("dQw4w9WgXcQ", "", "", null, null, null))!!
        assertEquals("https://music.youtube.com/watch?v=dQw4w9WgXcQ", bare.text)
    }

    @Test
    fun `albums, artists and playlists`() {
        assertEquals(
            "https://music.youtube.com/playlist?list=OLAK5uy_mjQZVqXRnRdjC0H4RNbWffiMqpzZ125wE",
            ShareContent.album("Karma", "Tarkan", "MPREb_tYc3r7GY2KB", "OLAK5uy_mjQZVqXRnRdjC0H4RNbWffiMqpzZ125wE")!!.link,
        )
        assertEquals("Karma – Tarkan", ShareContent.album("Karma", "Tarkan", "MPREb_tYc3r7GY2KB")!!.label)
        assertEquals(
            "https://music.youtube.com/browse/MPREb_tYc3r7GY2KB",
            ShareContent.album("Karma", "Tarkan", "MPREb_tYc3r7GY2KB")!!.link,
        )
        assertEquals(
            "Tarkan\nhttps://music.youtube.com/channel/UCQm-Fc8TAF3c1hJffBPjxgw",
            ShareContent.artist("Tarkan", "UCQm-Fc8TAF3c1hJffBPjxgw")!!.text,
        )
        assertEquals(
            "https://music.youtube.com/playlist?list=PLabcdefghijklmnopqrstuvwxyz012345",
            ShareContent.playlist("Mix", "VLPLabcdefghijklmnopqrstuvwxyz012345")!!.link,
        )
    }

    @Test
    fun `an id no link can be built from shares nothing`() {
        assertNull(ShareContent.song(Song("local-1", "T", "A", null, null, null)))
        assertNull(ShareContent.artist("X", "not-a-channel"))
        assertNull(ShareContent.playlist("X", "LM"))
    }
}
