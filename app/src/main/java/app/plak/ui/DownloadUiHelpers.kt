package app.plak.ui

import app.plak.downloads.DownloadState
import app.plak.downloads.DownloadStatus
import app.plak.downloads.DownloadedSong
import app.plak.innertube.Song
import java.text.NumberFormat
import java.util.Locale

/** Pure helpers for the download UI; free of Android and Compose so they can be unit tested. */

/**
 * What a song's download entry offers. A song can be kept without being pinned itself (a
 * downloaded playlist or album contains it, or it is liked while "download liked songs" is on); removing
 * the pin would then do nothing, so the entry says why the song is kept instead.
 */
enum class SongDownloadAction {
    /** Not kept: pin it. */
    DOWNLOAD,

    /** Pinned on its own: unpin it. Another reason may still keep the file. */
    REMOVE,

    /** Kept because it is liked and liked songs are downloaded. */
    KEPT_WITH_LIKED,

    /** Not pinned, not through likes: a downloaded saved album contains it. */
    KEPT_WITH_ALBUM,

    /** Kept, not pinned, not through likes or an album: a downloaded playlist contains it. */
    KEPT_WITH_PLAYLIST,
}

/**
 * @param inPinnedAlbum a downloaded saved album contains the song. When a downloaded playlist
 *   contains it too, the album is named; once that is turned off, the playlist is.
 */
fun songDownloadAction(
    pinned: Boolean,
    kept: Boolean,
    liked: Boolean,
    downloadLiked: Boolean,
    inPinnedAlbum: Boolean = false,
): SongDownloadAction = when {
    pinned -> SongDownloadAction.REMOVE
    // Before the engine has caught up with a new like the song is not kept yet, but it will be.
    liked && downloadLiked -> SongDownloadAction.KEPT_WITH_LIKED
    // Likewise for a song of a pinned album.
    inPinnedAlbum -> SongDownloadAction.KEPT_WITH_ALBUM
    kept -> SongDownloadAction.KEPT_WITH_PLAYLIST
    else -> SongDownloadAction.DOWNLOAD
}

/** How far a set of songs (a playlist, the liked songs, all downloads) is on its way to the phone. */
data class DownloadProgress(
    val total: Int,
    val downloaded: Int,
    val downloading: Int,
    val queued: Int,
    val failed: Int,
) {
    /** Kept in any state. */
    val kept: Int get() = downloaded + downloading + queued + failed

    companion object {
        val EMPTY = DownloadProgress(0, 0, 0, 0, 0)
    }
}

/** Counts the distinct songs of [videoIds] by their state in [states]; songs not kept count only in the total. */
fun downloadProgress(videoIds: Collection<String>, states: Map<String, DownloadState>): DownloadProgress {
    var total = 0
    var downloaded = 0
    var downloading = 0
    var queued = 0
    var failed = 0
    val seen = HashSet<String>(videoIds.size)
    for (id in videoIds) {
        if (!seen.add(id)) continue
        total++
        when (states[id]?.status) {
            DownloadStatus.DOWNLOADED -> downloaded++
            DownloadStatus.DOWNLOADING -> downloading++
            DownloadStatus.QUEUED -> queued++
            DownloadStatus.FAILED -> failed++
            null -> Unit
        }
    }
    return DownloadProgress(total, downloaded, downloading, queued, failed)
}

/** The one-line summary under a "Download" toggle. */
sealed interface DownloadSummary {
    /** Nothing of it is downloaded and the toggle is off: say what the toggle is for. */
    data object Hint : DownloadSummary

    /** Every song is downloaded. */
    data class AllDone(val total: Int) : DownloadSummary

    /** [downloaded] of [total]; [failed] is shown when non-zero. */
    data class Partial(val downloaded: Int, val total: Int, val failed: Int) : DownloadSummary
}

fun downloadSummary(progress: DownloadProgress, enabled: Boolean): DownloadSummary = when {
    progress.total == 0 -> DownloadSummary.Hint
    progress.downloaded == progress.total -> DownloadSummary.AllDone(progress.total)
    // Off but some songs are kept for other reasons: still worth saying how many play offline.
    !enabled && progress.downloaded == 0 -> DownloadSummary.Hint
    // Off: failures belong to whatever keeps those songs, not to this toggle.
    !enabled -> DownloadSummary.Partial(progress.downloaded, progress.total, failed = 0)
    else -> DownloadSummary.Partial(progress.downloaded, progress.total, progress.failed)
}

/**
 * Turning a download off deletes files, which costs data to undo; ask first when anything of it
 * is on the phone or on its way.
 */
fun confirmTurningOff(progress: DownloadProgress): Boolean = progress.downloaded + progress.downloading > 0

/**
 * The parts of the download list that change what the Downloads screen lays out: which songs,
 * in which state, and the size of finished ones. Progress percentages and the growing size of a
 * running download are left out, so the list does not re-emit on every progress tick (rows read
 * their progress themselves).
 */
fun downloadListLayoutKey(songs: List<DownloadedSong>): List<Any> = songs.map {
    Triple(it.song, it.state.status, if (it.state.status == DownloadStatus.DOWNLOADED) it.bytes else -1L)
}

/** The fully downloaded songs, in list order: what "Play" and "Shuffle" on the Downloads screen play. */
fun playableDownloads(songs: List<DownloadedSong>): List<Song> =
    songs.filter { it.state.status == DownloadStatus.DOWNLOADED }.map { it.song }

/** The cache limit choices to offer: the standard ones, plus the current value if it is not one of them. */
fun cacheLimitOptions(current: Long, choices: List<Long>): List<Long> = (choices + current).distinct().sorted()

private const val KB = 1024L
private const val MB = 1024L * KB
private const val GB = 1024L * MB

/**
 * A size for people: "0 MB", "740 KB", "3.4 MB", "512 MB", "1 GB", "1.5 GB", with the number
 * formatted for [locale] ("1,5 GB" in Turkish). Binary units, so the cache choices read as
 * round numbers.
 */
fun formatBytes(bytes: Long, locale: Locale): String {
    val format = NumberFormat.getNumberInstance(locale).apply { minimumFractionDigits = 0 }
    fun number(value: Double, decimals: Int): String {
        format.maximumFractionDigits = decimals
        return format.format(value)
    }
    val size = bytes.coerceAtLeast(0)
    return when {
        size == 0L -> "${number(0.0, 0)} MB"
        size < MB -> "${number(maxOf(1.0, size.toDouble() / KB), 0)} KB"
        // Below 10 MB one decimal still says something; above it, it is noise.
        size < 10 * MB -> "${number(size.toDouble() / MB, 1)} MB"
        // 1023.6 MB would round to "1,024 MB"; switch to GB a little early instead.
        size < GB - MB / 2 -> "${number(size.toDouble() / MB, 0)} MB"
        size < 10 * GB -> "${number(size.toDouble() / GB, 1)} GB"
        else -> "${number(size.toDouble() / GB, 0)} GB"
    }
}
