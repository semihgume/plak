@file:OptIn(UnstableApi::class)

package app.plak.downloads

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download

/**
 * How Media3's download states read in Plak. Pure; tested on the JVM.
 *
 * Plak never stops a download for its own sake: [Download.STATE_STOPPED] only means "failed,
 * waiting for its automatic retry" ([STOP_REASON_RETRY_WAIT]), which the UI shows as queued.
 */
object DownloadStates {
    /** Stop reason of a failed download waiting for its next automatic attempt. */
    const val STOP_REASON_RETRY_WAIT = 0x504C

    /** The state the UI shows, or null if the song is not kept (being deleted). */
    fun toUi(state: Int, percentDownloaded: Float): DownloadState? = when (state) {
        Download.STATE_QUEUED, Download.STATE_STOPPED, Download.STATE_RESTARTING -> DownloadState(DownloadStatus.QUEUED)
        Download.STATE_DOWNLOADING -> DownloadState(DownloadStatus.DOWNLOADING, percent(percentDownloaded))
        Download.STATE_COMPLETED -> DownloadState(DownloadStatus.DOWNLOADED)
        Download.STATE_FAILED -> DownloadState(DownloadStatus.FAILED)
        Download.STATE_REMOVING -> null
        else -> null
    }

    /** The state as [DownloadPlanner] sees it. */
    fun toEntry(state: Int): DownloadPlanner.Entry = when (state) {
        Download.STATE_COMPLETED -> DownloadPlanner.Entry.COMPLETED
        Download.STATE_FAILED -> DownloadPlanner.Entry.FAILED
        Download.STATE_REMOVING -> DownloadPlanner.Entry.REMOVING
        else -> DownloadPlanner.Entry.ACTIVE
    }

    /** States that need the download service (something is or will soon be transferred or deleted). */
    fun needsService(state: Int): Boolean =
        state == Download.STATE_QUEUED || state == Download.STATE_DOWNLOADING ||
            state == Download.STATE_REMOVING || state == Download.STATE_RESTARTING

    /** Whole percent 0..100; unknown (Media3's [C.PERCENTAGE_UNSET]) reads as 0. */
    fun percent(percentDownloaded: Float): Int =
        if (percentDownloaded == C.PERCENTAGE_UNSET.toFloat() || percentDownloaded.isNaN()) 0
        else percentDownloaded.toInt().coerceIn(0, 100)
}
