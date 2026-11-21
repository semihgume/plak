package app.plak.downloads

import androidx.media3.common.C
import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadStatesTest {
    @Test
    fun media3StatesReadAsPlakStates() {
        assertEquals(DownloadState(DownloadStatus.QUEUED), DownloadStates.toUi(Download.STATE_QUEUED, 0f))
        assertEquals(DownloadState(DownloadStatus.QUEUED), DownloadStates.toUi(Download.STATE_RESTARTING, 0f))
        // Stopped only ever means "failed, waiting for the next automatic attempt".
        assertEquals(DownloadState(DownloadStatus.QUEUED), DownloadStates.toUi(Download.STATE_STOPPED, 40f))
        assertEquals(DownloadState(DownloadStatus.DOWNLOADING, 42), DownloadStates.toUi(Download.STATE_DOWNLOADING, 42.9f))
        assertEquals(DownloadState(DownloadStatus.DOWNLOADED), DownloadStates.toUi(Download.STATE_COMPLETED, 100f))
        assertEquals(DownloadState(DownloadStatus.FAILED), DownloadStates.toUi(Download.STATE_FAILED, 10f))
        assertNull(DownloadStates.toUi(Download.STATE_REMOVING, 0f))
    }

    @Test
    fun percentIsWholeAndBounded() {
        assertEquals(0, DownloadStates.percent(C.PERCENTAGE_UNSET.toFloat()))
        assertEquals(0, DownloadStates.percent(Float.NaN))
        assertEquals(0, DownloadStates.percent(-3f))
        assertEquals(99, DownloadStates.percent(99.99f))
        assertEquals(100, DownloadStates.percent(140f))
    }

    @Test
    fun plannerEntries() {
        assertEquals(DownloadPlanner.Entry.COMPLETED, DownloadStates.toEntry(Download.STATE_COMPLETED))
        assertEquals(DownloadPlanner.Entry.FAILED, DownloadStates.toEntry(Download.STATE_FAILED))
        assertEquals(DownloadPlanner.Entry.REMOVING, DownloadStates.toEntry(Download.STATE_REMOVING))
        for (s in listOf(Download.STATE_QUEUED, Download.STATE_STOPPED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING)) {
            assertEquals(DownloadPlanner.Entry.ACTIVE, DownloadStates.toEntry(s))
        }
    }

    @Test
    fun theServiceRunsOnlyForWorkInProgress() {
        assertTrue(DownloadStates.needsService(Download.STATE_QUEUED))
        assertTrue(DownloadStates.needsService(Download.STATE_DOWNLOADING))
        assertTrue(DownloadStates.needsService(Download.STATE_REMOVING))
        assertTrue(DownloadStates.needsService(Download.STATE_RESTARTING))
        assertFalse(DownloadStates.needsService(Download.STATE_STOPPED))
        assertFalse(DownloadStates.needsService(Download.STATE_COMPLETED))
        assertFalse(DownloadStates.needsService(Download.STATE_FAILED))
    }
}
