package app.plak.downloads

import app.plak.innertube.Song
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadRequestDataTest {
    private val song = Song("dQw4w9WgXcQ", "Gidiyorum / “Şarkı”", "Sezen Aksu", null, "4:01", "https://i.ytimg.com/vi/x/hq.jpg")

    @Test
    fun roundTripKeepsTheSongAndWhenItWasKept() {
        val data = DownloadRequestData.of(song, keptSince = 1234L)
        val back = DownloadRequestData.decode(song.videoId, data.encode())
        assertEquals(data, back)
        assertEquals(song, back.toSong())
        assertEquals(1234L, back.keptSince)
    }

    @Test
    fun unreadableOrForeignDataGivesABareEntryNamedAfterTheVideoId() {
        val bare = DownloadRequestData(song.videoId, title = song.videoId, artists = "")
        assertEquals(bare, DownloadRequestData.decode(song.videoId, null))
        assertEquals(bare, DownloadRequestData.decode(song.videoId, ByteArray(0)))
        assertEquals(bare, DownloadRequestData.decode(song.videoId, "{not json".toByteArray()))
        val other = DownloadRequestData.of(song.copy(videoId = "aaaaaaaaaaa"), 1L).encode()
        assertEquals(bare, DownloadRequestData.decode(song.videoId, other))
    }

    @Test
    fun roundTripKeepsTheArtistAndAlbumIds() {
        val withIds = song.copy(artistId = "UCartist", albumId = "MPREb_album")
        val back = DownloadRequestData.decode(song.videoId, DownloadRequestData.of(withIds, keptSince = 9L).encode())
        assertEquals(withIds, back.toSong())
        assertEquals(9L, back.keptSince)
    }

    @Test
    fun aRecordWrittenBeforeTheIdsWereKeptLoadsWithNullIds() {
        val text = """{"videoId":"dQw4w9WgXcQ","title":"T","artists":"A","album":"Al","keptSince":5}"""
        val back = DownloadRequestData.decode("dQw4w9WgXcQ", text.toByteArray())
        assertEquals(Song("dQw4w9WgXcQ", "T", "A", "Al", null, null), back.toSong())
        assertEquals(5L, back.keptSince)
    }

    @Test
    fun malformedIdsBecomeNull() {
        val text = """{"videoId":"dQw4w9WgXcQ","title":"T","artists":"A","artistId":"UC x","albumId":"MPREb_ok"}"""
        val back = DownloadRequestData.decode("dQw4w9WgXcQ", text.toByteArray())
        assertEquals(null, back.artistId)
        assertEquals("MPREb_ok", back.albumId)
        assertEquals(null, back.toSong().artistId)
    }

    @Test
    fun unknownFieldsFromALaterVersionAreIgnored() {
        val text = """{"videoId":"dQw4w9WgXcQ","title":"T","artists":"A","keptSince":5,"future":true}"""
        assertEquals(DownloadRequestData("dQw4w9WgXcQ", "T", "A", keptSince = 5), DownloadRequestData.decode("dQw4w9WgXcQ", text.toByteArray()))
    }
}
