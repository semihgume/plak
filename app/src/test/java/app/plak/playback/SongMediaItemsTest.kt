package app.plak.playback

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import app.plak.innertube.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SongMediaItemsTest {
    private val song = Song("dQw4w9WgXcQ", "Title", "Artist", "Album", "3:33", "https://img.example/x.jpg")

    @Test
    fun songToItemAndBackKeepsTheArtistAndAlbumIds() {
        val withIds = song.copy(artistId = "UCartist", albumId = "MPREb_album")
        assertEquals(withIds, withIds.toMediaItem().toSongOrNull())
        assertEquals(song.copy(albumId = "MPREb_album"), song.copy(albumId = "MPREb_album").toMediaItem().toSongOrNull())
        assertEquals(song, song.toMediaItem().toSongOrNull())
    }

    @Test
    fun anItemWithoutTheIdExtrasGivesNullIds() {
        val item = MediaItem.Builder()
            .setMediaId(song.videoId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle("Title")
                    .setArtist("Artist")
                    .setExtras(Bundle().apply { putString("app.plak.durationText", "3:33") })
                    .build(),
            )
            .build()
        val back = item.toSongOrNull()!!
        assertNull(back.artistId)
        assertNull(back.albumId)
        assertEquals("3:33", back.durationText)
    }

    @Test
    fun malformedIdExtrasBecomeNull() {
        val item = song.copy(artistId = "UC bad", albumId = "x".repeat(129)).toMediaItem()
        val back = item.toSongOrNull()!!
        assertNull(back.artistId)
        assertNull(back.albumId)
    }
}
