package app.plak.ui

import app.plak.downloads.DownloadState
import app.plak.downloads.DownloadStatus
import app.plak.downloads.DownloadedSong
import app.plak.downloads.Downloads
import app.plak.downloads.StorageUse
import app.plak.innertube.Song
import app.plak.settings.AppSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class DownloadUiHelpersTest {
    private fun song(id: String) = Song(id, "Title $id", "Artist", null, "3:00", null)
    private fun done() = DownloadState(DownloadStatus.DOWNLOADED, 100)
    private fun downloading(percent: Int) = DownloadState(DownloadStatus.DOWNLOADING, percent)
    private val queued = DownloadState(DownloadStatus.QUEUED)
    private val failed = DownloadState(DownloadStatus.FAILED)

    // --- the song menu ---

    @Test
    fun `a song nothing keeps offers Download`() {
        assertEquals(SongDownloadAction.DOWNLOAD, songDownloadAction(pinned = false, kept = false, liked = false, downloadLiked = false))
        // Liked, but liked songs are not downloaded.
        assertEquals(SongDownloadAction.DOWNLOAD, songDownloadAction(pinned = false, kept = false, liked = true, downloadLiked = false))
    }

    @Test
    fun `a pinned song offers Remove download whatever else keeps it`() {
        assertEquals(SongDownloadAction.REMOVE, songDownloadAction(pinned = true, kept = true, liked = false, downloadLiked = false))
        assertEquals(SongDownloadAction.REMOVE, songDownloadAction(pinned = true, kept = true, liked = true, downloadLiked = true))
        // Pinned a moment ago, before the engine listed it.
        assertEquals(SongDownloadAction.REMOVE, songDownloadAction(pinned = true, kept = false, liked = false, downloadLiked = false))
    }

    @Test
    fun `a song kept through likes says so instead of offering a removal that does nothing`() {
        assertEquals(
            SongDownloadAction.KEPT_WITH_LIKED,
            songDownloadAction(pinned = false, kept = true, liked = true, downloadLiked = true),
        )
        // The engine has not caught up with the like yet: pinning now would be pointless.
        assertEquals(
            SongDownloadAction.KEPT_WITH_LIKED,
            songDownloadAction(pinned = false, kept = false, liked = true, downloadLiked = true),
        )
    }

    @Test
    fun `a kept song neither pinned nor kept through likes is kept by a playlist`() {
        assertEquals(
            SongDownloadAction.KEPT_WITH_PLAYLIST,
            songDownloadAction(pinned = false, kept = true, liked = false, downloadLiked = true),
        )
        assertEquals(
            SongDownloadAction.KEPT_WITH_PLAYLIST,
            songDownloadAction(pinned = false, kept = true, liked = true, downloadLiked = false),
        )
    }

    @Test
    fun `a song of a downloaded album says so, even before the engine has listed it`() {
        val inAlbum = { kept: Boolean -> songDownloadAction(pinned = false, kept = kept, liked = false, downloadLiked = false, inPinnedAlbum = true) }
        assertEquals(SongDownloadAction.KEPT_WITH_ALBUM, inAlbum(true))
        assertEquals(SongDownloadAction.KEPT_WITH_ALBUM, inAlbum(false))
        // The song's own pin and the likes come first, as for playlists.
        assertEquals(
            SongDownloadAction.REMOVE,
            songDownloadAction(pinned = true, kept = true, liked = false, downloadLiked = false, inPinnedAlbum = true),
        )
        assertEquals(
            SongDownloadAction.KEPT_WITH_LIKED,
            songDownloadAction(pinned = false, kept = true, liked = true, downloadLiked = true, inPinnedAlbum = true),
        )
        // Not in a downloaded album: a kept song is kept by a playlist, as before.
        assertEquals(
            SongDownloadAction.KEPT_WITH_PLAYLIST,
            songDownloadAction(pinned = false, kept = true, liked = false, downloadLiked = false, inPinnedAlbum = false),
        )
    }

    // --- progress and summaries ---

    @Test
    fun `progress counts distinct songs by state`() {
        val states = mapOf("a" to done(), "b" to downloading(40), "c" to queued, "d" to failed)
        val progress = downloadProgress(listOf("a", "b", "c", "d", "e", "a"), states)
        assertEquals(DownloadProgress(total = 5, downloaded = 1, downloading = 1, queued = 1, failed = 1), progress)
        assertEquals(4, progress.kept)
    }

    @Test
    fun `progress does not change with the percentage, so summaries do not tick`() {
        val ids = listOf("a", "b")
        assertEquals(
            downloadProgress(ids, mapOf("a" to downloading(10))),
            downloadProgress(ids, mapOf("a" to downloading(90))),
        )
    }

    @Test
    fun `summary when the toggle is on`() {
        assertEquals(DownloadSummary.Partial(12, 30, 0), downloadSummary(DownloadProgress(30, 12, 3, 15, 0), enabled = true))
        assertEquals(DownloadSummary.Partial(0, 30, 2), downloadSummary(DownloadProgress(30, 0, 0, 28, 2), enabled = true))
        assertEquals(DownloadSummary.AllDone(30), downloadSummary(DownloadProgress(30, 30, 0, 0, 0), enabled = true))
    }

    @Test
    fun `summary when the toggle is off`() {
        assertEquals(DownloadSummary.Hint, downloadSummary(DownloadProgress(30, 0, 0, 0, 0), enabled = false))
        // Some songs are on the phone for other reasons; failures are not this toggle's business.
        assertEquals(DownloadSummary.Partial(5, 30, 0), downloadSummary(DownloadProgress(30, 5, 0, 0, 1), enabled = false))
        assertEquals(DownloadSummary.AllDone(3), downloadSummary(DownloadProgress(3, 3, 0, 0, 0), enabled = false))
    }

    @Test
    fun `an empty set shows the hint`() {
        assertEquals(DownloadSummary.Hint, downloadSummary(DownloadProgress.EMPTY, enabled = true))
        assertEquals(DownloadSummary.Hint, downloadSummary(DownloadProgress.EMPTY, enabled = false))
    }

    @Test
    fun `turning off is confirmed only when something would be deleted`() {
        assertFalse(confirmTurningOff(DownloadProgress(30, 0, 0, 30, 0)))
        assertFalse(confirmTurningOff(DownloadProgress(30, 0, 0, 0, 4)))
        assertTrue(confirmTurningOff(DownloadProgress(30, 1, 0, 0, 0)))
        assertTrue(confirmTurningOff(DownloadProgress(30, 0, 1, 0, 0)))
    }

    // --- the Downloads screen list ---

    @Test
    fun `progress ticks do not change the list layout`() {
        val a = song("a")
        val before = listOf(DownloadedSong(a, downloading(10), bytes = 100_000))
        val after = listOf(DownloadedSong(a, downloading(60), bytes = 600_000))
        assertEquals(downloadListLayoutKey(before), downloadListLayoutKey(after))
    }

    @Test
    fun `finishing, failing or a new song change the list layout`() {
        val a = song("a")
        val running = listOf(DownloadedSong(a, downloading(99), bytes = 990_000))
        assertNotEquals(downloadListLayoutKey(running), downloadListLayoutKey(listOf(DownloadedSong(a, done(), 1_000_000))))
        assertNotEquals(downloadListLayoutKey(running), downloadListLayoutKey(listOf(DownloadedSong(a, failed, 0))))
        assertNotEquals(
            downloadListLayoutKey(running),
            downloadListLayoutKey(running + DownloadedSong(song("b"), queued, 0)),
        )
        // A finished song's size is shown, so a corrected size is a change.
        assertNotEquals(
            downloadListLayoutKey(listOf(DownloadedSong(a, done(), 1_000))),
            downloadListLayoutKey(listOf(DownloadedSong(a, done(), 2_000))),
        )
    }

    @Test
    fun `play and shuffle take only fully downloaded songs, in order`() {
        val list = listOf(
            DownloadedSong(song("a"), done(), 1),
            DownloadedSong(song("b"), downloading(50), 1),
            DownloadedSong(song("c"), failed, 0),
            DownloadedSong(song("d"), done(), 1),
            DownloadedSong(song("e"), queued, 0),
        )
        assertEquals(listOf("a", "d"), playableDownloads(list).map { it.videoId })
    }

    @Test
    fun `the Downloads screen logic works against a fake engine`() = runBlocking {
        val fake = FakeDownloads()
        fake.list.value = listOf(
            DownloadedSong(song("a"), done(), 4 * 1024 * 1024),
            DownloadedSong(song("b"), downloading(20), 512 * 1024),
            DownloadedSong(song("c"), failed, 0),
        )
        fake.states.value = fake.list.value.associate { it.song.videoId to it.state }
        val songs = fake.songs().first()
        val progress = downloadProgress(songs.map { it.song.videoId }, fake.states.value)
        assertEquals(DownloadProgress(3, 1, 1, 0, 1), progress)
        assertEquals(listOf("a"), playableDownloads(songs).map { it.videoId })

        fake.setSongPinned(song("a"), pinned = true)
        val pinned = fake.pinnedSongIds().first()
        val action = songDownloadAction("a" in pinned, "a" in fake.states.value, liked = false, downloadLiked = false)
        assertEquals(SongDownloadAction.REMOVE, action)
        val other = songDownloadAction("b" in pinned, "b" in fake.states.value, liked = false, downloadLiked = false)
        assertEquals(SongDownloadAction.KEPT_WITH_PLAYLIST, other)
    }

    // --- sizes ---

    @Test
    fun `sizes in English`() {
        val en = Locale.US
        assertEquals("0 MB", formatBytes(0, en))
        assertEquals("1 KB", formatBytes(10, en))
        assertEquals("740 KB", formatBytes(740 * 1024, en))
        assertEquals("3.4 MB", formatBytes((3.4 * 1024 * 1024).toLong(), en))
        assertEquals("340 MB", formatBytes(340L * 1024 * 1024, en))
        assertEquals("1,023 MB", formatBytes(1023L * 1024 * 1024, en))
        assertEquals("1 GB", formatBytes(1024L * 1024 * 1024 - 1, en))
        assertEquals("1.5 GB", formatBytes(1536L * 1024 * 1024, en))
        assertEquals("12 GB", formatBytes(12L * 1024 * 1024 * 1024, en))
    }

    @Test
    fun `sizes in Turkish use a decimal comma`() {
        val tr = Locale.forLanguageTag("tr-TR")
        assertEquals("1,5 GB", formatBytes(1536L * 1024 * 1024, tr))
        assertEquals("3,4 MB", formatBytes((3.4 * 1024 * 1024).toLong(), tr))
    }

    @Test
    fun `the cache choices read as round sizes`() {
        assertEquals(
            listOf("500 MB", "1 GB", "4 GB"),
            AppSettings.CACHE_LIMIT_CHOICES_BYTES.map { formatBytes(it, Locale.US) },
        )
    }

    @Test
    fun `cache limit options include an unusual current value`() {
        val choices = AppSettings.CACHE_LIMIT_CHOICES_BYTES
        assertEquals(choices, cacheLimitOptions(AppSettings.DEFAULT_CACHE_LIMIT_BYTES, choices))
        val odd = 200L * 1024 * 1024
        assertEquals(listOf(odd) + choices, cacheLimitOptions(odd, choices))
    }
}

/** An in-memory download engine: pins are recorded, states and the list are set by the test. */
private class FakeDownloads : Downloads {
    override val states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val list = MutableStateFlow<List<DownloadedSong>>(emptyList())
    private val pinnedSongs = MutableStateFlow<Set<String>>(emptySet())
    private val pinnedPlaylists = MutableStateFlow<Set<Long>>(emptySet())

    override fun songs(): Flow<List<DownloadedSong>> = list
    override suspend fun getDownloadedSongs(): List<Song> = playableDownloads(list.value)
    override fun pinnedSongIds(): Flow<Set<String>> = pinnedSongs
    override suspend fun setSongPinned(song: Song, pinned: Boolean) {
        pinnedSongs.value = if (pinned) pinnedSongs.value + song.videoId else pinnedSongs.value - song.videoId
    }
    override fun pinnedPlaylistIds(): Flow<Set<Long>> = pinnedPlaylists
    override suspend fun setPlaylistPinned(playlistId: Long, pinned: Boolean) {
        pinnedPlaylists.value = if (pinned) pinnedPlaylists.value + playlistId else pinnedPlaylists.value - playlistId
    }
    override fun pinnedAlbumIds(): Flow<Set<String>> = MutableStateFlow(emptySet())
    override fun pinnedAlbumSongIds(): Flow<Set<String>> = MutableStateFlow(emptySet())
    override suspend fun setAlbumPinned(albumId: String, pinned: Boolean) = Unit
    override suspend fun retry(videoId: String) = Unit
    override suspend fun retryFailed() = Unit
    override suspend fun removeAll() {
        pinnedSongs.value = emptySet()
        pinnedPlaylists.value = emptySet()
        list.value = emptyList()
        states.value = emptyMap()
    }
    override val storage: Flow<StorageUse> = list.map { songs -> StorageUse(songs.sumOf { it.bytes }, 0, 0) }
    override suspend fun clearCache() = Unit
}
