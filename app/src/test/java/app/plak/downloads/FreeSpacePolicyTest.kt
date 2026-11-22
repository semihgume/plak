package app.plak.downloads

import app.plak.downloads.FreeSpacePolicy.FLOOR_BYTES
import app.plak.downloads.FreeSpacePolicy.RESUME_MARGIN_BYTES
import app.plak.downloads.FreeSpacePolicy.Transfer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FreeSpacePolicyTest {
    private val mb = 1024L * 1024

    @Test
    fun downloadsGoOnWhileTheFloorStaysFreeAfterWhatIsAboutToBeWritten() {
        assertTrue(FreeSpacePolicy.mayDownload(FLOOR_BYTES, 0, holding = false))
        assertTrue(FreeSpacePolicy.mayDownload(FLOOR_BYTES + 10 * mb, 10 * mb, holding = false))
        assertFalse(FreeSpacePolicy.mayDownload(FLOOR_BYTES - 1, 0, holding = false))
        assertFalse(FreeSpacePolicy.mayDownload(FLOOR_BYTES + 10 * mb, 10 * mb + 1, holding = false))
        assertFalse(FreeSpacePolicy.mayDownload(0, 0, holding = false))
    }

    @Test
    fun afterAHoldTheyStartAgainOnlyWithTheMarginOnTop() {
        assertFalse(FreeSpacePolicy.mayDownload(FLOOR_BYTES, 0, holding = true))
        assertFalse(FreeSpacePolicy.mayDownload(FLOOR_BYTES + RESUME_MARGIN_BYTES - 1, 0, holding = true))
        assertTrue(FreeSpacePolicy.mayDownload(FLOOR_BYTES + RESUME_MARGIN_BYTES, 0, holding = true))
        assertFalse(FreeSpacePolicy.mayDownload(FLOOR_BYTES + RESUME_MARGIN_BYTES, 1, holding = true))
    }

    @Test
    fun aNegativeNeedCountsAsNothing() {
        assertTrue(FreeSpacePolicy.mayDownload(FLOOR_BYTES, -5 * mb, holding = false))
    }

    @Test
    fun neededBytesAreWhatTheNextTransfersStillWriteAsFarAsKnown() {
        val transfers = listOf(
            Transfer(length = 8 * mb, downloaded = 3 * mb),
            Transfer(length = -1, downloaded = 2 * mb),
            Transfer(length = 4 * mb, downloaded = 0),
        )
        assertEquals(5 * mb, FreeSpacePolicy.neededBytes(transfers, parallel = 2))
        assertEquals(9 * mb, FreeSpacePolicy.neededBytes(transfers, parallel = 3))
        assertEquals(0L, FreeSpacePolicy.neededBytes(transfers, parallel = 0))
        assertEquals(0L, FreeSpacePolicy.neededBytes(emptyList(), parallel = 2))
        // More on disk than the recorded length (the file changed): nothing more to write.
        assertEquals(0L, FreeSpacePolicy.neededBytes(listOf(Transfer(2 * mb, 3 * mb)), parallel = 2))
    }
}
