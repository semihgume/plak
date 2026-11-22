package app.plak.downloads

import app.plak.downloads.WakePlanner.Step
import app.plak.downloads.WakePlanner.Wake
import app.plak.downloads.WakePlanner.Work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WakePlannerTest {
    private val now = 1_000_000L

    private fun work(runnable: Int = 0, retries: List<Long> = emptyList(), space: Boolean = false, service: Boolean = false) =
        Work(runnable, retries, waitingForSpace = space, serviceRunning = service)

    @Test
    fun nothingLeftSchedulesNothing() {
        assertNull(WakePlanner.plan(Work.NONE, wifiOnly = false, nowMs = now))
        assertNull(WakePlanner.plan(work(space = true), wifiOnly = true, nowMs = now))
    }

    @Test
    fun downloadsThatCanRunWakeAsSoonAsTheirNetworkIsThere() {
        assertEquals(Wake(unmetered = false, storageNotLow = false, notBeforeMs = now), WakePlanner.plan(work(runnable = 3), false, now))
        assertEquals(Wake(unmetered = true, storageNotLow = false, notBeforeMs = now), WakePlanner.plan(work(runnable = 1), true, now))
    }

    @Test
    fun onlyRetriesWakeWhenTheFirstIsDue() {
        val plan = WakePlanner.plan(work(retries = listOf(now + 300_000, now + 60_000)), false, now)
        assertEquals(now + 60_000, plan!!.notBeforeMs)
        // Overdue: at once.
        assertEquals(now, WakePlanner.plan(work(retries = listOf(now - 5_000)), false, now)!!.notBeforeMs)
        // Something runnable wins over the retries.
        assertEquals(now, WakePlanner.plan(work(runnable = 1, retries = listOf(now + 60_000)), false, now)!!.notBeforeMs)
    }

    @Test
    fun waitingForSpaceWaitsForTheSystemsStorageSignalAndATimeLimit() {
        val plan = WakePlanner.plan(work(runnable = 2, space = true), false, now)!!
        assertTrue(plan.storageNotLow)
        assertEquals(now + WakePlanner.SPACE_RECHECK_MS, plan.notBeforeMs)
    }

    @Test
    fun whileTheServiceRunsTheWakeIsOnlyASafetyNet() {
        val plan = WakePlanner.plan(work(runnable = 2, service = true), false, now)!!
        assertEquals(now + WakePlanner.SAFETY_NET_MS, plan.notBeforeMs)
        assertFalse(plan.storageNotLow)
    }

    @Test
    fun aNotBeforeTimePushesTheWakeLater() {
        assertEquals(now + 120_000, WakePlanner.plan(work(runnable = 1), false, now, notBeforeMs = now + 120_000)!!.notBeforeMs)
        assertEquals(now + WakePlanner.SPACE_RECHECK_MS, WakePlanner.plan(work(runnable = 1, space = true), false, now, now + 1)!!.notBeforeMs)
    }

    @Test
    fun rescheduleOnlyWhenTheWakeMustChange() {
        val soon = Wake(unmetered = false, storageNotLow = false, notBeforeMs = now)
        val later = soon.copy(notBeforeMs = now + 600_000)
        assertTrue(WakePlanner.needsReschedule(null, soon))
        assertFalse(WakePlanner.needsReschedule(null, null))
        assertTrue(WakePlanner.needsReschedule(soon, null))
        assertFalse(WakePlanner.needsReschedule(soon, soon))
        assertTrue(WakePlanner.needsReschedule(soon, soon.copy(unmetered = true)))
        assertTrue(WakePlanner.needsReschedule(soon, soon.copy(storageNotLow = true)))
        // Needed sooner than scheduled: reschedule. Later than scheduled: an early wake is harmless.
        assertTrue(WakePlanner.needsReschedule(later, soon))
        assertFalse(WakePlanner.needsReschedule(soon, later))
        assertFalse(WakePlanner.needsReschedule(soon.copy(notBeforeMs = now + 30_000), soon))
    }

    @Test
    fun theJobStaysWhileDownloadsRun() {
        assertEquals(Step.Continue, WakePlanner.step(work(runnable = 2), now, stalledForMs = 0))
        assertEquals(Step.Continue, WakePlanner.step(work(runnable = 1), now, stalledForMs = WakePlanner.STALL_MS - 1))
        // A retry due within the minute is waited for in the same job.
        assertEquals(Step.Continue, WakePlanner.step(work(retries = listOf(now + 30_000)), now, 0))
    }

    @Test
    fun theJobEndsWhenItWouldOnlyWaitOrIsNotNeeded() {
        val done = WakePlanner.step(Work.NONE, now, 0) as Step.End
        assertTrue(done.finishArtwork)
        assertEquals(0L, done.notBeforeDelayMs)
        assertTrue(WakePlanner.step(work(runnable = 1, service = true), now, 0) is Step.End)
        assertTrue(WakePlanner.step(work(runnable = 1, space = true), now, 0) is Step.End)
        val retry = WakePlanner.step(work(retries = listOf(now + 300_000)), now, 0) as Step.End
        assertFalse(retry.finishArtwork)
        val stalled = WakePlanner.step(work(runnable = 1), now, WakePlanner.STALL_MS) as Step.End
        assertEquals(WakePlanner.STALL_MS, stalled.notBeforeDelayMs)
    }
}
